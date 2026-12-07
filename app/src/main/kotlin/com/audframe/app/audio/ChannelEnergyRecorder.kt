package com.audframe.app.audio

import com.audframe.core.domain.audio.ChannelEnergySample
import kotlinx.coroutines.CancellationException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Sealed outcome produced by [ChannelEnergyRecorder.finish].
 */
sealed interface EnergyRecordResult {
    data class Success(
        val file: File,
        val frameCount: Int,
        val windowDurationMs: Long,
    ) : EnergyRecordResult

    data class Failure(
        val reason: String,
        val cause: Throwable? = null,
    ) : EnergyRecordResult
}

/**
 * Result of decoding a `.energy` profile file, including crash-truncation diagnostics.
 */
data class EnergyProfileDecodeResult(
    val samples: List<ChannelEnergySample>,
    val truncatedTailBytes: Int,
)

/**
 * Zero-GC streaming recorder that writes per-window stereo RMS energy profiles to `chunk_xxxx.energy`.
 *
 * Binary record layout (fixed 4 bytes per frame, Big-Endian):
 * `[leftRms: 2-byte signed Big-Endian Short (0..32767)][rightRms: 2-byte signed Big-Endian Short (0..32767)]`
 *
 * Input contract for [writeStereoPcm16]:
 * Interleaved 16-bit Little-Endian stereo PCM bytes `[L_lo, L_hi, R_lo, R_hi]`.
 * Although 4-byte aligned buffers are typical, any non-4-byte-aligned trailing bytes across calls
 * are seamlessly buffered without allocations; any incomplete trailing bytes (< 4 bytes) left at
 * [finish] are safely ignored.
 */
class ChannelEnergyRecorder(
    private val outputFile: File,
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    private val windowDurationMs: Long = DEFAULT_WINDOW_DURATION_MS,
    private val flushIntervalFrames: Int = DEFAULT_FLUSH_INTERVAL_FRAMES,
) {

    private val samplesPerWindow: Int

    private var fileOutputStream: FileOutputStream? = null
    private var bufferedOutputStream: BufferedOutputStream? = null

    // Scalar accumulators and fixed scratch arrays for zero-GC hot-path recording.
    private var leftSumSquares: Double = 0.0
    private var rightSumSquares: Double = 0.0
    private var samplesInWindow: Int = 0
    private val pendingStereoBytes = ByteArray(STEREO_SAMPLE_BYTES)
    private var pendingByteCount: Int = 0
    private val frameScratch = ByteArray(ChannelEnergyProfileCodec.FRAME_BYTES)

    private var writtenFrameCount: Int = 0
    private var framesSinceFlush: Int = 0

    private var started: Boolean = false
    private var finished: Boolean = false
    private var aborted: Boolean = false
    private var cachedFinishResult: EnergyRecordResult? = null

    init {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        require(windowDurationMs > 0L) { "windowDurationMs must be positive, got $windowDurationMs" }
        require(flushIntervalFrames > 0) {
            "flushIntervalFrames must be positive, got $flushIntervalFrames"
        }
        val computedSamples = sampleRate.toLong() * windowDurationMs / 1_000L
        require(computedSamples in 1L..Int.MAX_VALUE.toLong()) {
            "samplesPerWindow must be in 1..Int.MAX_VALUE, got $computedSamples"
        }
        samplesPerWindow = computedSamples.toInt()
    }

    /**
     * Streams interleaved 16-bit Little-Endian stereo PCM bytes `[L_lo, L_hi, R_lo, R_hi]`.
     * Emits one 4-byte Big-Endian RMS record every [windowDurationMs] milliseconds (1,600 samples
     * at 16 kHz / 100 ms) with periodic stream flushes every [flushIntervalFrames] records.
     */
    @Synchronized
    fun writeStereoPcm16(
        pcmBytes: ByteArray,
        offset: Int = 0,
        length: Int = pcmBytes.size,
    ) {
        require(offset >= 0 && length >= 0 && offset + length <= pcmBytes.size) {
            "Invalid stereo PCM slice: offset=$offset length=$length size=${pcmBytes.size}"
        }
        check(!finished && !aborted) { "Cannot write stereo PCM after recorder has been closed" }
        if (length == 0) {
            return
        }
        ensureStarted()

        var cursor = offset
        val end = offset + length

        // Complete any partial 4-byte stereo sample carried over from the previous write call.
        if (pendingByteCount > 0) {
            while (pendingByteCount < STEREO_SAMPLE_BYTES && cursor < end) {
                pendingStereoBytes[pendingByteCount] = pcmBytes[cursor]
                pendingByteCount += 1
                cursor += 1
            }
            if (pendingByteCount == STEREO_SAMPLE_BYTES) {
                accumulateStereoSample(pendingStereoBytes, 0)
                pendingByteCount = 0
                if (samplesInWindow == samplesPerWindow) {
                    emitCurrentWindow()
                }
            }
        }

        // Fast scalar loop over contiguous 4-byte stereo samples.
        while (cursor + STEREO_SAMPLE_BYTES <= end) {
            accumulateStereoSample(pcmBytes, cursor)
            cursor += STEREO_SAMPLE_BYTES
            if (samplesInWindow == samplesPerWindow) {
                emitCurrentWindow()
            }
        }

        // Preserve any 1..3 trailing bytes for the next call.
        while (cursor < end) {
            pendingStereoBytes[pendingByteCount] = pcmBytes[cursor]
            pendingByteCount += 1
            cursor += 1
        }
    }

    /**
     * Idempotently flushes any trailing partial window (< [windowDurationMs]), fsyncs the file
     * descriptor, and closes underlying streams.
     */
    @Synchronized
    fun finish(): EnergyRecordResult {
        cachedFinishResult?.let { return it }
        if (aborted) {
            val result = EnergyRecordResult.Failure("ChannelEnergyRecorder was aborted before finish")
            cachedFinishResult = result
            return result
        }

        finished = true
        if (!started) {
            val emptyResult = EnergyRecordResult.Success(
                file = outputFile,
                frameCount = 0,
                windowDurationMs = windowDurationMs,
            )
            cachedFinishResult = emptyResult
            return emptyResult
        }

        val result = try {
            if (samplesInWindow > 0) {
                emitCurrentWindow()
            }
            bufferedOutputStream?.flush()
            fileOutputStream?.fd?.sync()
            bufferedOutputStream?.close()
            bufferedOutputStream = null
            fileOutputStream = null

            EnergyRecordResult.Success(
                file = outputFile,
                frameCount = writtenFrameCount,
                windowDurationMs = windowDurationMs,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            EnergyRecordResult.Failure(
                reason = t.message ?: "Failed to finalize channel energy profile",
                cause = t,
            )
        } finally {
            releaseResourcesSafely()
        }

        cachedFinishResult = result
        return result
    }

    /**
     * Exception-safe idempotent teardown that releases file descriptors on cancellation or failure.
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

    private fun ensureStarted() {
        if (started) {
            return
        }
        var createdFos: FileOutputStream? = null
        var createdBos: BufferedOutputStream? = null
        try {
            outputFile.parentFile?.mkdirs()
            val fos = FileOutputStream(outputFile)
            createdFos = fos
            val bos = BufferedOutputStream(fos, STREAM_BUFFER_BYTES)
            createdBos = bos
            fileOutputStream = fos
            bufferedOutputStream = bos
            started = true
        } catch (t: Throwable) {
            runCatching { createdBos?.close() }
            runCatching { createdFos?.close() }
            if (t is CancellationException) throw t
            throw t
        }
    }

    private fun accumulateStereoSample(bytes: ByteArray, index: Int) {
        val left = ((bytes[index].toInt() and 0xFF) or (bytes[index + 1].toInt() shl 8)).toShort().toDouble()
        val right = ((bytes[index + 2].toInt() and 0xFF) or (bytes[index + 3].toInt() shl 8)).toShort().toDouble()
        leftSumSquares += left * left
        rightSumSquares += right * right
        samplesInWindow += 1
    }

    private fun emitCurrentWindow() {
        val bos = bufferedOutputStream ?: error("Energy output stream is not open")
        val count = samplesInWindow.toDouble()
        val leftRms = clampRmsToSignedShortRange(sqrt(leftSumSquares / count))
        val rightRms = clampRmsToSignedShortRange(sqrt(rightSumSquares / count))

        ChannelEnergyProfileCodec.encodeSample(leftRms, rightRms, frameScratch, offset = 0)
        bos.write(frameScratch, 0, ChannelEnergyProfileCodec.FRAME_BYTES)

        leftSumSquares = 0.0
        rightSumSquares = 0.0
        samplesInWindow = 0
        writtenFrameCount += 1
        framesSinceFlush += 1

        if (framesSinceFlush >= flushIntervalFrames) {
            bos.flush()
            framesSinceFlush = 0
        }
    }

    private fun clampRmsToSignedShortRange(rawRms: Double): Int {
        if (!rawRms.isFinite() || rawRms <= 0.0) {
            return 0
        }
        return rawRms.roundToInt().coerceIn(0, Short.MAX_VALUE.toInt())
    }

    private fun releaseResourcesSafely() {
        val bos = bufferedOutputStream
        val fos = fileOutputStream
        bufferedOutputStream = null
        fileOutputStream = null
        runCatching { bos?.close() }
        runCatching { fos?.close() }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE: Int = 16_000
        const val DEFAULT_WINDOW_DURATION_MS: Long = 100L
        const val DEFAULT_FLUSH_INTERVAL_FRAMES: Int = 20

        private const val STEREO_SAMPLE_BYTES: Int = 4
        private const val STREAM_BUFFER_BYTES: Int = 4 * 1024
    }
}

/**
 * Lossless encoder/decoder for `chunk_xxxx.energy` 4-byte Big-Endian RMS profiles with
 * crash-truncation resilience.
 */
object ChannelEnergyProfileCodec {

    const val FRAME_BYTES: Int = 4

    /**
     * Writes one `(leftRms, rightRms)` sample as 4 Big-Endian bytes into [destination] at [offset],
     * clamping values into `0..32767` to prevent signed `Short` overflow.
     */
    fun encodeSample(
        leftRms: Int,
        rightRms: Int,
        destination: ByteArray,
        offset: Int = 0,
    ) {
        require(offset >= 0 && offset + FRAME_BYTES <= destination.size) {
            "Destination buffer too small: offset=$offset size=${destination.size}"
        }
        val safeLeft = leftRms.coerceIn(0, Short.MAX_VALUE.toInt())
        val safeRight = rightRms.coerceIn(0, Short.MAX_VALUE.toInt())
        destination[offset] = (safeLeft ushr 8).toByte()
        destination[offset + 1] = safeLeft.toByte()
        destination[offset + 2] = (safeRight ushr 8).toByte()
        destination[offset + 3] = safeRight.toByte()
    }

    /**
     * Reads all complete 4-byte frames from [file] into [ChannelEnergySample] instances suitable for
     * [com.audframe.core.domain.audio.DualChannelSpeakerAssigner].
     *
     * Missing files or files shorter than 4 bytes return an empty list; any 1..3 trailing bytes
     * from an unclean shutdown are discarded safely.
     */
    fun readProfile(file: File): List<ChannelEnergySample> = readProfileWithStats(file).samples

    /**
     * Reads [file] and returns both decoded frames and the count of discarded crash-truncated
     * trailing bytes (0..3).
     */
    fun readProfileWithStats(file: File): EnergyProfileDecodeResult {
        if (!file.isFile) {
            return EnergyProfileDecodeResult(samples = emptyList(), truncatedTailBytes = 0)
        }
        val fileLength = file.length()
        if (fileLength < FRAME_BYTES) {
            return EnergyProfileDecodeResult(
                samples = emptyList(),
                truncatedTailBytes = fileLength.toInt().coerceAtLeast(0),
            )
        }

        val expectedFrames = (fileLength / FRAME_BYTES).toInt()
        val samples = ArrayList<ChannelEnergySample>(expectedFrames)
        var leftoverBytes = 0

        BufferedInputStream(FileInputStream(file), READ_BUFFER_BYTES).use { input ->
            val chunk = ByteArray(READ_BUFFER_BYTES)
            val frame = ByteArray(FRAME_BYTES)
            var frameFilled = 0

            while (true) {
                val read = input.read(chunk)
                if (read <= 0) {
                    break
                }
                var cursor = 0
                if (frameFilled > 0) {
                    while (frameFilled < FRAME_BYTES && cursor < read) {
                        frame[frameFilled] = chunk[cursor]
                        frameFilled += 1
                        cursor += 1
                    }
                    if (frameFilled == FRAME_BYTES) {
                        samples.add(decodeFrame(frame, 0))
                        frameFilled = 0
                    }
                }
                while (cursor + FRAME_BYTES <= read) {
                    samples.add(decodeFrame(chunk, cursor))
                    cursor += FRAME_BYTES
                }
                while (cursor < read) {
                    frame[frameFilled] = chunk[cursor]
                    frameFilled += 1
                    cursor += 1
                }
            }
            leftoverBytes = frameFilled
        }

        return EnergyProfileDecodeResult(
            samples = samples,
            truncatedTailBytes = leftoverBytes,
        )
    }

    /**
     * Decodes a byte array slice into [EnergyProfileDecodeResult], discarding any 1..3 trailing bytes.
     */
    fun decodeBytes(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size,
    ): EnergyProfileDecodeResult {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) {
            "Invalid profile byte slice: offset=$offset length=$length size=${bytes.size}"
        }
        val frameCount = length / FRAME_BYTES
        val truncatedTail = length % FRAME_BYTES
        if (frameCount == 0) {
            return EnergyProfileDecodeResult(samples = emptyList(), truncatedTailBytes = truncatedTail)
        }
        val samples = ArrayList<ChannelEnergySample>(frameCount)
        var cursor = offset
        val fullEnd = offset + frameCount * FRAME_BYTES
        while (cursor < fullEnd) {
            samples.add(decodeFrame(bytes, cursor))
            cursor += FRAME_BYTES
        }
        return EnergyProfileDecodeResult(samples = samples, truncatedTailBytes = truncatedTail)
    }

    private fun decodeFrame(bytes: ByteArray, offset: Int): ChannelEnergySample {
        val rawLeft = ((bytes[offset].toInt() shl 8) or (bytes[offset + 1].toInt() and 0xFF)).toShort().toInt()
        val rawRight = ((bytes[offset + 2].toInt() shl 8) or (bytes[offset + 3].toInt() and 0xFF)).toShort().toInt()
        return ChannelEnergySample(
            leftRms = rawLeft.coerceIn(0, Short.MAX_VALUE.toInt()),
            rightRms = rawRight.coerceIn(0, Short.MAX_VALUE.toInt()),
        )
    }

    private const val READ_BUFFER_BYTES: Int = 8 * 1024
}
