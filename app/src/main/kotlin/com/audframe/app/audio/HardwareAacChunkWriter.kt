package com.audframe.app.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import kotlinx.coroutines.CancellationException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Configuration for [HardwareAacChunkWriter].
 */
data class AacEncoderConfig(
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val channelCount: Int = DEFAULT_CHANNEL_COUNT,
    val bitRate: Int = defaultBitRateFor(channelCount),
    val flushIntervalFrames: Int = DEFAULT_FLUSH_INTERVAL_FRAMES,
    val syncToDiskOnFlush: Boolean = false,
    val maxInputSizeBytes: Int = DEFAULT_MAX_INPUT_SIZE_BYTES,
) {
    init {
        AdtsHeaderCodec.samplingFrequencyIndexFor(sampleRate)
        require(channelCount == 1 || channelCount == 2) {
            "Unsupported channelCount: $channelCount (expected 1 or 2)"
        }
        require(bitRate > 0) { "bitRate must be positive, got $bitRate" }
        require(flushIntervalFrames > 0) {
            "flushIntervalFrames must be positive, got $flushIntervalFrames"
        }
        require(maxInputSizeBytes > 0) {
            "maxInputSizeBytes must be positive, got $maxInputSizeBytes"
        }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE: Int = 16_000
        const val DEFAULT_CHANNEL_COUNT: Int = 1
        const val DEFAULT_MONO_BIT_RATE: Int = 64_000
        const val DEFAULT_STEREO_BIT_RATE: Int = 96_000
        const val DEFAULT_FLUSH_INTERVAL_FRAMES: Int = 32
        const val DEFAULT_MAX_INPUT_SIZE_BYTES: Int = 16 * 1024

        fun defaultBitRateFor(channelCount: Int): Int =
            if (channelCount == 1) DEFAULT_MONO_BIT_RATE else DEFAULT_STEREO_BIT_RATE
    }
}

/**
 * Sealed outcome produced by [HardwareAacChunkWriter.finish].
 */
sealed interface AacWriteResult {
    data class Success(
        val rawFile: File,
        val writtenFrameCount: Int,
        val estimatedDurationMs: Long,
        val csd0: ByteArray?,
    ) : AacWriteResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Success) return false
            return rawFile == other.rawFile &&
                writtenFrameCount == other.writtenFrameCount &&
                estimatedDurationMs == other.estimatedDurationMs &&
                csd0.contentEquals(other.csd0)
        }

        override fun hashCode(): Int {
            var result = rawFile.hashCode()
            result = 31 * result + writtenFrameCount
            result = 31 * result + estimatedDurationMs.hashCode()
            result = 31 * result + (csd0?.contentHashCode() ?: 0)
            return result
        }
    }

    data class Failure(
        val reason: String,
        val cause: Throwable? = null,
    ) : AacWriteResult
}

/**
 * Real-time hardware AAC-LC encoder backed by native [MediaCodec].
 *
 * Encodes 16-bit PCM frames into ADTS-wrapped `.aac` files on disk with periodic flushing so
 * process death or power loss loses at most a brief trailing buffer window.
 */
class HardwareAacChunkWriter(
    private val outputFile: File,
    private val config: AacEncoderConfig = AacEncoderConfig(),
) {

    private var codec: MediaCodec? = null
    private var fileOutputStream: FileOutputStream? = null
    private var bufferedOutputStream: BufferedOutputStream? = null
    private val bufferInfo = MediaCodec.BufferInfo()
    private var payloadScratch = ByteArray(INITIAL_PAYLOAD_SCRATCH_BYTES)

    private var started: Boolean = false
    private var finished: Boolean = false
    private var aborted: Boolean = false
    private var cachedFinishResult: AacWriteResult? = null

    private var totalBytesFed: Long = 0L
    private var writtenFrameCount: Int = 0
    private var framesSinceFlush: Int = 0
    private var capturedCsd0: ByteArray? = null

    private val bytesPerSampleFrame: Int = PCM_BYTES_PER_SAMPLE * config.channelCount

    /**
     * Explicitly initializes the underlying [MediaCodec] encoder and output stream.
     * Calling [writePcm] also lazily invokes [start] if not yet started.
     */
    @Synchronized
    fun start() {
        check(!finished && !aborted) { "HardwareAacChunkWriter is already closed" }
        if (started) {
            return
        }

        var createdCodec: MediaCodec? = null
        var createdFos: FileOutputStream? = null
        var createdBos: BufferedOutputStream? = null
        try {
            outputFile.parentFile?.mkdirs()
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                config.sampleRate,
                config.channelCount,
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, config.bitRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, config.maxInputSizeBytes)
            }

            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            createdCodec = encoder
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val fos = FileOutputStream(outputFile)
            createdFos = fos
            val bos = BufferedOutputStream(fos, STREAM_BUFFER_BYTES)
            createdBos = bos

            codec = encoder
            fileOutputStream = fos
            bufferedOutputStream = bos
            started = true
        } catch (t: Throwable) {
            runCatching { createdBos?.close() }
            runCatching { createdFos?.close() }
            runCatching { createdCodec?.stop() }
            runCatching { createdCodec?.release() }
            if (t is CancellationException) throw t
            throw t
        }
    }

    /**
     * Encodes arbitrary-length 16-bit PCM bytes, chunking across input buffers and draining output
     * non-blockingly on every iteration to prevent input/output buffer pool deadlocks.
     */
    @Synchronized
    fun writePcm(
        pcmBytes: ByteArray,
        offset: Int = 0,
        length: Int = pcmBytes.size,
    ) {
        require(offset >= 0 && length >= 0 && offset + length <= pcmBytes.size) {
            "Invalid PCM slice: offset=$offset length=$length size=${pcmBytes.size}"
        }
        check(!finished && !aborted) { "Cannot write PCM after writer has been closed" }
        if (length == 0) {
            return
        }
        if (!started) {
            start()
        }

        val activeCodec = codec ?: error("MediaCodec encoder is not initialized")
        var cursor = offset
        var remaining = length
        val deadlineNanos = System.nanoTime() + INPUT_STALL_TIMEOUT_NANOS

        while (remaining > 0) {
            val inputIndex = activeCodec.dequeueInputBuffer(INPUT_DEQUEUE_TIMEOUT_US)
            var progressed = false

            if (inputIndex >= 0) {
                val inputBuffer = activeCodec.getInputBuffer(inputIndex)
                    ?: throw IllegalStateException("MediaCodec returned null inputBuffer for index $inputIndex")
                val maxChunk = minOf(remaining, inputBuffer.capacity())
                val alignedChunk = if (maxChunk >= bytesPerSampleFrame) {
                    maxChunk - (maxChunk % bytesPerSampleFrame)
                } else {
                    maxChunk
                }
                val ptsUs = currentInputPresentationTimeUs()

                inputBuffer.clear()
                inputBuffer.put(pcmBytes, cursor, alignedChunk)
                activeCodec.queueInputBuffer(inputIndex, 0, alignedChunk, ptsUs, 0)

                cursor += alignedChunk
                remaining -= alignedChunk
                totalBytesFed += alignedChunk.toLong()
                progressed = true
            }

            if (drainOutput(activeCodec, endOfStream = false)) {
                progressed = true
            }

            if (!progressed && System.nanoTime() >= deadlineNanos) {
                throw IllegalStateException("MediaCodec input/output pipeline stalled while encoding PCM")
            }
        }
    }

    /**
     * Idempotently signals end-of-stream, drains remaining encoded frames, fsyncs the `.aac` file,
     * and releases all hardware and I/O resources.
     */
    @Synchronized
    fun finish(): AacWriteResult {
        cachedFinishResult?.let { return it }
        if (aborted) {
            val result = AacWriteResult.Failure("HardwareAacChunkWriter was aborted before finish")
            cachedFinishResult = result
            return result
        }

        finished = true
        if (!started) {
            val emptyResult = AacWriteResult.Success(
                rawFile = outputFile,
                writtenFrameCount = 0,
                estimatedDurationMs = 0L,
                csd0 = null,
            )
            cachedFinishResult = emptyResult
            return emptyResult
        }

        val result = try {
            val activeCodec = codec ?: error("MediaCodec encoder is not initialized")
            queueEndOfStream(activeCodec)
            drainOutput(activeCodec, endOfStream = true)

            bufferedOutputStream?.flush()
            fileOutputStream?.fd?.sync()
            bufferedOutputStream?.close()
            bufferedOutputStream = null
            fileOutputStream = null

            val estimatedDurationMs = if (writtenFrameCount > 0) {
                writtenFrameCount.toLong() * AdtsHeaderCodec.AAC_LC_SAMPLES_PER_FRAME * 1_000L /
                    config.sampleRate
            } else {
                0L
            }
            AacWriteResult.Success(
                rawFile = outputFile,
                writtenFrameCount = writtenFrameCount,
                estimatedDurationMs = estimatedDurationMs,
                csd0 = capturedCsd0?.copyOf(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            AacWriteResult.Failure(
                reason = t.message ?: "Failed to finalize hardware AAC chunk",
                cause = t,
            )
        } finally {
            releaseResourcesSafely()
        }

        cachedFinishResult = result
        return result
    }

    /**
     * Safely releases the [MediaCodec] instance and output streams during cancellation or failure.
     */
    @Synchronized
    fun abort() {
        if (aborted) {
            return
        }
        aborted = true
        runCatching { bufferedOutputStream?.flush() }
        releaseResourcesSafely()
    }

    private fun currentInputPresentationTimeUs(): Long {
        val totalSamplesFed = totalBytesFed / bytesPerSampleFrame
        return totalSamplesFed * 1_000_000L / config.sampleRate
    }

    private fun queueEndOfStream(activeCodec: MediaCodec) {
        val deadlineNanos = System.nanoTime() + EOS_TIMEOUT_NANOS
        while (true) {
            val inputIndex = activeCodec.dequeueInputBuffer(INPUT_DEQUEUE_TIMEOUT_US)
            if (inputIndex >= 0) {
                activeCodec.queueInputBuffer(
                    inputIndex,
                    0,
                    0,
                    currentInputPresentationTimeUs(),
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                )
                return
            }
            drainOutput(activeCodec, endOfStream = false)
            if (System.nanoTime() >= deadlineNanos) {
                throw IllegalStateException("Timed out waiting to queue EOS to MediaCodec encoder")
            }
        }
    }

    /**
     * Drains available output buffers from [activeCodec].
     *
     * @return true if any output buffer or format change was processed.
     */
    private fun drainOutput(activeCodec: MediaCodec, endOfStream: Boolean): Boolean {
        val timeoutUs = if (endOfStream) EOS_DRAIN_POLL_TIMEOUT_US else 0L
        val deadlineNanos = if (endOfStream) System.nanoTime() + EOS_TIMEOUT_NANOS else 0L
        var handledAny = false

        while (true) {
            val outputIndex = activeCodec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) {
                        return handledAny
                    }
                    if (System.nanoTime() >= deadlineNanos) {
                        return handledAny
                    }
                }

                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    handledAny = true
                    captureCsd0FromFormat(activeCodec.outputFormat)
                }

                outputIndex >= 0 -> {
                    handledAny = true
                    val flags = bufferInfo.flags
                    val size = bufferInfo.size
                    val offset = bufferInfo.offset

                    try {
                        val outputBuffer = activeCodec.getOutputBuffer(outputIndex)
                        if (outputBuffer != null && size > 0) {
                            outputBuffer.position(offset)
                            outputBuffer.limit(offset + size)

                            if ((flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                // Never wrap codec config (AudioSpecificConfig) with an ADTS header.
                                val configBytes = ByteArray(size)
                                outputBuffer.get(configBytes)
                                capturedCsd0 = configBytes
                            } else {
                                writeAdtsFrame(outputBuffer, size)
                            }
                        }
                    } finally {
                        activeCodec.releaseOutputBuffer(outputIndex, false)
                    }

                    if ((flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        return true
                    }
                }
            }
        }
    }

    private fun captureCsd0FromFormat(format: MediaFormat) {
        val csdBuffer = format.getByteBuffer(CSD_0_KEY) ?: return
        val duplicate = csdBuffer.duplicate()
        val remaining = duplicate.remaining()
        if (remaining > 0) {
            val bytes = ByteArray(remaining)
            duplicate.get(bytes)
            capturedCsd0 = bytes
        }
    }

    private fun writeAdtsFrame(outputBuffer: java.nio.ByteBuffer, payloadSize: Int) {
        val bos = bufferedOutputStream ?: error("Output stream is not open")
        if (payloadScratch.size < payloadSize) {
            payloadScratch = ByteArray(payloadSize)
        }
        outputBuffer.get(payloadScratch, 0, payloadSize)

        val adtsHeader = AdtsHeaderCodec.createHeader(
            payloadLength = payloadSize,
            sampleRate = config.sampleRate,
            channelCount = config.channelCount,
        )
        bos.write(adtsHeader)
        bos.write(payloadScratch, 0, payloadSize)

        writtenFrameCount += 1
        framesSinceFlush += 1
        if (framesSinceFlush >= config.flushIntervalFrames) {
            bos.flush()
            if (config.syncToDiskOnFlush) {
                fileOutputStream?.fd?.sync()
            }
            framesSinceFlush = 0
        }
    }

    private fun releaseResourcesSafely() {
        val bos = bufferedOutputStream
        val fos = fileOutputStream
        val activeCodec = codec
        bufferedOutputStream = null
        fileOutputStream = null
        codec = null

        runCatching { bos?.close() }
        runCatching { fos?.close() }
        if (activeCodec != null) {
            runCatching { activeCodec.stop() }
            runCatching { activeCodec.release() }
        }
    }

    private companion object {
        const val PCM_BYTES_PER_SAMPLE: Int = 2
        const val CSD_0_KEY: String = "csd-0"
        const val STREAM_BUFFER_BYTES: Int = 16 * 1024
        const val INITIAL_PAYLOAD_SCRATCH_BYTES: Int = 2 * 1024
        const val INPUT_DEQUEUE_TIMEOUT_US: Long = 10_000L
        const val EOS_DRAIN_POLL_TIMEOUT_US: Long = 10_000L
        const val INPUT_STALL_TIMEOUT_NANOS: Long = 2_000_000_000L
        const val EOS_TIMEOUT_NANOS: Long = 3_000_000_000L
    }
}
