package com.audframe.core.domain.audio

data class VadSplitConfig(
    val speechThreshold: Float = 0.5f,
    val softLimitMs: Long = 240_000L,
    val hardLimitMs: Long = 360_000L,
    val minSilencePauseToSplitMs: Long = 600L,
    val minSpeechMsForHasSpeech: Long = 300L,
) {
    init {
        require(speechThreshold.isFinite() && speechThreshold > 0f && speechThreshold <= 1f) {
            "speechThreshold must be in (0, 1]"
        }
        require(softLimitMs > 0L) { "softLimitMs must be positive" }
        require(hardLimitMs >= softLimitMs) { "hardLimitMs must be at least softLimitMs" }
        require(minSilencePauseToSplitMs > 0L) { "minSilencePauseToSplitMs must be positive" }
        require(minSpeechMsForHasSpeech >= 0L) { "minSpeechMsForHasSpeech must not be negative" }
    }
}

enum class VadSplitDecision {
    CONTINUE,
    SPLIT_ON_SILENCE,
    SPLIT_HARD_LIMIT,
}

data class VadSplitSnapshot(
    val decision: VadSplitDecision,
    val chunkDurationMs: Long,
    val speechDurationMs: Long,
    val consecutiveSilenceMs: Long,
    val hasSpeech: Boolean,
)

data class ChunkVadSummary(
    val chunkDurationMs: Long,
    val speechDurationMs: Long,
    val hasSpeech: Boolean,
)

/** Accumulates frame-level VAD results until the active audio chunk is closed. */
class VadSplitPolicy(private val config: VadSplitConfig = VadSplitConfig()) {

    private var chunkDurationMs = 0L
    private var speechDurationMs = 0L
    private var consecutiveSilenceMs = 0L

    fun onFrame(speechProbability: Float, frameDurationMs: Long = 32L): VadSplitSnapshot {
        require(frameDurationMs > 0L) { "frameDurationMs must be positive" }

        chunkDurationMs = saturatingAdd(chunkDurationMs, frameDurationMs)
        val normalizedProbability = if (speechProbability.isNaN()) {
            0f
        } else {
            speechProbability.coerceIn(0f, 1f)
        }

        if (normalizedProbability >= config.speechThreshold) {
            speechDurationMs = saturatingAdd(speechDurationMs, frameDurationMs)
            consecutiveSilenceMs = 0L
        } else {
            consecutiveSilenceMs = saturatingAdd(consecutiveSilenceMs, frameDurationMs)
        }

        val decision = when {
            chunkDurationMs >= config.hardLimitMs -> VadSplitDecision.SPLIT_HARD_LIMIT
            chunkDurationMs >= config.softLimitMs &&
                consecutiveSilenceMs >= config.minSilencePauseToSplitMs -> VadSplitDecision.SPLIT_ON_SILENCE
            else -> VadSplitDecision.CONTINUE
        }

        return snapshot(decision)
    }

    fun finalizeChunk(): ChunkVadSummary = ChunkVadSummary(
        chunkDurationMs = chunkDurationMs,
        speechDurationMs = speechDurationMs,
        hasSpeech = hasSpeech(),
    )

    fun reset() {
        chunkDurationMs = 0L
        speechDurationMs = 0L
        consecutiveSilenceMs = 0L
    }

    private fun snapshot(decision: VadSplitDecision) = VadSplitSnapshot(
        decision = decision,
        chunkDurationMs = chunkDurationMs,
        speechDurationMs = speechDurationMs,
        consecutiveSilenceMs = consecutiveSilenceMs,
        hasSpeech = hasSpeech(),
    )

    private fun hasSpeech() = speechDurationMs >= config.minSpeechMsForHasSpeech

    private fun saturatingAdd(value: Long, increment: Long): Long =
        if (Long.MAX_VALUE - value < increment) Long.MAX_VALUE else value + increment
}
