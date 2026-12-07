package com.audframe.app.recording

import org.junit.Assert.assertEquals
import org.junit.Test

class WaveformAmplitudeCalculatorTest {

    @Test
    fun `mono computes normalized peak and mirrors left to right`() {
        val pcm = pcm16Le(0, 8_192, -16_384, 4_096)

        val (left, right) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = pcm,
            bytesRead = pcm.size,
            channelCount = 1,
        )

        assertEquals(0.5f, left, 1e-5f)
        assertEquals(left, right, 0f)
    }

    @Test
    fun `stereo computes independent left and right normalized peaks`() {
        val pcm = pcm16Le(
            8_192, -16_384,
            -24_576, 4_096,
        )

        val (left, right) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = pcm,
            bytesRead = pcm.size,
            channelCount = 2,
        )

        assertEquals(0.75f, left, 1e-5f)
        assertEquals(0.5f, right, 1e-5f)
    }

    @Test
    fun `short min value normalizes to exactly one without overflow`() {
        val monoPcm = pcm16Le(Short.MIN_VALUE.toInt())
        val (monoLeft, monoRight) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = monoPcm,
            bytesRead = monoPcm.size,
            channelCount = 1,
        )
        assertEquals(1.0f, monoLeft, 0f)
        assertEquals(1.0f, monoRight, 0f)

        val stereoPcm = pcm16Le(
            Short.MIN_VALUE.toInt(), 8_192,
            4_096, Short.MIN_VALUE.toInt(),
        )
        val (stereoLeft, stereoRight) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = stereoPcm,
            bytesRead = stereoPcm.size,
            channelCount = 2,
        )
        assertEquals(1.0f, stereoLeft, 0f)
        assertEquals(1.0f, stereoRight, 0f)
    }

    @Test
    fun `stereo ignores unaligned trailing bytes without out of bounds`() {
        // 3 stereo frames = 12 bytes; trailing incomplete frames must be skipped safely.
        val pcm6 = pcm16Le(16_384, 8_192, 32_767).copyOf(6)
        val (left6, right6) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = pcm6,
            bytesRead = 6,
            channelCount = 2,
        )
        assertEquals(0.5f, left6, 1e-5f)
        assertEquals(0.25f, right6, 1e-5f)

        val pcm7 = pcm16Le(16_384, 8_192, 32_767, 32_767).copyOf(7)
        val (left7, right7) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = pcm7,
            bytesRead = 7,
            channelCount = 2,
        )
        assertEquals(0.5f, left7, 1e-5f)
        assertEquals(0.25f, right7, 1e-5f)

        val pcm10 = pcm16Le(
            8_192, 4_096,
            -16_384, 24_576,
            Short.MIN_VALUE.toInt(),
        )
        assertEquals(10, pcm10.size)
        val (left10, right10) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = pcm10,
            bytesRead = 10,
            channelCount = 2,
        )
        assertEquals(0.5f, left10, 1e-5f)
        assertEquals(0.75f, right10, 1e-5f)
    }

    @Test
    fun `short buffers below one frame return zero amplitude`() {
        val pcm3 = byteArrayOf(0x00, 0x40, 0x00)
        assertEquals(0f to 0f, WaveformAmplitudeCalculator.computePeakAmplitude(pcm3, bytesRead = 3, channelCount = 2))
        assertEquals(0f to 0f, WaveformAmplitudeCalculator.computePeakAmplitude(pcm3, bytesRead = 1, channelCount = 1))
        assertEquals(0f to 0f, WaveformAmplitudeCalculator.computePeakAmplitude(pcm3, bytesRead = 0, channelCount = 1))
    }

    @Test
    fun `mono ignores trailing odd byte and clamps bytesRead to buffer length`() {
        val pcm = byteArrayOf(0x00, 0x40, 0x7F) // 16384 followed by 1 trailing byte
        val (left, right) = WaveformAmplitudeCalculator.computePeakAmplitude(
            pcmBytes = pcm,
            bytesRead = 10,
            channelCount = 1,
        )
        assertEquals(0.5f, left, 1e-5f)
        assertEquals(0.5f, right, 1e-5f)
    }

    private fun pcm16Le(vararg samples: Int): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val s = samples[i].toShort().toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }
        return out
    }
}
