package com.audframe.core.domain.audio

/**
 * A single speech utterance interval in milliseconds within an audio file's local timeline.
 */
data class SpeechSpan(
    val startMs: Long,
    val endMs: Long,
) {
    init {
        require(startMs >= 0L) { "startMs must not be negative: $startMs" }
        require(endMs > startMs) { "endMs ($endMs) must be greater than startMs ($startMs)" }
    }

    val durationMs: Long
        get() = endMs - startMs
}

/**
 * Tunable parameters for [VadUtteranceSegmenter].
 *
 * Defaults are tailored for long-form on-device SenseVoice inference:
 * - [speechThreshold] = 0.5f matches Silero VAD's standard speech decision boundary.
 * - [silenceToleranceMs] = 600ms prevents intra-sentence pauses from fracturing utterances.
 * - [paddingMs] = 200ms protects leading/trailing phonemes from clipping.
 * - [minSpeechDurationMs] = 250ms filters transient clicks/coughs before padding.
 * - [softSplitMs] = 20_000ms starts looking for a low-probability valley to split cleanly.
 * - [maxSegmentDurationMs] = 28_000ms enforces a strict upper bound so SenseVoice never OOMs.
 * - [mergeGapMs] = 150ms merges overlapping or near-touching padded spans when still <= 28s.
 */
data class VadUtteranceSegmenterConfig(
    val frameDurationMs: Long = DEFAULT_FRAME_DURATION_MS,
    val speechThreshold: Float = DEFAULT_SPEECH_THRESHOLD,
    val silenceToleranceMs: Long = DEFAULT_SILENCE_TOLERANCE_MS,
    val paddingMs: Long = DEFAULT_PADDING_MS,
    val minSpeechDurationMs: Long = DEFAULT_MIN_SPEECH_DURATION_MS,
    val softSplitMs: Long = DEFAULT_SOFT_SPLIT_MS,
    val maxSegmentDurationMs: Long = DEFAULT_MAX_SEGMENT_DURATION_MS,
    val mergeGapMs: Long = DEFAULT_MERGE_GAP_MS,
) {
    init {
        require(frameDurationMs > 0L) { "frameDurationMs must be positive: $frameDurationMs" }
        require(speechThreshold.isFinite() && speechThreshold > 0f && speechThreshold <= 1f) {
            "speechThreshold must be in (0, 1]: $speechThreshold"
        }
        require(silenceToleranceMs > 0L) { "silenceToleranceMs must be positive: $silenceToleranceMs" }
        require(paddingMs >= 0L) { "paddingMs must not be negative: $paddingMs" }
        require(minSpeechDurationMs >= 0L) { "minSpeechDurationMs must not be negative: $minSpeechDurationMs" }
        require(softSplitMs > 0L) { "softSplitMs must be positive: $softSplitMs" }
        require(maxSegmentDurationMs >= softSplitMs) {
            "maxSegmentDurationMs ($maxSegmentDurationMs) must be >= softSplitMs ($softSplitMs)"
        }
        require(mergeGapMs >= 0L) { "mergeGapMs must not be negative: $mergeGapMs" }
    }

    companion object {
        const val DEFAULT_FRAME_DURATION_MS: Long = 32L
        const val DEFAULT_SPEECH_THRESHOLD: Float = 0.5f
        const val DEFAULT_SILENCE_TOLERANCE_MS: Long = 600L
        const val DEFAULT_PADDING_MS: Long = 200L
        const val DEFAULT_MIN_SPEECH_DURATION_MS: Long = 250L
        const val DEFAULT_SOFT_SPLIT_MS: Long = 20_000L
        const val DEFAULT_MAX_SEGMENT_DURATION_MS: Long = 28_000L
        const val DEFAULT_MERGE_GAP_MS: Long = 150L
    }
}

/**
 * Pure-JVM utterance segmenter turning per-frame (32 ms / 512 samples @ 16 kHz) Silero VAD speech
 * probabilities into bounded [SpeechSpan] intervals suitable for offline ASR decoding.
 */
class VadUtteranceSegmenter(
    private val config: VadUtteranceSegmenterConfig = VadUtteranceSegmenterConfig(),
) {

    fun segment(
        frameProbabilities: List<Float>,
        totalDurationMs: Long = frameProbabilities.size.toLong() * config.frameDurationMs,
    ): List<SpeechSpan> {
        if (frameProbabilities.isEmpty()) return emptyList()
        val array = FloatArray(frameProbabilities.size) { frameProbabilities[it] }
        return segment(array, totalDurationMs)
    }

    fun segment(
        frameProbabilities: FloatArray,
        totalDurationMs: Long = frameProbabilities.size.toLong() * config.frameDurationMs,
    ): List<SpeechSpan> {
        if (frameProbabilities.isEmpty() || totalDurationMs <= 0L) return emptyList()

        val rawSpans = collectRawSpans(frameProbabilities, totalDurationMs)
        if (rawSpans.isEmpty()) return emptyList()

        val filteredAndPadded = ArrayList<SpeechSpan>(rawSpans.size)
        for (raw in rawSpans) {
            if (raw.durationMs < config.minSpeechDurationMs) continue
            val padded = applyPaddingAndClamp(raw, totalDurationMs)
            if (padded != null) {
                filteredAndPadded.add(padded)
            }
        }
        if (filteredAndPadded.isEmpty()) return emptyList()

        return mergeNearbySpans(filteredAndPadded)
    }

    private fun collectRawSpans(
        frameProbabilities: FloatArray,
        totalDurationMs: Long,
    ): List<SpeechSpan> {
        val rawSpans = ArrayList<SpeechSpan>()
        val frameMs = config.frameDurationMs

        var inSpeech = false
        var speechStartMs = 0L
        var lastSpeechEndMs = 0L
        var consecutiveSilenceMs = 0L

        for (index in frameProbabilities.indices) {
            val frameStartMs = index.toLong() * frameMs
            if (frameStartMs >= totalDurationMs) break
            val frameEndMs = minOf(frameStartMs + frameMs, totalDurationMs)

            val rawProb = frameProbabilities[index]
            val prob = if (rawProb.isNaN()) 0f else rawProb.coerceIn(0f, 1f)
            val isSpeechFrame = prob >= config.speechThreshold

            if (!inSpeech) {
                if (isSpeechFrame) {
                    inSpeech = true
                    speechStartMs = frameStartMs
                    lastSpeechEndMs = frameEndMs
                    consecutiveSilenceMs = 0L
                }
                continue
            }

            if (isSpeechFrame) {
                lastSpeechEndMs = frameEndMs
                consecutiveSilenceMs = 0L

                if (lastSpeechEndMs - speechStartMs >= config.maxSegmentDurationMs) {
                    val splitMs = minOf(lastSpeechEndMs, speechStartMs + config.maxSegmentDurationMs)
                    if (splitMs > speechStartMs) {
                        rawSpans.add(SpeechSpan(speechStartMs, splitMs))
                    }
                    if (splitMs < frameEndMs) {
                        speechStartMs = splitMs
                        lastSpeechEndMs = frameEndMs
                    } else {
                        inSpeech = false
                        consecutiveSilenceMs = 0L
                    }
                }
            } else {
                consecutiveSilenceMs += (frameEndMs - frameStartMs)
                val activeSpanDurationMs = frameEndMs - speechStartMs
                val reachedSoftValley = activeSpanDurationMs >= config.softSplitMs
                val reachedSilenceEnd = consecutiveSilenceMs >= config.silenceToleranceMs
                val reachedHardCap = activeSpanDurationMs >= config.maxSegmentDurationMs

                if (reachedSoftValley || reachedSilenceEnd || reachedHardCap) {
                    val endMs = minOf(lastSpeechEndMs, speechStartMs + config.maxSegmentDurationMs)
                    if (endMs > speechStartMs) {
                        rawSpans.add(SpeechSpan(speechStartMs, endMs))
                    }
                    inSpeech = false
                    consecutiveSilenceMs = 0L
                }
            }
        }

        if (inSpeech) {
            val endMs = minOf(lastSpeechEndMs, totalDurationMs, speechStartMs + config.maxSegmentDurationMs)
            if (endMs > speechStartMs) {
                rawSpans.add(SpeechSpan(speechStartMs, endMs))
            }
        }

        return rawSpans
    }

    private fun applyPaddingAndClamp(raw: SpeechSpan, totalDurationMs: Long): SpeechSpan? {
        val desiredStart = (raw.startMs - config.paddingMs).coerceAtLeast(0L)
        val desiredEnd = (raw.endMs + config.paddingMs).coerceAtMost(totalDurationMs)
        if (desiredEnd <= desiredStart) return null

        if (desiredEnd - desiredStart <= config.maxSegmentDurationMs) {
            return SpeechSpan(desiredStart, desiredEnd)
        }

        // Preserve the raw speech body first, then distribute remaining budget to leading/trailing padding.
        val clampedRawEnd = minOf(raw.endMs, totalDurationMs, raw.startMs + config.maxSegmentDurationMs)
        val spare = (config.maxSegmentDurationMs - (clampedRawEnd - raw.startMs)).coerceAtLeast(0L)
        val maxLeftPad = (raw.startMs - desiredStart).coerceAtLeast(0L)
        val maxRightPad = (desiredEnd - clampedRawEnd).coerceAtLeast(0L)

        var leftPad = minOf(maxLeftPad, spare / 2L)
        var rightPad = minOf(maxRightPad, spare - leftPad)
        val remaining = spare - leftPad - rightPad
        if (remaining > 0L) {
            val extraLeft = minOf(maxLeftPad - leftPad, remaining)
            leftPad += extraLeft
            val extraRight = minOf(maxRightPad - rightPad, remaining - extraLeft)
            rightPad += extraRight
        }

        val finalStart = (raw.startMs - leftPad).coerceAtLeast(0L)
        val finalEnd = (clampedRawEnd + rightPad).coerceAtMost(totalDurationMs)
        return if (finalEnd > finalStart) SpeechSpan(finalStart, finalEnd) else null
    }

    private fun mergeNearbySpans(spans: List<SpeechSpan>): List<SpeechSpan> {
        val merged = ArrayList<SpeechSpan>(spans.size)
        var current = spans[0]

        for (i in 1 until spans.size) {
            val next = spans[i]
            val gapMs = next.startMs - current.endMs
            val candidateEnd = maxOf(current.endMs, next.endMs)
            val canMerge = gapMs < config.mergeGapMs &&
                (candidateEnd - current.startMs) <= config.maxSegmentDurationMs
            if (canMerge) {
                current = SpeechSpan(current.startMs, candidateEnd)
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        return merged
    }
}
