package com.audframe.app.asr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class M4aToPcm16DecoderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun pcm16LeBytesToMonoFloat_normalizesMonoEndpoints() {
        val bytes = shortsToLeBytes(shortArrayOf(Short.MIN_VALUE, 0, Short.MAX_VALUE, 16_384, -16_384))
        val mono = PcmFloatMath.pcm16LeBytesToMonoFloat(bytes, channelCount = 1)

        assertEquals(5, mono.size)
        assertEquals(-1.0f, mono[0], 1e-5f)
        assertEquals(0.0f, mono[1], 1e-5f)
        assertEquals(32_767f / 32_768f, mono[2], 1e-5f)
        assertEquals(0.5f, mono[3], 1e-5f)
        assertEquals(-0.5f, mono[4], 1e-5f)
    }

    @Test
    fun pcm16LeBytesToMonoFloat_downmixesStereoByAveragingChannels() {
        // Pair 0: (L=+0.5, R=-0.5) => 0.0
        // Pair 1: (L=+0.5, R=+0.25) => +0.375
        val bytes = shortsToLeBytes(shortArrayOf(16_384, -16_384, 16_384, 8_192))
        val mono = PcmFloatMath.pcm16LeBytesToMonoFloat(bytes, channelCount = 2)

        assertEquals(2, mono.size)
        assertEquals(0.0f, mono[0], 1e-5f)
        assertEquals(0.375f, mono[1], 1e-5f)
    }

    @Test
    fun downmixToMono_averagesLeftAndRightFloatSamples() {
        val interleaved = floatArrayOf(0.8f, 0.2f, -1.0f, 1.0f, 0.4f, 0.6f)
        val mono = PcmFloatMath.downmixToMono(interleaved, channelCount = 2)

        assertEquals(3, mono.size)
        assertEquals(0.5f, mono[0], 1e-6f)
        assertEquals(0.0f, mono[1], 1e-6f)
        assertEquals(0.5f, mono[2], 1e-6f)
    }

    @Test
    fun resampleLinear_16kPassthroughIsExact() {
        val input = floatArrayOf(-0.75f, -0.25f, 0.0f, 0.25f, 0.75f)
        val output = PcmFloatMath.resampleLinear(input, inputSampleRate = 16_000, targetSampleRate = 16_000)

        assertEquals(input.size, output.size)
        for (i in input.indices) {
            assertEquals(input[i], output[i], 0f)
        }
    }

    @Test
    fun resampleLinear_48kTo16kDownsamplesExact3To1() {
        // 480 samples @ 48 kHz = 10 ms => 160 samples @ 16 kHz.
        val input = FloatArray(480) { i -> (i / 480f) * 2f - 1f }
        val output = PcmFloatMath.resampleLinear(input, inputSampleRate = 48_000, targetSampleRate = 16_000)

        assertEquals(160, output.size)
        for (i in output.indices) {
            assertEquals(input[i * 3], output[i], 1e-5f)
        }
    }

    @Test
    fun resampleLinear_44100To16kPreservesDurationAndLinearRamp() {
        // 1 second @ 44.1 kHz => ~16,000 samples @ 16 kHz.
        val input = FloatArray(44_100) { i -> i.toFloat() / 44_100f }
        val output = PcmFloatMath.resampleLinear(input, inputSampleRate = 44_100, targetSampleRate = 16_000)

        assertTrue("Expected ~16000 samples, got ${output.size}", output.size in 15_999..16_001)
        assertEquals(0f, output.first(), 1e-4f)
        assertEquals(0.5f, output[output.size / 2], 1e-3f)
        assertTrue(output.last() > 0.99f)
    }

    @Test
    fun streamingFloatResampler_matchesOneShotResamplingAcrossChunkBoundaries() {
        val input = FloatArray(4_410) { i -> kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 44_100.0).toFloat() }
        val oneShot = PcmFloatMath.resampleLinear(input, inputSampleRate = 44_100, targetSampleRate = 16_000)

        val streaming = StreamingFloatResampler(targetSampleRate = 16_000)
        val collected = ArrayList<Float>()
        var offset = 0
        val chunkSize = 257 // deliberately prime/unaligned chunk size
        while (offset < input.size) {
            val end = minOf(offset + chunkSize, input.size)
            val slice = input.copyOfRange(offset, end)
            val out = streaming.process(slice, inputSampleRate = 44_100)
            out.forEach { collected.add(it) }
            offset = end
        }
        streaming.flush().forEach { collected.add(it) }

        assertEquals(oneShot.size, collected.size)
        for (i in oneShot.indices) {
            assertEquals(oneShot[i], collected[i], 1e-5f)
        }
    }

    @Test
    fun decoder_decodesStereo48kWavToMono16kNormalizedFloats() = runTest {
        // Build a 100ms stereo 48kHz 16-bit PCM WAV where L=+16384 (+0.5) and R=0 => mono=+0.25.
        val frameCount = 4_800
        val pcmShorts = ShortArray(frameCount * 2) { idx -> if (idx % 2 == 0) 16_384 else 0 }
        val wavFile = writePcm16Wav(
            file = tempFolder.newFile("stereo_48k.wav"),
            sampleRate = 48_000,
            channelCount = 2,
            pcmSamples = pcmShorts,
        )

        val decoder = M4aToPcm16Decoder()
        val decoded = decoder.decodeToFloatArray(wavFile)

        assertEquals(1_600, decoded.size)
        for (sample in decoded) {
            assertEquals(0.25f, sample, 1e-4f)
        }
    }

    @Test(expected = CancellationException::class)
    fun decoder_propagatesCancellationException() = runTest {
        val pcmShorts = ShortArray(48_000) { 8_192 }
        val wavFile = writePcm16Wav(
            file = tempFolder.newFile("cancel_test.wav"),
            sampleRate = 16_000,
            channelCount = 1,
            pcmSamples = pcmShorts,
        )

        val decoder = M4aToPcm16Decoder()
        decoder.decodeStreaming(wavFile) { _, _ ->
            cancel("Cancelled mid-decode")
        }
    }

    private fun shortsToLeBytes(samples: ShortArray): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { bb.putShort(it) }
        return bb.array()
    }

    private fun writePcm16Wav(
        file: File,
        sampleRate: Int,
        channelCount: Int,
        pcmSamples: ShortArray,
    ): File {
        val dataBytes = shortsToLeBytes(pcmSamples)
        val byteRate = sampleRate * channelCount * 2
        val blockAlign = channelCount * 2
        val baos = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channelCount.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.size)
        }
        baos.write(header.array())
        baos.write(dataBytes)
        file.writeBytes(baos.toByteArray())
        return file
    }
}
