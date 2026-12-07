package com.audframe.core.domain.audio

import com.audframe.core.domain.model.ChannelMode
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

data class ChannelEnergySample(val leftRms: Int, val rightRms: Int) {
    init {
        require(leftRms >= 0 && rightRms >= 0) { "channel RMS values must not be negative" }
    }
}

enum class FakeStereoVerdict {
    TRUE_STEREO,
    FAKE_STEREO,
    INCONCLUSIVE,
}

data class FakeStereoDetectionResult(
    val verdict: FakeStereoVerdict,
    val correlation: Double,
    val levelDiffDb: Double,
    val recommendedChannelMode: ChannelMode,
)

enum class SpeakerChannel {
    LEFT,
    RIGHT,
    UNKNOWN_OR_OVERLAP,
}

data class SpeakerAssignment(
    val channel: SpeakerChannel,
    val energyDiffDb: Double,
    val activeFrameCount: Int,
    val label: String?,
)

data class SpeakerLabelConfig(
    val leftLabel: String = "左声道",
    val rightLabel: String = "右声道",
)

object DualChannelSpeakerAssigner {
    private const val DEFAULT_MIN_ACTIVE_RMS = 200.0
    private const val CORRELATION_THRESHOLD = 0.98
    private const val LEVEL_DIFF_THRESHOLD_DB = 1.0
    private const val ENERGY_EPSILON = 1e-6

    fun detectFakeStereo(
        leftPcm: ShortArray,
        rightPcm: ShortArray,
        minActiveRms: Double = DEFAULT_MIN_ACTIVE_RMS,
        correlationThreshold: Double = CORRELATION_THRESHOLD,
        maxLevelDiffDb: Double = LEVEL_DIFF_THRESHOLD_DB,
    ): FakeStereoDetectionResult {
        require(leftPcm.size == rightPcm.size) { "left and right PCM windows must have equal length" }
        require(minActiveRms.isFinite() && minActiveRms > 0.0) { "minActiveRms must be positive" }
        require(correlationThreshold.isFinite() && correlationThreshold in 0.0..1.0) {
            "correlationThreshold must be in [0, 1]"
        }
        require(maxLevelDiffDb.isFinite() && maxLevelDiffDb >= 0.0) {
            "maxLevelDiffDb must not be negative"
        }

        if (leftPcm.isEmpty()) return inconclusive()

        val leftRms = rms(leftPcm)
        val rightRms = rms(rightPcm)
        if (leftRms < minActiveRms && rightRms < minActiveRms) return inconclusive()

        val levelDiffDb = levelDifferenceDb(leftRms, rightRms)
        if (leftRms < minActiveRms || rightRms < minActiveRms) {
            return result(FakeStereoVerdict.TRUE_STEREO, 0.0, levelDiffDb)
        }

        val correlation = pearsonCorrelation(leftPcm, rightPcm) ?: return result(
            FakeStereoVerdict.INCONCLUSIVE,
            correlation = 0.0,
            levelDiffDb = levelDiffDb,
        )
        val verdict = if (
            correlation >= correlationThreshold && levelDiffDb <= maxLevelDiffDb
        ) {
            FakeStereoVerdict.FAKE_STEREO
        } else {
            FakeStereoVerdict.TRUE_STEREO
        }
        return result(verdict, correlation, levelDiffDb)
    }

    fun assignSpeaker(
        energyProfile: List<ChannelEnergySample>,
        localStartMs: Long,
        localEndMs: Long,
        frameStepMs: Long = 100L,
        dominanceThresholdDb: Double = 3.0,
        minActiveRms: Int = 200,
        labels: SpeakerLabelConfig = SpeakerLabelConfig(),
    ): SpeakerAssignment {
        require(frameStepMs > 0L) { "frameStepMs must be positive" }
        require(dominanceThresholdDb.isFinite() && dominanceThresholdDb >= 0.0) {
            "dominanceThresholdDb must not be negative"
        }
        require(minActiveRms >= 0) { "minActiveRms must not be negative" }

        if (energyProfile.isEmpty() || localEndMs <= localStartMs) return unknown()
        val startMs = localStartMs.coerceAtLeast(0L)
        if (localEndMs <= startMs) return unknown()

        val firstFrame = startMs / frameStepMs
        val endFrameExclusive = localEndMs / frameStepMs +
            if (localEndMs % frameStepMs == 0L) 0L else 1L
        if (firstFrame >= energyProfile.size || endFrameExclusive <= firstFrame) return unknown()

        val lastFrameExclusive = minOf(endFrameExclusive, energyProfile.size.toLong()).toInt()
        val activeFrames = (firstFrame.toInt() until lastFrameExclusive)
            .map(energyProfile::get)
            .filter { maxOf(it.leftRms, it.rightRms) >= minActiveRms }
        if (activeFrames.isEmpty()) return unknown()

        val leftMeanSquare = activeFrames.sumOf { it.leftRms.toDouble() * it.leftRms } / activeFrames.size
        val rightMeanSquare = activeFrames.sumOf { it.rightRms.toDouble() * it.rightRms } / activeFrames.size
        val aggregateLeft = sqrt(leftMeanSquare)
        val aggregateRight = sqrt(rightMeanSquare)
        val differenceDb = 20.0 * log10(
            (aggregateLeft + ENERGY_EPSILON) / (aggregateRight + ENERGY_EPSILON),
        )

        val channel = when {
            differenceDb >= dominanceThresholdDb -> SpeakerChannel.LEFT
            differenceDb <= -dominanceThresholdDb -> SpeakerChannel.RIGHT
            else -> SpeakerChannel.UNKNOWN_OR_OVERLAP
        }
        val label = when (channel) {
            SpeakerChannel.LEFT -> labels.leftLabel
            SpeakerChannel.RIGHT -> labels.rightLabel
            SpeakerChannel.UNKNOWN_OR_OVERLAP -> null
        }
        return SpeakerAssignment(channel, differenceDb, activeFrames.size, label)
    }

    private fun rms(samples: ShortArray): Double {
        val meanSquare = samples.sumOf { it.toDouble() * it.toDouble() } / samples.size
        return sqrt(meanSquare)
    }

    private fun pearsonCorrelation(left: ShortArray, right: ShortArray): Double? {
        val leftMean = left.sumOf { it.toDouble() } / left.size
        val rightMean = right.sumOf { it.toDouble() } / right.size
        var covariance = 0.0
        var leftVariance = 0.0
        var rightVariance = 0.0
        for (index in left.indices) {
            val centeredLeft = left[index] - leftMean
            val centeredRight = right[index] - rightMean
            covariance += centeredLeft * centeredRight
            leftVariance += centeredLeft * centeredLeft
            rightVariance += centeredRight * centeredRight
        }
        val denominator = sqrt(leftVariance * rightVariance)
        if (denominator == 0.0) return null
        return (covariance / denominator).coerceIn(-1.0, 1.0)
    }

    private fun levelDifferenceDb(leftRms: Double, rightRms: Double): Double = abs(
        20.0 * log10((leftRms + ENERGY_EPSILON) / (rightRms + ENERGY_EPSILON)),
    )

    private fun inconclusive() = result(FakeStereoVerdict.INCONCLUSIVE, 0.0, 0.0)

    private fun result(
        verdict: FakeStereoVerdict,
        correlation: Double,
        levelDiffDb: Double,
    ) = FakeStereoDetectionResult(
        verdict = verdict,
        correlation = correlation,
        levelDiffDb = levelDiffDb,
        recommendedChannelMode = if (verdict == FakeStereoVerdict.FAKE_STEREO) {
            ChannelMode.MONO
        } else {
            ChannelMode.STEREO_ENERGY_DIARIZATION
        },
    )

    private fun unknown() = SpeakerAssignment(
        channel = SpeakerChannel.UNKNOWN_OR_OVERLAP,
        energyDiffDb = 0.0,
        activeFrameCount = 0,
        label = null,
    )
}

/** Votes over recent PCM windows to avoid changing channel mode on a single noisy frame. */
class FakeStereoSlidingDetector(
    private val windowSize: Int = 5,
    private val requiredStableVotes: Int = 3,
    private val minActiveRms: Double = 200.0,
    private val correlationThreshold: Double = 0.98,
    private val maxLevelDiffDb: Double = 1.0,
) {
    private val recentResults = ArrayDeque<FakeStereoDetectionResult>()

    init {
        require(windowSize > 0) { "windowSize must be positive" }
        require(requiredStableVotes in 1..windowSize) { "requiredStableVotes must fit the window" }
    }

    fun addFrame(leftPcm: ShortArray, rightPcm: ShortArray): FakeStereoDetectionResult {
        recentResults.addLast(
            DualChannelSpeakerAssigner.detectFakeStereo(
                leftPcm = leftPcm,
                rightPcm = rightPcm,
                minActiveRms = minActiveRms,
                correlationThreshold = correlationThreshold,
                maxLevelDiffDb = maxLevelDiffDb,
            ),
        )
        while (recentResults.size > windowSize) recentResults.removeFirst()

        val fakeResults = recentResults.filter { it.verdict == FakeStereoVerdict.FAKE_STEREO }
        val trueResults = recentResults.filter { it.verdict == FakeStereoVerdict.TRUE_STEREO }
        val stableVerdict = when {
            fakeResults.size >= requiredStableVotes && fakeResults.size > trueResults.size ->
                FakeStereoVerdict.FAKE_STEREO
            trueResults.size >= requiredStableVotes && trueResults.size > fakeResults.size ->
                FakeStereoVerdict.TRUE_STEREO
            else -> FakeStereoVerdict.INCONCLUSIVE
        }
        val supportingResults = when (stableVerdict) {
            FakeStereoVerdict.FAKE_STEREO -> fakeResults
            FakeStereoVerdict.TRUE_STEREO -> trueResults
            FakeStereoVerdict.INCONCLUSIVE -> emptyList()
        }
        val latest = recentResults.last()
        return FakeStereoDetectionResult(
            verdict = stableVerdict,
            correlation = if (supportingResults.isEmpty()) latest.correlation else {
                supportingResults.map { it.correlation }.average()
            },
            levelDiffDb = if (supportingResults.isEmpty()) latest.levelDiffDb else {
                supportingResults.map { it.levelDiffDb }.average()
            },
            recommendedChannelMode = if (stableVerdict == FakeStereoVerdict.FAKE_STEREO) {
                ChannelMode.MONO
            } else {
                ChannelMode.STEREO_ENERGY_DIARIZATION
            },
        )
    }

    fun reset() {
        recentResults.clear()
    }
}
