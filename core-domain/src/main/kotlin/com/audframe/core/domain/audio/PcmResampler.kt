package com.audframe.core.domain.audio

import kotlin.math.roundToInt

/**
 * Tail frame emitted by [PcmResampler.flushFinalFrame].
 *
 * [frame] is always zero-padded to [PcmResampler.FRAME_SAMPLES] (512) so VAD models that require
 * fixed frame sizes can evaluate the tail, while [validSampleCount] lets AAC writers avoid
 * appending trailing padding silence.
 */
data class FinalPcmFrame(
    val frame: ShortArray,
    val validSampleCount: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FinalPcmFrame) return false
        return validSampleCount == other.validSampleCount && frame.contentEquals(other.frame)
    }

    override fun hashCode(): Int = 31 * frame.contentHashCode() + validSampleCount
}

/**
 * Streaming multi-channel PCM resampler producing fixed 512-sample (32 ms) 16 kHz mono frames.
 *
 * Uses exact rational phase accumulation (`phaseNumerator / 16_000`) with linear interpolation so
 * multi-hour audio imports never accumulate floating-point drift or retain large PCM arrays.
 */
class PcmResampler(
    private val targetSampleRate: Int = TARGET_SAMPLE_RATE,
    private val frameSize: Int = FRAME_SAMPLES,
) {
    init {
        require(targetSampleRate > 0) { "targetSampleRate must be positive: $targetSampleRate" }
        require(frameSize > 0) { "frameSize must be positive: $frameSize" }
    }

    private val outputBuffer = ShortArray(frameSize)
    private var outputCount: Int = 0

    private var activeInputSampleRate: Int = 0
    private var activeChannelCount: Int = 0

    private var hasPrevMono: Boolean = false
    private var prevMono: Short = 0
    private var phaseNumerator: Long = 0L
    private var skipIncomingSamples: Int = 0

    private var monoScratch = ShortArray(INITIAL_MONO_SCRATCH_SAMPLES)
    private var pcm16Scratch = ShortArray(INITIAL_MONO_SCRATCH_SAMPLES)
    private var hasPendingPcmByte: Boolean = false
    private var pendingPcmByte: Byte = 0

    fun push(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        channelCount: Int,
        inputSampleRate: Int,
        onFrame: (ShortArray) -> Unit,
    ) {
        require(channelCount > 0) { "channelCount must be positive: $channelCount" }
        require(inputSampleRate > 0) { "inputSampleRate must be positive: $inputSampleRate" }
        require(sampleCount in 0..samples.size) {
            "sampleCount ($sampleCount) out of range 0..${samples.size}"
        }
        val frameCount = sampleCount / channelCount
        if (frameCount == 0) return

        if (activeInputSampleRate != inputSampleRate || activeChannelCount != channelCount) {
            if (activeInputSampleRate != 0) {
                // Format changed mid-stream (e.g., MediaCodec INFO_OUTPUT_FORMAT_CHANGED):
                // reset source-stream interpolation state while keeping already-resampled output.
                hasPrevMono = false
                phaseNumerator = 0L
                skipIncomingSamples = 0
            }
            activeInputSampleRate = inputSampleRate
            activeChannelCount = channelCount
        }

        val startFrame = if (skipIncomingSamples > 0) {
            val skipped = minOf(skipIncomingSamples, frameCount)
            skipIncomingSamples -= skipped
            skipped
        } else {
            0
        }
        val remainingFrames = frameCount - startFrame
        if (remainingFrames <= 0) return

        ensureMonoScratch(remainingFrames)
        downmixToMono(
            samples = samples,
            startInputFrame = startFrame,
            frameCount = remainingFrames,
            channelCount = channelCount,
        )

        val availableCount = remainingFrames + if (hasPrevMono) 1 else 0
        fun sampleAt(index: Int): Short = if (hasPrevMono) {
            if (index == 0) prevMono else monoScratch[index - 1]
        } else {
            monoScratch[index]
        }

        var cursor = 0
        val rateLong = inputSampleRate.toLong()
        val targetLong = targetSampleRate.toLong()

        while (true) {
            val outSample: Short = if (phaseNumerator == 0L) {
                if (cursor >= availableCount) break
                sampleAt(cursor)
            } else {
                if (cursor + 1 >= availableCount) break
                val s0 = sampleAt(cursor).toInt()
                val s1 = sampleAt(cursor + 1).toInt()
                val frac = phaseNumerator.toDouble() / targetLong
                (s0 + (s1 - s0) * frac).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            outputBuffer[outputCount++] = outSample
            if (outputCount == frameSize) {
                onFrame(outputBuffer.copyOf())
                outputCount = 0
            }

            val nextPhase = phaseNumerator + rateLong
            cursor += (nextPhase / targetLong).toInt()
            phaseNumerator = nextPhase % targetLong
        }

        if (cursor < availableCount) {
            // Only reachable when phaseNumerator > 0 and cursor == availableCount - 1.
            prevMono = sampleAt(cursor)
            hasPrevMono = true
        } else {
            hasPrevMono = false
            skipIncomingSamples = cursor - availableCount
        }
    }

    /**
     * Convenience wrapper for streaming 16-bit little-endian PCM byte buffers (e.g. MediaCodec
     * output buffers), carrying any odd trailing byte cleanly across calls.
     */
    fun pushPcm16Le(
        pcmBytes: ByteArray,
        offset: Int = 0,
        length: Int = pcmBytes.size,
        channelCount: Int,
        inputSampleRate: Int,
        onFrame: (ShortArray) -> Unit,
    ) {
        require(channelCount > 0) { "channelCount must be positive: $channelCount" }
        require(inputSampleRate > 0) { "inputSampleRate must be positive: $inputSampleRate" }
        require(offset >= 0 && length >= 0 && offset + length <= pcmBytes.size) {
            "Invalid PCM slice: offset=$offset length=$length size=${pcmBytes.size}"
        }
        if (length == 0) return

        val totalBytes = length + if (hasPendingPcmByte) 1 else 0
        val shortCount = totalBytes / 2
        if (shortCount == 0) {
            pendingPcmByte = pcmBytes[offset]
            hasPendingPcmByte = true
            return
        }

        if (pcm16Scratch.size < shortCount) {
            pcm16Scratch = ShortArray(maxOf(shortCount, pcm16Scratch.size * 2))
        }

        var byteCursor = offset
        var shortIndex = 0
        if (hasPendingPcmByte) {
            val lo = pendingPcmByte.toInt() and 0xFF
            val hi = pcmBytes[byteCursor++].toInt() shl 8
            pcm16Scratch[shortIndex++] = (lo or hi).toShort()
            hasPendingPcmByte = false
        }

        val end = offset + length
        while (byteCursor + 1 < end) {
            val lo = pcmBytes[byteCursor].toInt() and 0xFF
            val hi = pcmBytes[byteCursor + 1].toInt() shl 8
            pcm16Scratch[shortIndex++] = (lo or hi).toShort()
            byteCursor += 2
        }

        if (byteCursor < end) {
            pendingPcmByte = pcmBytes[byteCursor]
            hasPendingPcmByte = true
        }

        // Align sample count to complete channel frames; carry remaining channel samples only if needed.
        val usableSamples = (shortCount / channelCount) * channelCount
        if (usableSamples > 0) {
            push(
                samples = pcm16Scratch,
                sampleCount = usableSamples,
                channelCount = channelCount,
                inputSampleRate = inputSampleRate,
                onFrame = onFrame,
            )
        }
    }

    /**
     * Flushes any trailing interpolated sample and buffered sub-frame as a single zero-padded
     * [FinalPcmFrame], or returns `null` if no buffered audio remains.
     */
    fun flushFinalFrame(): FinalPcmFrame? {
        if (hasPrevMono) {
            outputBuffer[outputCount++] = prevMono
            hasPrevMono = false
            phaseNumerator = 0L
            skipIncomingSamples = 0
            if (outputCount == frameSize) {
                val full = outputBuffer.copyOf()
                outputCount = 0
                return FinalPcmFrame(frame = full, validSampleCount = frameSize)
            }
        }
        hasPendingPcmByte = false
        if (outputCount == 0) {
            reset()
            return null
        }
        val valid = outputCount
        val padded = ShortArray(frameSize)
        outputBuffer.copyInto(padded, destinationOffset = 0, startIndex = 0, endIndex = valid)
        reset()
        return FinalPcmFrame(frame = padded, validSampleCount = valid)
    }

    fun reset() {
        outputCount = 0
        activeInputSampleRate = 0
        activeChannelCount = 0
        hasPrevMono = false
        prevMono = 0
        phaseNumerator = 0L
        skipIncomingSamples = 0
        hasPendingPcmByte = false
    }

    private fun ensureMonoScratch(needed: Int) {
        if (monoScratch.size < needed) {
            monoScratch = ShortArray(maxOf(needed, monoScratch.size * 2))
        }
    }

    private fun downmixToMono(
        samples: ShortArray,
        startInputFrame: Int,
        frameCount: Int,
        channelCount: Int,
    ) {
        var src = startInputFrame * channelCount
        when (channelCount) {
            1 -> samples.copyInto(monoScratch, destinationOffset = 0, startIndex = src, endIndex = src + frameCount)
            2 -> {
                for (i in 0 until frameCount) {
                    val mixed = (samples[src].toInt() + samples[src + 1].toInt()) / 2
                    monoScratch[i] = mixed.toShort()
                    src += 2
                }
            }
            else -> {
                for (i in 0 until frameCount) {
                    var sum = 0L
                    for (ch in 0 until channelCount) {
                        sum += samples[src + ch].toLong()
                    }
                    monoScratch[i] = (sum / channelCount)
                        .coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong())
                        .toShort()
                    src += channelCount
                }
            }
        }
    }

    companion object {
        const val TARGET_SAMPLE_RATE: Int = 16_000
        const val FRAME_SAMPLES: Int = 512
        private const val INITIAL_MONO_SCRATCH_SAMPLES: Int = 4096
    }
}
