package com.audframe.core.domain.audio

import com.audframe.core.domain.model.ChannelMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sin

class DualChannelSpeakerAssignerTest {

    @Test
    fun `classifies silence as inconclusive and single channel speech as true stereo`() {
        val silence = ShortArray(1_600)
        val quiet = DualChannelSpeakerAssigner.detectFakeStereo(silence, silence)
        val singleSided = DualChannelSpeakerAssigner.detectFakeStereo(sine(1_600, 440.0), silence)

        assertEquals(FakeStereoVerdict.INCONCLUSIVE, quiet.verdict)
        assertEquals(ChannelMode.STEREO_ENERGY_DIARIZATION, quiet.recommendedChannelMode)
        assertEquals(FakeStereoVerdict.TRUE_STEREO, singleSided.verdict)
        assertEquals(ChannelMode.STEREO_ENERGY_DIARIZATION, singleSided.recommendedChannelMode)
    }

    @Test
    fun `detects copied and slightly noisy same source stereo as fake stereo`() {
        val left = sine(1_600, 440.0)
        val copy = DualChannelSpeakerAssigner.detectFakeStereo(left, left.copyOf())
        val random = java.util.Random(17L)
        val noisyRight = ShortArray(left.size) { index ->
            (left[index].toInt() + random.nextInt(41) - 20).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        val slightlyNoisy = DualChannelSpeakerAssigner.detectFakeStereo(left, noisyRight)

        assertEquals(FakeStereoVerdict.FAKE_STEREO, copy.verdict)
        assertEquals(ChannelMode.MONO, copy.recommendedChannelMode)
        assertEquals(1.0, copy.correlation, 1e-9)
        assertEquals(FakeStereoVerdict.FAKE_STEREO, slightlyNoisy.verdict)
        assertEquals(ChannelMode.MONO, slightlyNoisy.recommendedChannelMode)
    }

    @Test
    fun `keeps independent channel signals in true stereo mode`() {
        val left = sine(1_600, 440.0)
        val right = sine(1_600, 880.0, phase = PI / 3)

        val result = DualChannelSpeakerAssigner.detectFakeStereo(left, right)

        assertEquals(FakeStereoVerdict.TRUE_STEREO, result.verdict)
        assertEquals(ChannelMode.STEREO_ENERGY_DIARIZATION, result.recommendedChannelMode)
    }

    @Test
    fun `sliding detector returns a verdict after enough consistent windows`() {
        val detector = FakeStereoSlidingDetector(windowSize = 3, requiredStableVotes = 2)
        val left = sine(1_600, 330.0)
        val right = left.copyOf()

        assertEquals(FakeStereoVerdict.INCONCLUSIVE, detector.addFrame(left, right).verdict)
        val stableFake = detector.addFrame(left, right)
        assertEquals(FakeStereoVerdict.FAKE_STEREO, stableFake.verdict)
        assertEquals(ChannelMode.MONO, stableFake.recommendedChannelMode)

        detector.addFrame(left, sine(1_600, 660.0))
        val stableTrue = detector.addFrame(left, sine(1_600, 660.0))
        assertEquals(FakeStereoVerdict.TRUE_STEREO, stableTrue.verdict)
        detector.reset()
        assertEquals(FakeStereoVerdict.INCONCLUSIVE, detector.addFrame(left, right).verdict)
    }

    @Test
    fun `rejects mismatched stereo window lengths`() {
        assertThrows(IllegalArgumentException::class.java) {
            DualChannelSpeakerAssigner.detectFakeStereo(shortArrayOf(1, 2), shortArrayOf(1))
        }
    }

    @Test
    fun `assigns a single dominant left or right speaker`() {
        val profile = listOf(
            ChannelEnergySample(5_000, 100),
            ChannelEnergySample(6_000, 200),
            ChannelEnergySample(4_500, 150),
        )

        val left = DualChannelSpeakerAssigner.assignSpeaker(profile, 0L, 300L)
        val right = DualChannelSpeakerAssigner.assignSpeaker(profile.map { ChannelEnergySample(it.rightRms, it.leftRms) }, 0L, 300L)

        assertEquals(SpeakerChannel.LEFT, left.channel)
        assertEquals("左声道", left.label)
        assertEquals(3, left.activeFrameCount)
        assertEquals(SpeakerChannel.RIGHT, right.channel)
        assertEquals("右声道", right.label)
    }

    @Test
    fun `resists near field crosstalk while assigning the main speaker`() {
        val profile = List(6) { ChannelEnergySample(8_000, 2_800) }

        val assignment = DualChannelSpeakerAssigner.assignSpeaker(profile, 0L, 600L)

        assertEquals(SpeakerChannel.LEFT, assignment.channel)
        assertEquals(9.1, assignment.energyDiffDb, 0.2)
    }

    @Test
    fun `returns unknown for similarly loud overlapping speakers`() {
        val profile = List(4) { ChannelEnergySample(8_000, 7_000) }

        val assignment = DualChannelSpeakerAssigner.assignSpeaker(profile, 0L, 400L)

        assertEquals(SpeakerChannel.UNKNOWN_OR_OVERLAP, assignment.channel)
        assertNull(assignment.label)
        assertEquals(4, assignment.activeFrameCount)
    }

    @Test
    fun `ignores silent frames when aggregating speaker energy`() {
        val profile = List(20) { ChannelEnergySample(0, 0) } + listOf(ChannelEnergySample(8_000, 0))

        val assignment = DualChannelSpeakerAssigner.assignSpeaker(profile, 0L, 2_100L)

        assertEquals(SpeakerChannel.LEFT, assignment.channel)
        assertEquals(1, assignment.activeFrameCount)
    }

    @Test
    fun `returns unknown for empty invalid or uncovered speaker intervals`() {
        val profile = listOf(ChannelEnergySample(8_000, 0), ChannelEnergySample(8_000, 0))

        val empty = DualChannelSpeakerAssigner.assignSpeaker(emptyList(), 0L, 100L)
        val invalid = DualChannelSpeakerAssigner.assignSpeaker(profile, 100L, 100L)
        val uncovered = DualChannelSpeakerAssigner.assignSpeaker(profile, 500L, 700L)

        assertEquals(SpeakerChannel.UNKNOWN_OR_OVERLAP, empty.channel)
        assertEquals(SpeakerChannel.UNKNOWN_OR_OVERLAP, invalid.channel)
        assertEquals(SpeakerChannel.UNKNOWN_OR_OVERLAP, uncovered.channel)
        assertNull(uncovered.label)
    }

    @Test
    fun `uses custom speaker labels`() {
        val assignment = DualChannelSpeakerAssigner.assignSpeaker(
            energyProfile = listOf(ChannelEnergySample(7_000, 100)),
            localStartMs = 0L,
            localEndMs = 100L,
            labels = SpeakerLabelConfig(leftLabel = "老师", rightLabel = "学生"),
        )

        assertEquals(SpeakerChannel.LEFT, assignment.channel)
        assertEquals("老师", assignment.label)
    }

    @Test
    fun `rejects negative channel energy samples`() {
        assertThrows(IllegalArgumentException::class.java) { ChannelEnergySample(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) { ChannelEnergySample(0, -1) }
    }

    private fun sine(size: Int, frequencyHz: Double, phase: Double = 0.0): ShortArray =
        ShortArray(size) { index ->
            (8_000.0 * sin(2.0 * PI * frequencyHz * index / 16_000.0 + phase)).toInt().toShort()
        }
}
