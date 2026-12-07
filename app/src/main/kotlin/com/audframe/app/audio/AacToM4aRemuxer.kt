package com.audframe.app.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.CancellationException
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Sealed outcome returned by [AacToM4aRemuxer.remux].
 */
sealed interface RemuxResult {
    data class Success(
        val m4aFile: File,
        val actualDurationMs: Long,
        val frameCount: Int,
        val truncatedTailBytes: Long,
        val sourceDeleted: Boolean,
    ) : RemuxResult

    data class NoValidFrames(
        val rawAacFile: File,
        val truncatedTailBytes: Long,
        val skippedGarbageBytes: Long,
    ) : RemuxResult

    data class Failure(
        val rawAacFile: File,
        val message: String,
        val cause: Throwable? = null,
    ) : RemuxResult
}

internal data class M4aTrackConfig(
    val sampleRate: Int,
    val channelCount: Int,
    val csd0: ByteArray,
    val maxInputSize: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is M4aTrackConfig) return false
        return sampleRate == other.sampleRate &&
            channelCount == other.channelCount &&
            csd0.contentEquals(other.csd0) &&
            maxInputSize == other.maxInputSize
    }

    override fun hashCode(): Int {
        var result = sampleRate
        result = 31 * result + channelCount
        result = 31 * result + csd0.contentHashCode()
        result = 31 * result + maxInputSize
        return result
    }
}

internal interface M4aMuxerSink : AutoCloseable {
    fun writeSample(
        data: ByteArray,
        offset: Int,
        length: Int,
        presentationTimeUs: Long,
    )

    fun finish()
}

internal fun interface M4aMuxerSinkFactory {
    fun open(outputFile: File, trackConfig: M4aTrackConfig): M4aMuxerSink
}

internal fun interface M4aDurationReader {
    /**
     * Reads the authoritative audio track duration in milliseconds from [m4aFile], or returns null
     * if the container does not expose `KEY_DURATION` (so the caller may fall back to frame math).
     */
    fun readDurationMs(m4aFile: File): Long?
}

/**
 * Lossless `.aac` (ADTS) to `.m4a` (MP4/AAC) remuxer shared by normal chunk rollover and crash
 * recovery.
 *
 * Strips ADTS headers, reconstructs `csd-0` when absent, writes atomically through a `.tmp` file,
 * verifies duration with [MediaExtractor], and deletes the source `.aac` only after full success.
 */
class AacToM4aRemuxer internal constructor(
    private val muxerSinkFactory: M4aMuxerSinkFactory,
    private val durationReader: M4aDurationReader,
) {

    constructor() : this(
        muxerSinkFactory = AndroidM4aMuxerSinkFactory,
        durationReader = AndroidM4aDurationReader,
    )

    fun remux(
        rawAacFile: File,
        targetM4aFile: File,
        csd0Override: ByteArray? = null,
        deleteSourceOnSuccess: Boolean = true,
    ): RemuxResult {
        if (!rawAacFile.exists() || !rawAacFile.isFile) {
            return RemuxResult.Failure(
                rawAacFile = rawAacFile,
                message = "Source AAC file does not exist: ${rawAacFile.path}",
            )
        }

        val scanResult = try {
            AdtsHeaderCodec.scanFile(rawAacFile)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return RemuxResult.Failure(
                rawAacFile = rawAacFile,
                message = "Failed to scan source AAC file: ${t.message ?: t::class.simpleName}",
                cause = t,
            )
        }

        val firstHeader = scanResult.firstHeader
        if (scanResult.validFrameCount == 0 || firstHeader == null) {
            return RemuxResult.NoValidFrames(
                rawAacFile = rawAacFile,
                truncatedTailBytes = scanResult.truncatedTailBytes,
                skippedGarbageBytes = scanResult.skippedGarbageBytes,
            )
        }

        val csd0 = if (csd0Override != null && csd0Override.size == VALID_CSD0_BYTE_LENGTH) {
            csd0Override.copyOf()
        } else {
            AdtsHeaderCodec.buildAudioSpecificConfig(firstHeader)
        }

        targetM4aFile.parentFile?.mkdirs()
        val tmpFile = if (targetM4aFile.parentFile != null) {
            File(targetM4aFile.parentFile, "${targetM4aFile.name}.tmp")
        } else {
            File("${targetM4aFile.path}.tmp")
        }

        val maxPayloadLength = scanResult.frames.maxOf { it.header.payloadLength }
        val trackConfig = M4aTrackConfig(
            sampleRate = firstHeader.sampleRate,
            channelCount = firstHeader.channelCount,
            csd0 = csd0,
            maxInputSize = maxOf(MIN_MAX_INPUT_SIZE_BYTES, maxPayloadLength),
        )

        var replacedTarget = false
        try {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }

            muxerSinkFactory.open(tmpFile, trackConfig).use { sink ->
                writeStrippedFrames(
                    rawAacFile = rawAacFile,
                    frames = scanResult.frames,
                    sampleRate = firstHeader.sampleRate,
                    maxPayloadLength = maxPayloadLength,
                    sink = sink,
                )
                sink.finish()
            }

            replaceAtomically(tmpFile = tmpFile, targetFile = targetM4aFile)
            replacedTarget = true

            val probedDurationMs = durationReader.readDurationMs(targetM4aFile)
            val fallbackDurationMs = scanResult.validFrameCount.toLong() *
                AdtsHeaderCodec.AAC_LC_SAMPLES_PER_FRAME * 1_000L / firstHeader.sampleRate
            val actualDurationMs = probedDurationMs ?: fallbackDurationMs

            if (actualDurationMs <= 0L) {
                targetM4aFile.delete()
                return RemuxResult.Failure(
                    rawAacFile = rawAacFile,
                    message = "Remuxed M4A duration verification failed: actualDurationMs=$actualDurationMs",
                )
            }

            val sourceDeleted = if (deleteSourceOnSuccess) {
                rawAacFile.delete()
            } else {
                false
            }

            return RemuxResult.Success(
                m4aFile = targetM4aFile,
                actualDurationMs = actualDurationMs,
                frameCount = scanResult.validFrameCount,
                truncatedTailBytes = scanResult.truncatedTailBytes,
                sourceDeleted = sourceDeleted,
            )
        } catch (e: CancellationException) {
            if (replacedTarget) {
                runCatching { targetM4aFile.delete() }
            }
            throw e
        } catch (t: Throwable) {
            if (replacedTarget) {
                runCatching { targetM4aFile.delete() }
            }
            return RemuxResult.Failure(
                rawAacFile = rawAacFile,
                message = t.message ?: "Failed to remux AAC to M4A",
                cause = t,
            )
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun writeStrippedFrames(
        rawAacFile: File,
        frames: List<AdtsFrameSpan>,
        sampleRate: Int,
        maxPayloadLength: Int,
        sink: M4aMuxerSink,
    ) {
        val payloadBuffer = ByteArray(maxOf(1, maxPayloadLength))
        FileInputStream(rawAacFile).use { fis ->
            BufferedInputStream(fis, READ_BUFFER_BYTES).use { input ->
                var streamPosition = 0L
                frames.forEachIndexed { index, frame ->
                    val bytesToSkip = frame.payloadOffset - streamPosition
                    require(bytesToSkip >= 0L) {
                        "Non-monotonic frame payload offset: ${frame.payloadOffset} < $streamPosition"
                    }
                    if (bytesToSkip > 0L) {
                        skipFully(input, bytesToSkip)
                        streamPosition += bytesToSkip
                    }

                    val payloadLength = frame.header.payloadLength
                    if (payloadLength > 0) {
                        readFully(input, payloadBuffer, payloadLength)
                        streamPosition += payloadLength.toLong()
                    }

                    val ptsUs = AdtsHeaderCodec.framePresentationTimeUs(index.toLong(), sampleRate)
                    sink.writeSample(
                        data = payloadBuffer,
                        offset = 0,
                        length = payloadLength,
                        presentationTimeUs = ptsUs,
                    )
                }
            }
        }
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) {
                    throw EOFException("Unexpected EOF while skipping ADTS bytes")
                }
                remaining -= 1L
            }
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read < 0) {
                throw EOFException("Unexpected EOF while reading ADTS payload")
            }
            offset += read
        }
    }

    private fun replaceAtomically(tmpFile: File, targetFile: File) {
        if (tmpFile.renameTo(targetFile)) {
            return
        }
        // Windows cannot rename over an existing file; remove stale target and retry rename.
        if (targetFile.exists()) {
            targetFile.delete()
            if (tmpFile.renameTo(targetFile)) {
                return
            }
        }
        // Cross-filesystem or restricted rename fallback: copy + fsync, then remove tmp.
        tmpFile.inputStream().use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
                output.flush()
                output.fd.sync()
            }
        }
        tmpFile.delete()
    }

    private companion object {
        const val VALID_CSD0_BYTE_LENGTH: Int = 2
        const val MIN_MAX_INPUT_SIZE_BYTES: Int = 8 * 1024
        const val READ_BUFFER_BYTES: Int = 32 * 1024
    }
}

private object AndroidM4aMuxerSinkFactory : M4aMuxerSinkFactory {
    override fun open(outputFile: File, trackConfig: M4aTrackConfig): M4aMuxerSink =
        AndroidM4aMuxerSink(outputFile, trackConfig)
}

private class AndroidM4aMuxerSink(
    outputFile: File,
    trackConfig: M4aTrackConfig,
) : M4aMuxerSink {

    private val muxer = MediaMuxer(
        outputFile.absolutePath,
        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
    )
    private val trackIndex: Int
    private val bufferInfo = MediaCodec.BufferInfo()
    private var sampleBuffer = ByteBuffer.allocateDirect(trackConfig.maxInputSize)
    private var started: Boolean = false
    private var stopped: Boolean = false
    private var released: Boolean = false

    init {
        try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                trackConfig.sampleRate,
                trackConfig.channelCount,
            ).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(trackConfig.csd0.copyOf()))
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, trackConfig.maxInputSize)
            }
            trackIndex = muxer.addTrack(format)
            muxer.start()
            started = true
        } catch (t: Throwable) {
            runCatching { muxer.release() }
            released = true
            throw t
        }
    }

    override fun writeSample(
        data: ByteArray,
        offset: Int,
        length: Int,
        presentationTimeUs: Long,
    ) {
        if (sampleBuffer.capacity() < length) {
            sampleBuffer = ByteBuffer.allocateDirect(length)
        }
        sampleBuffer.clear()
        sampleBuffer.put(data, offset, length)
        sampleBuffer.flip()
        bufferInfo.set(0, length, presentationTimeUs, 0)
        muxer.writeSampleData(trackIndex, sampleBuffer, bufferInfo)
    }

    override fun finish() {
        if (started && !stopped) {
            muxer.stop()
            stopped = true
        }
    }

    override fun close() {
        if (released) {
            return
        }
        try {
            if (started && !stopped) {
                runCatching { muxer.stop() }
                stopped = true
            }
        } finally {
            runCatching { muxer.release() }
            released = true
        }
    }
}

private object AndroidM4aDurationReader : M4aDurationReader {
    override fun readDurationMs(m4aFile: File): Long? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(m4aFile.absolutePath)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME)
                if (mime != null && mime.startsWith("audio/")) {
                    return if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        format.getLong(MediaFormat.KEY_DURATION) / 1_000L
                    } else {
                        null
                    }
                }
            }
            0L
        } finally {
            runCatching { extractor.release() }
        }
    }
}
