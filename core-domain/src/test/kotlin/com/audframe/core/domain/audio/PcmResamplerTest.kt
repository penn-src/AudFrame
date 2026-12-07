package com.audframe.core.domain.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PcmResamplerTest {

    @Test
    fun `16khz mono streams exact 512-sample frames and preserves remainder across pushes`() {
        val resampler = PcmResampler()
        val frames = mutableListOf<ShortArray>()

        // Push 300 + 300 = 600 samples -> should emit 1 full frame (512) with 88 buffered.
        val part1 = ShortArray(300) { it.toShort() }
        val part2 = ShortArray(300) { (300 + it).toShort() }

        resampler.push(part1, channelCount = 1, inputSampleRate = 16_000) { frames += it }
        assertEquals(0, frames.size)

        resampler.push(part2, channelCount = 1, inputSampleRate = 16_000) { frames += it }
        assertEquals(1, frames.size)
        assertEquals(512, frames[0].size)
        for (i in 0 until 512) {
            assertEquals(i.toShort(), frames[0][i])
        }

        val tail = resampler.flushFinalFrame()
        assertNotNull(tail)
        assertEquals(512, tail!!.frame.size)
        assertEquals(88, tail.validSampleCount)
        for (i in 0 until 88) {
            assertEquals((512 + i).toShort(), tail.frame[i])
        }
        for (i in 88 until 512) {
            assertEquals(0.toShort(), tail.frame[i])
        }
        assertNull(resampler.flushFinalFrame())
    }

    @Test
    fun `stereo and multichannel audio downmixes to mono average without overflow`() {
        val resampler = PcmResampler()
        val emitted = mutableListOf<Short>()

        // 2ch: (30000, 30000) -> 30000, (-30000, 10000) -> -10000
        val stereo = ShortArray(512 * 2) { index ->
            if (index % 2 == 0) 30_000 else 10_000
        }
        resampler.push(stereo, channelCount = 2, inputSampleRate = 16_000) { frame ->
            frame.forEach { emitted += it }
        }
        assertEquals(512, emitted.size)
        assertTrue(emitted.all { it == 20_000.toShort() })

        // 4ch extreme positive values must not overflow Int16 during summation
        val quadResampler = PcmResampler()
        val quad = ShortArray(512 * 4) { 32_767 }
        val quadFrames = mutableListOf<ShortArray>()
        quadResampler.push(quad, channelCount = 4, inputSampleRate = 16_000) { quadFrames += it }
        assertEquals(1, quadFrames.size)
        assertTrue(quadFrames[0].all { it == 32_767.toShort() })
    }

    @Test
    fun `48khz and 44100hz and 8khz and 22050hz resample to accurate 16khz durations and frequency`() {
        listOf(8_000, 16_000, 22_050, 44_100, 48_000).forEach { inputRate ->
            val resampler = PcmResampler()
            val totalOutput = mutableListOf<Short>()

            // 1 second of 440 Hz stereo sine wave pushed in odd chunk sizes to test phase continuity
            val totalInputFrames = inputRate
            val interleaved = ShortArray(totalInputFrames * 2) { idx ->
                val sampleIndex = idx / 2
                val v = (sin(2.0 * PI * 440.0 * sampleIndex / inputRate) * 20_000.0).toInt().toShort()
                v
            }

            var cursor = 0
            val stepSamples = 777 * 2 // odd sample count per push
            while (cursor < interleaved.size) {
                val count = minOf(stepSamples, interleaved.size - cursor)
                val slice = interleaved.copyOfRange(cursor, cursor + count)
                resampler.push(slice, channelCount = 2, inputSampleRate = inputRate) { frame ->
                    frame.forEach { totalOutput += it }
                }
                cursor += count
            }
            resampler.flushFinalFrame()?.let { tail ->
                for (i in 0 until tail.validSampleCount) {
                    totalOutput += tail.frame[i]
                }
            }

            // 1 second at 16 kHz should yield ~16000 samples (within +-2 samples for boundary rounding)
            assertTrue(
                abs(totalOutput.size - 16_000) <= 2,
                "Expected ~16000 output samples for $inputRate Hz, got ${totalOutput.size}",
            )

            // Verify dominant signal energy around 440 Hz via zero-crossing count (~880 crossings in 1 sec)
            var zeroCrossings = 0
            for (i in 1 until totalOutput.size) {
                val prev = totalOutput[i - 1].toInt()
                val curr = totalOutput[i].toInt()
                if ((prev < 0 && curr >= 0) || (prev >= 0 && curr < 0)) {
                    zeroCrossings++
                }
            }
            assertTrue(
                abs(zeroCrossings - 880) <= 4,
                "Expected ~880 zero crossings for 440Hz @ $inputRate Hz, got $zeroCrossings",
            )
        }
    }

    @Test
    fun `pushPcm16Le handles odd byte splits cleanly across calls`() {
        val resampler = PcmResampler()
        val collected = mutableListOf<Short>()
        val pcmBytes = ByteArray(512 * 2) { i ->
            val sampleIdx = i / 2
            val sample = (sampleIdx * 10).toShort()
            if (i % 2 == 0) (sample.toInt() and 0xFF).toByte() else ((sample.toInt() shr 8) and 0xFF).toByte()
        }

        // Split at an odd byte boundary (333 bytes, then rest)
        resampler.pushPcm16Le(pcmBytes, offset = 0, length = 333, channelCount = 1, inputSampleRate = 16_000) {
            it.forEach(collected::add)
        }
        assertEquals(0, collected.size)

        resampler.pushPcm16Le(pcmBytes, offset = 333, length = pcmBytes.size - 333, channelCount = 1, inputSampleRate = 16_000) {
            it.forEach(collected::add)
        }
        assertEquals(512, collected.size)
        for (i in 0 until 512) {
            assertEquals((i * 10).toShort(), collected[i])
        }
    }

    @Test
    fun `invalid channel count or sample rate throws IllegalArgumentException`() {
        val resampler = PcmResampler()
        assertThrows<IllegalArgumentException> {
            resampler.push(shortArrayOf(1, 2), channelCount = 0, inputSampleRate = 16_000) {}
        }
        assertThrows<IllegalArgumentException> {
            resampler.push(shortArrayOf(1, 2), channelCount = 1, inputSampleRate = 0) {}
        }
    }
}
