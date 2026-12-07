package com.audframe.core.domain.pipeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CostEstimatorTest {

    private val openAiPricing = PreFlightPricing(
        visionInputUsdPerMillion = 0.40,
        visionOutputUsdPerMillion = 1.60,
        asrUsdPerMinute = 0.006,
        llmInputUsdPerMillion = 0.40,
        llmOutputUsdPerMillion = 1.60,
        usdToCnyRate = 7.25,
    )

    @Test
    fun `custom unit prices override defaults for every stage`() {
        val cheap = PreFlightPricing(
            visionInputUsdPerMillion = 0.10,
            visionOutputUsdPerMillion = 0.40,
            asrUsdPerMinute = 0.001,
            llmInputUsdPerMillion = 0.10,
            llmOutputUsdPerMillion = 0.40,
            usdToCnyRate = 7.0,
        )
        val request = PreFlightEstimateRequest(
            pendingPhotos = 3,
            pendingSpeechSeconds = 600.0,
            existingTranscriptChars = 2_000,
            llmMaxContextTokens = 128_000,
            pricing = openAiPricing,
        )
        val expensive = CostEstimator.estimate(request)
        val cheapEstimate = CostEstimator.estimate(request.copy(pricing = cheap))

        assertTrue(expensive.totalMinUsd > 0.0)
        assertTrue(cheapEstimate.totalMaxUsd < expensive.totalMaxUsd)
        // ASR is exactly minutes x per-minute price: 10 min x $0.006 = $0.06
        assertEquals(0.06, expensive.asrRange.minUsd, 1e-9)
        assertEquals(0.06, expensive.asrRange.maxUsd, 1e-9)
        assertEquals(0.01, cheapEstimate.asrRange.minUsd, 1e-9)
        // CNY conversion applies the request rate.
        assertEquals(expensive.totalMinUsd * 7.25, expensive.totalMinCny, 1e-9)
        assertEquals(cheapEstimate.totalMaxUsd * 7.0, cheapEstimate.totalMaxCny, 1e-9)
    }

    @Test
    fun `all stages cached means vision and asr are free and summaryOnly never re-bills`() {
        val request = PreFlightEstimateRequest(
            pendingPhotos = 0,
            cachedPhotos = 5,
            pendingSpeechSeconds = 0.0,
            cachedChunks = 4,
            existingTranscriptChars = 4_000,
            llmMaxContextTokens = 128_000,
            pricing = openAiPricing,
        )
        val estimate = CostEstimator.estimate(request)
        assertEquals(0.0, estimate.visionRange.minUsd, 0.0)
        assertEquals(0.0, estimate.visionRange.maxUsd, 0.0)
        assertEquals(0.0, estimate.asrRange.minUsd, 0.0)
        assertEquals(0.0, estimate.asrRange.maxUsd, 0.0)
        assertEquals(5, estimate.cachedPhotos)
        assertEquals(4, estimate.cachedChunks)
        assertTrue(estimate.summaryRange.maxUsd > 0.0, "summary still costs money")

        val summaryOnly = CostEstimator.estimate(
            request.copy(pendingPhotos = 9, pendingSpeechSeconds = 3_600.0, summaryOnly = true),
        )
        assertEquals(0.0, summaryOnly.visionRange.maxUsd, 0.0)
        assertEquals(0.0, summaryOnly.asrRange.maxUsd, 0.0)
        assertEquals(0, summaryOnly.pendingPhotos)
        assertEquals(0.0, summaryOnly.pendingSpeechSeconds, 0.0)
        assertTrue(summaryOnly.summaryRange.maxUsd > 0.0)
    }

    @Test
    fun `long recording triggers map-reduce multiplier and a wider cost band`() {
        val short = CostEstimator.estimate(
            PreFlightEstimateRequest(
                pendingSpeechSeconds = 600.0, existingTranscriptChars = 2_000,
                llmMaxContextTokens = 128_000, pricing = openAiPricing,
            ),
        )
        val long = CostEstimator.estimate(
            PreFlightEstimateRequest(
                pendingSpeechSeconds = 5_400.0, existingTranscriptChars = 40_000,
                llmMaxContextTokens = 128_000, pricing = openAiPricing,
            ),
        )
        assertFalse(short.usesMapReduce)
        assertTrue(long.usesMapReduce)
        assertTrue(long.summaryRange.maxUsd > short.summaryRange.maxUsd)
        // Rolling Map-Reduce re-reads the 90s overlap and adds JSON Map + Reduce overhead, so the
        // per-token band must be strictly wider than the single-pass band.
        val shortRatio = short.summaryRange.maxUsd / short.summaryRange.minUsd
        val longRatio = long.summaryRange.maxUsd / long.summaryRange.minUsd
        assertTrue(longRatio > shortRatio, "map-reduce band ratio $longRatio should exceed single-pass $shortRatio")
    }

    @Test
    fun `small context model triggers map-reduce even for a medium transcript`() {
        val estimate = CostEstimator.estimate(
            PreFlightEstimateRequest(
                existingTranscriptChars = 20_000,
                llmMaxContextTokens = 8_000,
                pricing = openAiPricing,
            ),
        )
        assertTrue(estimate.usesMapReduce)
    }

    @Test
    fun `offline fixture reports zero everywhere`() {
        val estimate = CostEstimator.estimate(
            PreFlightEstimateRequest(
                pendingPhotos = 12, pendingSpeechSeconds = 7_200.0, existingTranscriptChars = 90_000,
                llmMaxContextTokens = 128_000, pricing = openAiPricing, isOfflineFixture = true,
            ),
        )
        assertTrue(estimate.isOfflineFixture)
        assertEquals(0.0, estimate.totalMinUsd, 0.0)
        assertEquals(0.0, estimate.totalMaxUsd, 0.0)
        assertEquals(0.0, estimate.totalMinCny, 0.0)
        assertEquals(0.0, estimate.totalMaxCny, 0.0)
        assertEquals(0.0, estimate.visionRange.maxUsd, 0.0)
        assertEquals(0.0, estimate.asrRange.maxUsd, 0.0)
        assertEquals(0.0, estimate.summaryRange.maxUsd, 0.0)
        assertEquals(12, estimate.pendingPhotos)
        assertEquals(7_200.0, estimate.pendingSpeechSeconds, 0.0)
    }

    @Test
    fun `negative NaN and infinite inputs never crash and are sanitized to zero`() {
        val estimate = CostEstimator.estimate(
            PreFlightEstimateRequest(
                pendingPhotos = -4,
                pendingSpeechSeconds = Double.NaN,
                existingTranscriptChars = -100,
                llmMaxContextTokens = 0,
                pricing = PreFlightPricing(
                    visionInputUsdPerMillion = Double.NEGATIVE_INFINITY,
                    visionOutputUsdPerMillion = -1.0,
                    asrUsdPerMinute = Double.NaN,
                    llmInputUsdPerMillion = Double.POSITIVE_INFINITY,
                    llmOutputUsdPerMillion = 1.60,
                    usdToCnyRate = -7.25,
                ),
            ),
        )
        assertTrue(estimate.totalMinUsd.isFinite() && estimate.totalMinUsd >= 0.0)
        assertTrue(estimate.totalMaxUsd.isFinite() && estimate.totalMaxUsd >= 0.0)
        assertTrue(estimate.totalMaxUsd >= estimate.totalMinUsd)
        assertEquals(0.0, estimate.visionRange.maxUsd, 0.0)
        assertEquals(0.0, estimate.asrRange.maxUsd, 0.0)
        assertEquals(0, estimate.pendingPhotos)
        assertEquals(0.0, estimate.pendingSpeechSeconds, 0.0)
    }

    @Test
    fun `vision cost scales with pending photo count only`() {
        val one = CostEstimator.estimate(
            PreFlightEstimateRequest(pendingPhotos = 1, llmMaxContextTokens = 128_000, pricing = openAiPricing),
        )
        val five = CostEstimator.estimate(
            PreFlightEstimateRequest(pendingPhotos = 5, llmMaxContextTokens = 128_000, pricing = openAiPricing),
        )
        assertEquals(one.visionRange.minUsd * 5, five.visionRange.minUsd, 1e-9)
        assertEquals(one.visionRange.maxUsd * 5, five.visionRange.maxUsd, 1e-9)
        // Min uses prompt 1200 + completion 250 tokens; max uses 1800 + 450 tokens.
        assertEquals(1_200 / 1_000_000.0 * 0.40 + 250 / 1_000_000.0 * 1.60, one.visionRange.minUsd, 1e-9)
        assertEquals(1_800 / 1_000_000.0 * 0.40 + 450 / 1_000_000.0 * 1.60, one.visionRange.maxUsd, 1e-9)
    }

    @Test
    fun `summary token band uses speech seconds plus transcript chars and photo summaries`() {
        val noText = CostEstimator.estimate(
            PreFlightEstimateRequest(llmMaxContextTokens = 128_000, pricing = openAiPricing, pendingPhotos = 0),
        )
        assertEquals(0.0, noText.summaryRange.minUsd, 1e-12)
        assertEquals(0.0, noText.summaryRange.maxUsd, 1e-12)
        assertFalse(noText.usesMapReduce)

        val withText = CostEstimator.estimate(
            PreFlightEstimateRequest(
                pendingPhotos = 2, cachedPhotos = 3, existingTranscriptChars = 1_000,
                llmMaxContextTokens = 128_000, pricing = openAiPricing,
            ),
        )
        // Every resolved photo contributes its cached summary tokens to the summary input.
        assertTrue(withText.summaryRange.minUsd > 0.0)
        assertEquals(2, withText.pendingPhotos)
        assertEquals(3, withText.cachedPhotos)
    }

    @Test
    fun `totals are the sum of stage ranges and stay ordered`() {
        val estimate = CostEstimator.estimate(
            PreFlightEstimateRequest(
                pendingPhotos = 4, cachedPhotos = 1, pendingSpeechSeconds = 1_800.0, cachedChunks = 2,
                existingTranscriptChars = 12_000, llmMaxContextTokens = 128_000, pricing = openAiPricing,
            ),
        )
        val expectedMin = estimate.visionRange.minUsd + estimate.asrRange.minUsd + estimate.summaryRange.minUsd
        val expectedMax = estimate.visionRange.maxUsd + estimate.asrRange.maxUsd + estimate.summaryRange.maxUsd
        assertEquals(expectedMin, estimate.totalMinUsd, 1e-9)
        assertEquals(expectedMax, estimate.totalMaxUsd, 1e-9)
        assertTrue(estimate.totalMinUsd <= estimate.totalMaxUsd)
        assertEquals(1_800.0, estimate.pendingSpeechSeconds, 0.0)
        assertEquals(4, estimate.pendingPhotos)
        assertEquals(1, estimate.cachedPhotos)
        assertEquals(2, estimate.cachedChunks)
    }
}
