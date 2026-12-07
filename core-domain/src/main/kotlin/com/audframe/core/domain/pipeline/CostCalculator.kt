package com.audframe.core.domain.pipeline

import kotlin.math.max

/**
 * Pure cost conversion for the ledger and the Stage 0 pre-flight estimate. Every input is sanitized
 * so the result is always a finite, non-negative USD value (never NaN / Infinity / negative).
 */
object CostCalculator {

    fun estimateUsd(
        audioSeconds: Double = 0.0,
        promptTokens: Long = 0L,
        completionTokens: Long = 0L,
        audioUsdPerMinute: Double = 0.0,
        inputUsdPerMillionTokens: Double = 0.0,
        outputUsdPerMillionTokens: Double = 0.0,
    ): Double {
        val audio = sanitize(audioSeconds) / 60.0 * sanitize(audioUsdPerMinute)
        val input = sanitize(promptTokens.toDouble()) / 1_000_000.0 * sanitize(inputUsdPerMillionTokens)
        val output = sanitize(completionTokens.toDouble()) / 1_000_000.0 * sanitize(outputUsdPerMillionTokens)
        return sanitize(audio + input + output)
    }

    private fun sanitize(value: Double): Double =
        if (value.isFinite()) max(0.0, value) else 0.0
}
