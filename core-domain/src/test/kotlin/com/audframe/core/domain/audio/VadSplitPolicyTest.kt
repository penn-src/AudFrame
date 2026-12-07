package com.audframe.core.domain.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VadSplitPolicyTest {

    @Test
    fun `long silence before soft limit never splits`() {
        val policy = VadSplitPolicy(VadSplitConfig(softLimitMs = 2_000L, hardLimitMs = 3_000L))

        val snapshots = repeatFrames(policy, probability = 0f, count = 10, frameDurationMs = 100L)

        assertEquals(VadSplitDecision.CONTINUE, snapshots.last().decision)
        assertEquals(1_000L, snapshots.last().chunkDurationMs)
        assertEquals(1_000L, snapshots.last().consecutiveSilenceMs)
    }

    @Test
    fun `silence reaching pause threshold at soft limit splits immediately`() {
        val policy = VadSplitPolicy(VadSplitConfig(softLimitMs = 1_000L, hardLimitMs = 2_000L))

        val snapshots = repeatFrames(policy, probability = 0f, count = 10, frameDurationMs = 100L)

        assertEquals(VadSplitDecision.SPLIT_ON_SILENCE, snapshots.last().decision)
        assertEquals(1_000L, snapshots.last().chunkDurationMs)
        assertFalse(snapshots.last().hasSpeech)
    }

    @Test
    fun `default soft limit splits a silent chunk after four minutes`() {
        val policy = VadSplitPolicy()

        val last = repeatFrames(policy, probability = 0f, count = 7_500, frameDurationMs = 32L).last()

        assertEquals(240_000L, last.chunkDurationMs)
        assertEquals(VadSplitDecision.SPLIT_ON_SILENCE, last.decision)
        assertFalse(last.hasSpeech)
    }

    @Test
    fun `speech interrupts short silence and clears the consecutive silence count`() {
        val policy = VadSplitPolicy(VadSplitConfig(softLimitMs = 1_000L, hardLimitMs = 2_000L))
        repeatFrames(policy, probability = 1f, count = 5, frameDurationMs = 100L)
        val beforeInterruption = repeatFrames(policy, probability = 0f, count = 5, frameDurationMs = 100L).last()
        val afterInterruption = policy.onFrame(speechProbability = 1f, frameDurationMs = 100L)

        assertEquals(VadSplitDecision.CONTINUE, beforeInterruption.decision)
        assertEquals(500L, beforeInterruption.consecutiveSilenceMs)
        assertEquals(0L, afterInterruption.consecutiveSilenceMs)
        assertEquals(VadSplitDecision.CONTINUE, afterInterruption.decision)

        val afterPause = repeatFrames(policy, probability = 0f, count = 6, frameDurationMs = 100L).last()
        assertEquals(VadSplitDecision.SPLIT_ON_SILENCE, afterPause.decision)
    }

    @Test
    fun `continuous speech forces a split at the six minute hard limit`() {
        val policy = VadSplitPolicy()

        val snapshots = repeatFrames(policy, probability = 1f, count = 360, frameDurationMs = 1_000L)

        assertEquals(VadSplitDecision.SPLIT_HARD_LIMIT, snapshots.last().decision)
        assertEquals(360_000L, snapshots.last().chunkDurationMs)
        assertEquals(360_000L, snapshots.last().speechDurationMs)
    }

    @Test
    fun `hard limit takes priority when silence and hard limit are reached together`() {
        val policy = VadSplitPolicy(
            VadSplitConfig(
                softLimitMs = 500L,
                hardLimitMs = 1_000L,
                minSilencePauseToSplitMs = 1_000L,
            ),
        )

        val last = repeatFrames(policy, probability = 0f, count = 10, frameDurationMs = 100L).last()

        assertEquals(VadSplitDecision.SPLIT_HARD_LIMIT, last.decision)
    }

    @Test
    fun `pure silence and isolated speech spikes do not mark a chunk as speech`() {
        val silencePolicy = VadSplitPolicy()
        val spikePolicy = VadSplitPolicy()
        repeatFrames(silencePolicy, probability = 0f, count = 20, frameDurationMs = 100L)
        repeatFrames(spikePolicy, probability = 0f, count = 5, frameDurationMs = 100L)
        repeatFrames(spikePolicy, probability = 1f, count = 1, frameDurationMs = 100L)

        assertFalse(silencePolicy.finalizeChunk().hasSpeech)
        assertFalse(spikePolicy.finalizeChunk().hasSpeech)
        assertEquals(100L, spikePolicy.finalizeChunk().speechDurationMs)
    }

    @Test
    fun `finalize and reset clear all state for the next chunk`() {
        val policy = VadSplitPolicy()
        repeatFrames(policy, probability = 1f, count = 3, frameDurationMs = 100L)

        assertEquals(ChunkVadSummary(300L, 300L, true), policy.finalizeChunk())
        policy.reset()
        val next = policy.onFrame(speechProbability = 0f, frameDurationMs = 32L)

        assertEquals(32L, next.chunkDurationMs)
        assertEquals(0L, next.speechDurationMs)
        assertEquals(32L, next.consecutiveSilenceMs)
        assertFalse(next.hasSpeech)
        assertEquals(ChunkVadSummary(32L, 0L, false), policy.finalizeChunk())
    }

    @Test
    fun `normalizes NaN and clamps probabilities to the supported range`() {
        val policy = VadSplitPolicy()

        policy.onFrame(Float.NaN, frameDurationMs = 32L)
        policy.onFrame(2f, frameDurationMs = 32L)
        val last = policy.onFrame(-2f, frameDurationMs = 32L)

        assertEquals(32L, last.speechDurationMs)
        assertEquals(32L, last.consecutiveSilenceMs)
        assertFalse(last.hasSpeech)
    }

    @Test
    fun `rejects invalid configuration and nonpositive frame durations`() {
        assertThrows(IllegalArgumentException::class.java) { VadSplitConfig(speechThreshold = 0f) }
        assertThrows(IllegalArgumentException::class.java) { VadSplitConfig(speechThreshold = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { VadSplitConfig(softLimitMs = 0L) }
        assertThrows(IllegalArgumentException::class.java) {
            VadSplitConfig(softLimitMs = 2_000L, hardLimitMs = 1_000L)
        }
        assertThrows(IllegalArgumentException::class.java) { VadSplitConfig(minSilencePauseToSplitMs = 0L) }
        assertThrows(IllegalArgumentException::class.java) { VadSplitConfig(minSpeechMsForHasSpeech = -1L) }
        assertThrows(IllegalArgumentException::class.java) { VadSplitPolicy().onFrame(0f, frameDurationMs = 0L) }
    }

    private fun repeatFrames(
        policy: VadSplitPolicy,
        probability: Float,
        count: Int,
        frameDurationMs: Long,
    ) = (0 until count).map {
        policy.onFrame(probability, frameDurationMs)
    }
}
