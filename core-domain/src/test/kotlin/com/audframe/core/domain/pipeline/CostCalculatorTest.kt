package com.audframe.core.domain.pipeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CostCalculatorTest {

    @Test
    fun `audio only pricing uses minutes`() {
        val usd = CostCalculator.estimateUsd(audioSeconds = 600.0, audioUsdPerMinute = 0.006)
        assertEquals(0.06, usd, 1e-9)
    }

    @Test
    fun `token pricing uses per-million rates`() {
        val usd = CostCalculator.estimateUsd(promptTokens = 1_000_000L, completionTokens = 500_000L, inputUsdPerMillionTokens = 0.40, outputUsdPerMillionTokens = 1.60)
        assertEquals(0.40 + 0.80, usd, 1e-9)
    }

    @Test
    fun `combined audio and token pricing sums`() {
        val usd = CostCalculator.estimateUsd(audioSeconds = 60.0, promptTokens = 1_000L, completionTokens = 1_000L,
            audioUsdPerMinute = 0.006, inputUsdPerMillionTokens = 1.0, outputUsdPerMillionTokens = 2.0)
        assertEquals(0.006 + 0.001 + 0.002, usd, 1e-9)
    }

    @Test
    fun `result is never negative or NaN`() {
        val negative = CostCalculator.estimateUsd(audioSeconds = -100.0, promptTokens = -5L, audioUsdPerMinute = -1.0)
        assertEquals(0.0, negative, 0.0)
        val nan = CostCalculator.estimateUsd(audioSeconds = Double.NaN, audioUsdPerMinute = 0.006)
        assertEquals(0.0, nan, 0.0)
        val infinite = CostCalculator.estimateUsd(audioSeconds = 60.0, audioUsdPerMinute = Double.POSITIVE_INFINITY)
        assertEquals(0.0, infinite, 0.0)
        assertTrue(CostCalculator.estimateUsd(0.0, 0L, 0L).isFinite())
    }

    @Test
    fun `zero usage costs zero`() {
        assertEquals(0.0, CostCalculator.estimateUsd(0.0, 0L, 0L, 9.9, 9.9, 9.9), 0.0)
    }
}
