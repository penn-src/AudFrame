package com.audframe.app.asr

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.audframe.core.domain.audio.WavParseException
import com.audframe.core.domain.audio.WavPcmParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Summary of a decoded 16 kHz mono audio stream.
 */
data class DecodedAudioInfo(
    val totalSamples: Long,
    val sampleRate: Int = M4aToPcm16Decoder.TARGET_SAMPLE_RATE,
) {
    val durationMs: Long
        get() = if (sampleRate > 0) (totalSamples * 1_000L) / sampleRate else 0L
}

/**
 * Abstraction for decoding local audio files into normalized 16 kHz mono float samples (`[-1f, 1f]`).
 */
interface AudioPcmDecoder {
    suspend fun decodeStreaming(
        audioFile: File,
        onChunk: suspend (samples: FloatArray, sampleCount: Int) -> Unit,
    ): DecodedAudioInfo

    suspend fun decodeToFloatArray(audioFile: File): FloatArray {
        val chunks = ArrayList<FloatArray>()
        var totalSamples = 0
        decodeStreaming(audioFile) { chunk, sampleCount ->
            if (sampleCount > 0) {
                chunks.add(if (sampleCount == chunk.size) chunk.copyOf() else chunk.copyOf(sampleCount))
                totalSamples += sampleCount
            }
        }
        val merged = FloatArray(totalSamples)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(merged, destinationOffset = offset)
            offset += chunk.size
        }
        return merged
    }
}

class PcmDecodeException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Pure-JVM helpers for normalizing PCM buffers, downmixing stereo/multi-channel audio to mono,
 * and linearly resampling arbitrary source sample rates (e.g. 44.1 kHz / 48 kHz) to 16 kHz.
 */
object PcmFloatMath {

    private const val PCM16_INV_SCALE: Float = 1f / 32_768f

    /**
     * Converts interleaved 16-bit little-endian PCM bytes into normalized mono float samples in `[-1f, 1f]`.
     * Stereo channels are averaged via `(L + R) * 0.5f`.
     */
    fun pcm16LeBytesToMonoFloat(
        pcmBytes: ByteArray,
        offset: Int = 0,
        length: Int = pcmBytes.size,
        channelCount: Int,
    ): FloatArray {
        require(channelCount > 0) { "channelCount must be positive: $channelCount" }
        require(offset >= 0 && length >= 0 && offset + length <= pcmBytes.size) {
            "Invalid PCM slice: offset=$offset length=$length size=${pcmBytes.size}"
        }
        val frameStrideBytes = channelCount * 2
        val frameCount = length / frameStrideBytes
        if (frameCount == 0) return FloatArray(0)

        val out = FloatArray(frameCount)
        var cursor = offset
        when (channelCount) {
            1 -> {
                for (i in 0 until frameCount) {
                    val sample = ((pcmBytes[cursor].toInt() and 0xFF) or (pcmBytes[cursor + 1].toInt() shl 8)).toShort()
                    out[i] = (sample.toFloat() * PCM16_INV_SCALE).coerceIn(-1f, 1f)
                    cursor += 2
                }
            }
            2 -> {
                for (i in 0 until frameCount) {
                    val left = ((pcmBytes[cursor].toInt() and 0xFF) or (pcmBytes[cursor + 1].toInt() shl 8)).toShort()
                    val right = ((pcmBytes[cursor + 2].toInt() and 0xFF) or (pcmBytes[cursor + 3].toInt() shl 8)).toShort()
                    val leftF = left.toFloat() * PCM16_INV_SCALE
                    val rightF = right.toFloat() * PCM16_INV_SCALE
                    out[i] = ((leftF + rightF) * 0.5f).coerceIn(-1f, 1f)
                    cursor += 4
                }
            }
            else -> {
                val invChannels = 1f / channelCount.toFloat()
                for (i in 0 until frameCount) {
                    var sum = 0f
                    for (ch in 0 until channelCount) {
                        val sample = ((pcmBytes[cursor].toInt() and 0xFF) or (pcmBytes[cursor + 1].toInt() shl 8)).toShort()
                        sum += sample.toFloat() * PCM16_INV_SCALE
                        cursor += 2
                    }
                    out[i] = (sum * invChannels).coerceIn(-1f, 1f)
                }
            }
        }
        return out
    }

    /**
     * Converts interleaved 32-bit IEEE float PCM bytes into normalized mono float samples in `[-1f, 1f]`.
     */
    fun pcmFloatLeBytesToMonoFloat(
        pcmBytes: ByteArray,
        offset: Int = 0,
        length: Int = pcmBytes.size,
        channelCount: Int,
    ): FloatArray {
        require(channelCount > 0) { "channelCount must be positive: $channelCount" }
        require(offset >= 0 && length >= 0 && offset + length <= pcmBytes.size) {
            "Invalid PCM slice: offset=$offset length=$length size=${pcmBytes.size}"
        }
        val frameStrideBytes = channelCount * 4
        val frameCount = length / frameStrideBytes
        if (frameCount == 0) return FloatArray(0)

        val buffer = ByteBuffer.wrap(pcmBytes, offset, frameCount * frameStrideBytes).order(ByteOrder.LITTLE_ENDIAN)
        val interleaved = FloatArray(frameCount * channelCount) {
            val v = buffer.float
            if (v.isNaN()) 0f else v.coerceIn(-1f, 1f)
        }
        return downmixToMono(interleaved, channelCount)
    }

    /**
     * Converts interleaved unsigned 8-bit PCM bytes (`[0, 255]`) into normalized mono float samples in `[-1f, 1f]`.
     */
    fun pcm8BitBytesToMonoFloat(
        pcmBytes: ByteArray,
        offset: Int = 0,
        length: Int = pcmBytes.size,
        channelCount: Int,
    ): FloatArray {
        require(channelCount > 0) { "channelCount must be positive: $channelCount" }
        require(offset >= 0 && length >= 0 && offset + length <= pcmBytes.size) {
            "Invalid PCM slice: offset=$offset length=$length size=${pcmBytes.size}"
        }
        val frameCount = length / channelCount
        if (frameCount == 0) return FloatArray(0)

        val interleaved = FloatArray(frameCount * channelCount) { idx ->
            val unsigned = pcmBytes[offset + idx].toInt() and 0xFF
            ((unsigned - 128) / 128f).coerceIn(-1f, 1f)
        }
        return downmixToMono(interleaved, channelCount)
    }

    /**
     * Downmixes interleaved float PCM samples to mono. Stereo uses `(L + R) * 0.5f`.
     */
    fun downmixToMono(
        interleaved: FloatArray,
        channelCount: Int,
        sampleCount: Int = interleaved.size,
    ): FloatArray {
        require(channelCount > 0) { "channelCount must be positive: $channelCount" }
        require(sampleCount in 0..interleaved.size) {
            "sampleCount ($sampleCount) out of range 0..${interleaved.size}"
        }
        val frameCount = sampleCount / channelCount
        if (frameCount == 0) return FloatArray(0)

        return when (channelCount) {
            1 -> interleaved.copyOf(frameCount)
            2 -> FloatArray(frameCount) { i ->
                val base = i * 2
                ((interleaved[base] + interleaved[base + 1]) * 0.5f).coerceIn(-1f, 1f)
            }
            else -> {
                val inv = 1f / channelCount.toFloat()
                FloatArray(frameCount) { i ->
                    val base = i * channelCount
                    var sum = 0f
                    for (ch in 0 until channelCount) {
                        sum += interleaved[base + ch]
                    }
                    (sum * inv).coerceIn(-1f, 1f)
                }
            }
        }
    }

    /**
     * One-shot linear interpolation resampler for mono float PCM.
     */
    fun resampleLinear(
        input: FloatArray,
        inputSampleRate: Int,
        targetSampleRate: Int = M4aToPcm16Decoder.TARGET_SAMPLE_RATE,
        sampleCount: Int = input.size,
    ): FloatArray {
        require(inputSampleRate > 0) { "inputSampleRate must be positive: $inputSampleRate" }
        require(targetSampleRate > 0) { "targetSampleRate must be positive: $targetSampleRate" }
        require(sampleCount in 0..input.size) { "sampleCount ($sampleCount) out of range 0..${input.size}" }
        if (sampleCount == 0) return FloatArray(0)
        if (inputSampleRate == targetSampleRate) return input.copyOf(sampleCount)

        val resampler = StreamingFloatResampler(targetSampleRate = targetSampleRate)
        val first = resampler.process(input, inputSampleRate, sampleCount)
        val tail = resampler.flush()
        if (tail.isEmpty()) return first
        val combined = FloatArray(first.size + tail.size)
        first.copyInto(combined, destinationOffset = 0)
        tail.copyInto(combined, destinationOffset = first.size)
        return combined
    }
}

/**
 * Stateful streaming linear-interpolation resampler for mono float PCM using exact rational phase
 * accumulation (`phaseNumerator / targetSampleRate`) so chunk boundaries never drift or click.
 */
class StreamingFloatResampler(
    private val targetSampleRate: Int = M4aToPcm16Decoder.TARGET_SAMPLE_RATE,
) {
    init {
        require(targetSampleRate > 0) { "targetSampleRate must be positive: $targetSampleRate" }
    }

    private var activeInputSampleRate: Int = 0
    private var hasPrevSample: Boolean = false
    private var prevSample: Float = 0f
    private var phaseNumerator: Long = 0L
    private var skipIncomingSamples: Int = 0

    fun process(
        monoSamples: FloatArray,
        inputSampleRate: Int,
        sampleCount: Int = monoSamples.size,
    ): FloatArray {
        require(inputSampleRate > 0) { "inputSampleRate must be positive: $inputSampleRate" }
        require(sampleCount in 0..monoSamples.size) {
            "sampleCount ($sampleCount) out of range 0..${monoSamples.size}"
        }
        if (sampleCount == 0) return FloatArray(0)

        if (activeInputSampleRate != inputSampleRate) {
            if (activeInputSampleRate != 0) {
                hasPrevSample = false
                phaseNumerator = 0L
                skipIncomingSamples = 0
            }
            activeInputSampleRate = inputSampleRate
        }

        if (inputSampleRate == targetSampleRate) {
            return monoSamples.copyOf(sampleCount)
        }

        val startIndex = if (skipIncomingSamples > 0) {
            val skipped = minOf(skipIncomingSamples, sampleCount)
            skipIncomingSamples -= skipped
            skipped
        } else {
            0
        }
        val remaining = sampleCount - startIndex
        if (remaining <= 0) return FloatArray(0)

        val availableCount = remaining + if (hasPrevSample) 1 else 0
        fun sampleAt(index: Int): Float = if (hasPrevSample) {
            if (index == 0) prevSample else monoSamples[startIndex + index - 1]
        } else {
            monoSamples[startIndex + index]
        }

        val rateLong = inputSampleRate.toLong()
        val targetLong = targetSampleRate.toLong()
        val estimatedOut = ((availableCount.toLong() * targetLong) / rateLong).toInt() + 4
        var out = FloatArray(estimatedOut.coerceAtLeast(16))
        var outCount = 0
        var cursor = 0

        while (true) {
            val sample: Float = if (phaseNumerator == 0L) {
                if (cursor >= availableCount) break
                sampleAt(cursor)
            } else {
                if (cursor + 1 >= availableCount) break
                val s0 = sampleAt(cursor)
                val s1 = sampleAt(cursor + 1)
                val frac = phaseNumerator.toDouble() / targetLong.toDouble()
                (s0 + (s1 - s0) * frac.toFloat()).coerceIn(-1f, 1f)
            }

            if (outCount == out.size) {
                out = out.copyOf(out.size * 2)
            }
            out[outCount++] = sample

            val nextPhase = phaseNumerator + rateLong
            cursor += (nextPhase / targetLong).toInt()
            phaseNumerator = nextPhase % targetLong
        }

        if (cursor < availableCount) {
            prevSample = sampleAt(cursor)
            hasPrevSample = true
        } else {
            hasPrevSample = false
            skipIncomingSamples = cursor - availableCount
        }

        return if (outCount == out.size) out else out.copyOf(outCount)
    }

    /**
     * Emits any trailing carried sample at end-of-stream and resets internal state.
     */
    fun flush(): FloatArray {
        val tail = if (hasPrevSample) floatArrayOf(prevSample) else FloatArray(0)
        reset()
        return tail
    }

    fun reset() {
        activeInputSampleRate = 0
        hasPrevSample = false
        prevSample = 0f
        phaseNumerator = 0L
        skipIncomingSamples = 0
    }
}

/**
 * Native zero-FFmpeg audio decoder powered by Android [MediaExtractor] + [MediaCodec], with
 * automatic [WavPcmParser] fallback for uncompressed `.wav` (`audio/raw`) files.
 *
 * Outputs streaming 16 kHz mono normalized Float PCM (`[-1f, 1f]`) so multi-minute chunks or
 * externally imported recordings do not require unbounded transient buffers.
 */
class M4aToPcm16Decoder(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AudioPcmDecoder {

    override suspend fun decodeStreaming(
        audioFile: File,
        onChunk: suspend (samples: FloatArray, sampleCount: Int) -> Unit,
    ): DecodedAudioInfo = withContext(ioDispatcher) {
        currentCoroutineContext().ensureActive()
        if (!audioFile.exists() || !audioFile.isFile || audioFile.length() == 0L) {
            throw PcmDecodeException("Audio file does not exist or is empty: ${audioFile.absolutePath}")
        }

        val isWavCandidate = audioFile.extension.equals("wav", ignoreCase = true) || isRiffWaveFile(audioFile)
        val resampler = StreamingFloatResampler(targetSampleRate = TARGET_SAMPLE_RATE)
        var totalSamples = 0L

        suspend fun emitResampled(monoFloat: FloatArray, sourceSampleRate: Int) {
            if (monoFloat.isEmpty()) return
            val resampled = resampler.process(monoFloat, sourceSampleRate)
            if (resampled.isNotEmpty()) {
                totalSamples += resampled.size
                onChunk(resampled, resampled.size)
            }
        }

        // Uncompressed RIFF/WAVE can be decoded cleanly without MediaCodec vendor quirks (and works on pure JVM tests).
        if (isWavCandidate) {
            val wavDecoded = tryDecodeWav(audioFile, ::emitResampled)
            if (wavDecoded) {
                val tail = resampler.flush()
                if (tail.isNotEmpty()) {
                    totalSamples += tail.size
                    onChunk(tail, tail.size)
                }
                return@withContext DecodedAudioInfo(totalSamples = totalSamples, sampleRate = TARGET_SAMPLE_RATE)
            }
        }

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(audioFile.absolutePath)
            val audioTrackIndex = findAudioTrackIndex(extractor)
            if (audioTrackIndex < 0) {
                throw PcmDecodeException("No audio track found in file: ${audioFile.name}")
            }

            extractor.selectTrack(audioTrackIndex)
            val trackFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.isBlank()) {
                throw PcmDecodeException("Missing audio MIME type for file: ${audioFile.name}")
            }

            val startedCodec = MediaCodec.createDecoderByType(mime)
            codec = startedCodec
            startedCodec.configure(trackFormat, null, null, 0)
            startedCodec.start()

            runDecodeLoop(
                extractor = extractor,
                codec = startedCodec,
                initialFormat = trackFormat,
                onMonoBlock = ::emitResampled,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: PcmDecodeException) {
            throw e
        } catch (t: Throwable) {
            throw PcmDecodeException("Failed to decode audio '${audioFile.name}': ${t.message}", t)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }

        val tail = resampler.flush()
        if (tail.isNotEmpty()) {
            totalSamples += tail.size
            onChunk(tail, tail.size)
        }

        DecodedAudioInfo(totalSamples = totalSamples, sampleRate = TARGET_SAMPLE_RATE)
    }

    private suspend fun runDecodeLoop(
        extractor: MediaExtractor,
        codec: MediaCodec,
        initialFormat: MediaFormat,
        onMonoBlock: suspend (monoFloat: FloatArray, sourceSampleRate: Int) -> Unit,
    ) {
        var currentSampleRate = initialFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, TARGET_SAMPLE_RATE)
        var currentChannelCount = initialFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
        var currentPcmEncoding = initialFormat.getIntegerOrDefault(KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)

        val bufferInfo = MediaCodec.BufferInfo()
        var scratchBytes = ByteArray(16 * 1024)
        var inputDone = false
        var outputDone = false

        while (!outputDone) {
            currentCoroutineContext().ensureActive()

            if (!inputDone) {
                val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                        ?: throw PcmDecodeException("MediaCodec returned null inputBuffer")
                    inputBuffer.clear()
                    val sampleSize = extractor.readSampleData(inputBuffer, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, ptsUs, 0)
                        extractor.advance()
                    }
                }
            }

            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
            when {
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val outFormat = codec.outputFormat
                    currentSampleRate = outFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, currentSampleRate)
                    currentChannelCount = outFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, currentChannelCount)
                    currentPcmEncoding = outFormat.getIntegerOrDefault(KEY_PCM_ENCODING, currentPcmEncoding)
                }

                outputIndex >= 0 -> {
                    val size = bufferInfo.size
                    val offset = bufferInfo.offset
                    val flags = bufferInfo.flags
                    var monoBlock: FloatArray? = null
                    try {
                        if (size > 0) {
                            val outBuffer = codec.getOutputBuffer(outputIndex)
                            if (outBuffer != null) {
                                outBuffer.position(offset)
                                outBuffer.limit(offset + size)
                                if (scratchBytes.size < size) {
                                    scratchBytes = ByteArray(maxOf(size, scratchBytes.size * 2))
                                }
                                outBuffer.get(scratchBytes, 0, size)
                                monoBlock = decodePcmBufferToMonoFloat(
                                    bytes = scratchBytes,
                                    length = size,
                                    channelCount = currentChannelCount,
                                    pcmEncoding = currentPcmEncoding,
                                )
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(outputIndex, false)
                    }

                    if (monoBlock != null && monoBlock.isNotEmpty()) {
                        onMonoBlock(monoBlock, currentSampleRate)
                    }

                    if ((flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
        }
    }

    private fun decodePcmBufferToMonoFloat(
        bytes: ByteArray,
        length: Int,
        channelCount: Int,
        pcmEncoding: Int,
    ): FloatArray = when (pcmEncoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> PcmFloatMath.pcmFloatLeBytesToMonoFloat(
            pcmBytes = bytes,
            offset = 0,
            length = length,
            channelCount = channelCount,
        )
        AudioFormat.ENCODING_PCM_8BIT -> PcmFloatMath.pcm8BitBytesToMonoFloat(
            pcmBytes = bytes,
            offset = 0,
            length = length,
            channelCount = channelCount,
        )
        else -> PcmFloatMath.pcm16LeBytesToMonoFloat(
            pcmBytes = bytes,
            offset = 0,
            length = length,
            channelCount = channelCount,
        )
    }

    private suspend fun tryDecodeWav(
        wavFile: File,
        onMonoBlock: suspend (monoFloat: FloatArray, sourceSampleRate: Int) -> Unit,
    ): Boolean {
        return try {
            BufferedInputStream(FileInputStream(wavFile)).use { input ->
                val header = WavPcmParser.parseHeader(input)
                val frameBytes = header.channelCount * (header.bitsPerSample / 8)
                val readChunkSize = ((WAV_CHUNK_BYTES / frameBytes).coerceAtLeast(1)) * frameBytes
                val buffer = ByteArray(readChunkSize)
                var remainingBytes = header.dataSizeBytes

                while (remainingBytes > 0L) {
                    currentCoroutineContext().ensureActive()
                    val toRead = minOf(buffer.size.toLong(), remainingBytes).toInt()
                    val read = input.read(buffer, 0, toRead)
                    if (read <= 0) break
                    remainingBytes -= read

                    val mono = when {
                        header.isIeeeFloat && header.bitsPerSample == 32 ->
                            PcmFloatMath.pcmFloatLeBytesToMonoFloat(buffer, 0, read, header.channelCount)
                        header.bitsPerSample == 8 ->
                            PcmFloatMath.pcm8BitBytesToMonoFloat(buffer, 0, read, header.channelCount)
                        header.bitsPerSample == 16 ->
                            PcmFloatMath.pcm16LeBytesToMonoFloat(buffer, 0, read, header.channelCount)
                        else -> {
                            // Fall back to MediaCodec if an exotic WAV bit-depth is encountered.
                            return false
                        }
                    }
                    if (mono.isNotEmpty()) {
                        onMonoBlock(mono, header.sampleRate)
                    }
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: WavParseException) {
            false
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("audio/", ignoreCase = true)) {
                return index
            }
        }
        return -1
    }

    private fun isRiffWaveFile(file: File): Boolean {
        val header = ByteArray(12)
        val read = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(0)
        if (read < 12) return false
        return header[0] == 'R'.code.toByte() &&
            header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() &&
            header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() &&
            header[9] == 'A'.code.toByte() &&
            header[10] == 'V'.code.toByte() &&
            header[11] == 'E'.code.toByte()
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, defaultValue: Int): Int =
        if (containsKey(key)) getInteger(key) else defaultValue

    companion object {
        const val TARGET_SAMPLE_RATE: Int = 16_000
        private const val CODEC_TIMEOUT_US: Long = 10_000L
        private const val WAV_CHUNK_BYTES: Int = 16 * 1024
        private const val KEY_PCM_ENCODING: String = "pcm-encoding"
    }
}
