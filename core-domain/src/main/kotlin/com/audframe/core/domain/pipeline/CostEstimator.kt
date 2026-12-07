package com.audframe.core.domain.pipeline

import kotlin.math.max

/**
 * Stage 0 pre-flight cost estimate (SPEC 4.2 "事前估价确认").
 *
 * Pure and total: every input (counts, seconds, prices, FX rate) is sanitized to a finite
 * non-negative value, so the estimate can never produce NaN, Infinity or a negative dollar figure.
 * All bands are conservative: [minUsd] assumes the lower token/price bound, [maxUsd] the upper.
 */
data class PreFlightPricing(
    val visionInputUsdPerMillion: Double = 0.40,
    val visionOutputUsdPerMillion: Double = 1.60,
    val asrUsdPerMinute: Double = 0.006,
    val llmInputUsdPerMillion: Double = 0.40,
    val llmOutputUsdPerMillion: Double = 1.60,
    val usdToCnyRate: Double = DEFAULT_USD_TO_CNY_RATE,
) {
    companion object {
        const val DEFAULT_USD_TO_CNY_RATE: Double = 7.25
    }
}

data class PreFlightEstimateRequest(
    /** Photo anchors whose visionStatus != COMPLETED; each one needs a fresh vision call. */
    val pendingPhotos: Int = 0,
    /** Already COMPLETED photos; they are reused and shown as "cached · $0.00". */
    val cachedPhotos: Int = 0,
    /** Seconds of speech in chunks with hasSpeech == true && asrStatus != COMPLETED. */
    val pendingSpeechSeconds: Double = 0.0,
    /** Chunks already COMPLETED or SKIPPED_SILENCE. */
    val cachedChunks: Int = 0,
    /** Existing transcript characters (summary regeneration / resume reuses them). */
    val existingTranscriptChars: Int = 0,
    /** Only Stage 3 re-runs: Vision & ASR estimates are forced to zero. */
    val summaryOnly: Boolean = false,
    val llmMaxContextTokens: Int = 128_000,
    val pricing: PreFlightPricing = PreFlightPricing(),
    /** Offline Fixture mode: the whole estimate collapses to zero cost. */
    val isOfflineFixture: Boolean = false,
)

/** A conservative [minUsd, maxUsd] band for one pipeline stage. */
data class UsdRange(val minUsd: Double, val maxUsd: Double) {
    companion object {
        val ZERO = UsdRange(0.0, 0.0)
    }
}

data class PreFlightCostEstimate(
    val visionRange: UsdRange,
    val asrRange: UsdRange,
    val summaryRange: UsdRange,
    val totalMinUsd: Double,
    val totalMaxUsd: Double,
    val totalMinCny: Double,
    val totalMaxCny: Double,
    val pendingPhotos: Int,
    val cachedPhotos: Int,
    val pendingSpeechSeconds: Double,
    val cachedChunks: Int,
    val usesMapReduce: Boolean,
    val isOfflineFixture: Boolean,
) {
    val hasPendingWork: Boolean
        get() = pendingPhotos > 0 || pendingSpeechSeconds > 0.0 || summaryRange.maxUsd > 0.0

    val allWorkCached: Boolean
        get() = pendingPhotos == 0 && pendingSpeechSeconds <= 0.0 && !isOfflineFixture && (cachedPhotos > 0 || cachedChunks > 0)
}

object CostEstimator {

    /** Per-photo vision token band: prompt (system + context + image) and structured JSON output. */
    const val VISION_PROMPT_TOKENS_MIN: Int = 1_200
    const val VISION_PROMPT_TOKENS_MAX: Int = 1_800
    const val VISION_COMPLETION_TOKENS_MIN: Int = 250
    const val VISION_COMPLETION_TOKENS_MAX: Int = 450

    /** Spoken Chinese/English produces roughly 3.5–5 text tokens per second of audio. */
    const val SPEECH_TOKENS_PER_SECOND_MIN: Double = 3.5
    const val SPEECH_TOKENS_PER_SECOND_MAX: Double = 5.0

    /** Each cached or fresh photo summary contributes its own line to the Stage 3 document. */
    const val PHOTO_SUMMARY_TOKENS_MIN: Int = 120
    const val PHOTO_SUMMARY_TOKENS_MAX: Int = 260

    /** Rolling Map-Reduce re-reads the 90s overlap; input is multiplied by this factor. */
    const val MAP_REDUCE_INPUT_FACTOR_MIN: Double = 1.15
    const val MAP_REDUCE_INPUT_FACTOR_MAX: Double = 1.35
    /** Map JSON output + Reduce synthesis output overhead relative to a single pass. */
    const val MAP_REDUCE_OUTPUT_FACTOR_MIN: Double = 1.20
    const val MAP_REDUCE_OUTPUT_FACTOR_MAX: Double = 1.60

    /** Single-pass summary output band as a share of the input document. */
    const val SUMMARY_OUTPUT_SHARE_MIN: Double = 0.12
    const val SUMMARY_OUTPUT_SHARE_MAX: Double = 0.25

    /**
     * Thresholds mirrored from [AdaptiveSummaryPlanner]: single pass while the document is below
     * both 32,000 tokens and 65% of the model context, otherwise Rolling Map-Reduce.
     */
    fun usesMapReduce(estimatedDocumentTokens: Int, llmMaxContextTokens: Int): Boolean {
        val tokens = sanitizeCount(estimatedDocumentTokens)
        if (tokens == 0) return false
        val safeLimit = (sanitizeCount(llmMaxContextTokens).toDouble() * AdaptiveSummaryPlanner.SINGLE_PASS_CONTEXT_SHARE).toInt()
        return !(tokens < AdaptiveSummaryPlanner.SINGLE_PASS_TOKEN_LIMIT && tokens < safeLimit)
    }

    fun estimate(request: PreFlightEstimateRequest): PreFlightCostEstimate {
        val pendingPhotos = sanitizeCount(request.pendingPhotos)
        val cachedPhotos = sanitizeCount(request.cachedPhotos)
        val pendingSeconds = sanitize(request.pendingSpeechSeconds)
        val cachedChunks = sanitizeCount(request.cachedChunks)
        val transcriptChars = sanitizeCount(request.existingTranscriptChars)
        val maxContext = sanitizeCount(request.llmMaxContextTokens)
        val pricing = request.pricing
        val rate = sanitize(pricing.usdToCnyRate).takeIf { it > 0.0 } ?: PreFlightPricing.DEFAULT_USD_TO_CNY_RATE

        // Summary-only regeneration (or offline fixture) never bills Vision / ASR again.
        val visionPhotos = if (request.summaryOnly) 0 else pendingPhotos
        val speechSeconds = if (request.summaryOnly) 0.0 else pendingSeconds

        val visionRange = visionCost(visionPhotos, pricing)
        val asrRange = asrCost(speechSeconds, pricing)
        val summaryRange = summaryCost(
            transcriptChars = transcriptChars,
            pendingSpeechSeconds = if (request.summaryOnly) 0.0 else pendingSeconds,
            photoCount = pendingPhotos + cachedPhotos,
            maxContextTokens = maxContext,
            pricing = pricing,
        )
        val usesMapReduce = usesMapReduce(
            estimatedDocumentTokens(
                transcriptChars = transcriptChars,
                pendingSpeechSeconds = if (request.summaryOnly) 0.0 else pendingSeconds,
                photoCount = pendingPhotos + cachedPhotos,
            ),
            maxContext,
        )

        val offline = request.isOfflineFixture
        val totalMin = if (offline) 0.0 else sanitize(visionRange.minUsd + asrRange.minUsd + summaryRange.minUsd)
        val totalMax = if (offline) 0.0 else sanitize(visionRange.maxUsd + asrRange.maxUsd + summaryRange.maxUsd)
        return PreFlightCostEstimate(
            visionRange = if (offline) UsdRange.ZERO else visionRange,
            asrRange = if (offline) UsdRange.ZERO else asrRange,
            summaryRange = if (offline) UsdRange.ZERO else summaryRange,
            totalMinUsd = totalMin,
            totalMaxUsd = totalMax,
            totalMinCny = sanitize(totalMin * rate),
            totalMaxCny = sanitize(totalMax * rate),
            pendingPhotos = if (request.summaryOnly) 0 else pendingPhotos,
            cachedPhotos = cachedPhotos,
            pendingSpeechSeconds = if (request.summaryOnly) 0.0 else pendingSeconds,
            cachedChunks = cachedChunks,
            usesMapReduce = usesMapReduce && !offline,
            isOfflineFixture = offline,
        )
    }

    // ------------------------------------------------------------------ stages

    private fun visionCost(pendingPhotos: Int, pricing: PreFlightPricing): UsdRange {
        if (pendingPhotos == 0) return UsdRange.ZERO
        val min = CostCalculator.estimateUsd(
            promptTokens = VISION_PROMPT_TOKENS_MIN.toLong() * pendingPhotos,
            completionTokens = VISION_COMPLETION_TOKENS_MIN.toLong() * pendingPhotos,
            inputUsdPerMillionTokens = pricing.visionInputUsdPerMillion,
            outputUsdPerMillionTokens = pricing.visionOutputUsdPerMillion,
        )
        val max = CostCalculator.estimateUsd(
            promptTokens = VISION_PROMPT_TOKENS_MAX.toLong() * pendingPhotos,
            completionTokens = VISION_COMPLETION_TOKENS_MAX.toLong() * pendingPhotos,
            inputUsdPerMillionTokens = pricing.visionInputUsdPerMillion,
            outputUsdPerMillionTokens = pricing.visionOutputUsdPerMillion,
        )
        return UsdRange(min, max)
    }

    private fun asrCost(speechSeconds: Double, pricing: PreFlightPricing): UsdRange {
        if (speechSeconds <= 0.0) return UsdRange.ZERO
        val usd = CostCalculator.estimateUsd(audioSeconds = speechSeconds, audioUsdPerMinute = pricing.asrUsdPerMinute)
        return UsdRange(usd, usd)
    }

    private fun summaryCost(
        transcriptChars: Int,
        pendingSpeechSeconds: Double,
        photoCount: Int,
        maxContextTokens: Int,
        pricing: PreFlightPricing,
    ): UsdRange {
        val minTokens = estimatedDocumentTokens(transcriptChars, pendingSpeechSeconds, photoCount, useUpperBound = false)
        val maxTokens = estimatedDocumentTokens(transcriptChars, pendingSpeechSeconds, photoCount, useUpperBound = true)
        if (maxTokens <= 0) return UsdRange.ZERO

        val mapReduce = usesMapReduce(minTokens, maxContextTokens)
        val minInput = if (mapReduce) minTokens * MAP_REDUCE_INPUT_FACTOR_MIN else minTokens.toDouble()
        val maxInput = if (mapReduce) maxTokens * MAP_REDUCE_INPUT_FACTOR_MAX else maxTokens.toDouble()
        val minOutput = if (mapReduce) minTokens * SUMMARY_OUTPUT_SHARE_MIN * MAP_REDUCE_OUTPUT_FACTOR_MIN else minTokens * SUMMARY_OUTPUT_SHARE_MIN
        val maxOutput = if (mapReduce) maxTokens * SUMMARY_OUTPUT_SHARE_MAX * MAP_REDUCE_OUTPUT_FACTOR_MAX else maxTokens * SUMMARY_OUTPUT_SHARE_MAX

        val min = CostCalculator.estimateUsd(
            promptTokens = minInput.toLong(),
            completionTokens = minOutput.toLong(),
            inputUsdPerMillionTokens = pricing.llmInputUsdPerMillion,
            outputUsdPerMillionTokens = pricing.llmOutputUsdPerMillion,
        )
        val max = CostCalculator.estimateUsd(
            promptTokens = maxInput.toLong(),
            completionTokens = maxOutput.toLong(),
            inputUsdPerMillionTokens = pricing.llmInputUsdPerMillion,
            outputUsdPerMillionTokens = pricing.llmOutputUsdPerMillion,
        )
        return UsdRange(min, max)
    }

    /** Lower or upper text-token bound for the Stage 3 multimodal document. */
    private fun estimatedDocumentTokens(
        transcriptChars: Int,
        pendingSpeechSeconds: Double,
        photoCount: Int,
        useUpperBound: Boolean = false,
    ): Int {
        val speechTokensPerSecond = if (useUpperBound) SPEECH_TOKENS_PER_SECOND_MAX else SPEECH_TOKENS_PER_SECOND_MIN
        val perPhoto = if (useUpperBound) PHOTO_SUMMARY_TOKENS_MAX else PHOTO_SUMMARY_TOKENS_MIN
        // Transcript text dominates the document; timestamps/speaker labels add ~20% overhead.
        val transcriptTokens = transcriptChars * 1.2
        val pendingTokens = sanitize(pendingSpeechSeconds) * speechTokensPerSecond
        val photoTokens = sanitizeCount(photoCount) * perPhoto
        return (transcriptTokens + pendingTokens + photoTokens).toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    // ------------------------------------------------------------------ sanitize

    private fun sanitize(value: Double): Double = if (value.isFinite()) max(0.0, value) else 0.0

    private fun sanitizeCount(value: Int): Int = if (value > 0) value else 0
}
