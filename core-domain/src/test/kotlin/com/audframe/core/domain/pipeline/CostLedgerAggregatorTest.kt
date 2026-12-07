package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.PipelineStage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CostLedgerAggregatorTest {

    private fun entry(
        id: String,
        sessionId: String,
        stage: PipelineStage,
        usd: Double,
        prompt: Long = 0L,
        completion: Long = 0L,
        audioSeconds: Double = 0.0,
        createdAtEpochMs: Long = 1_000L,
    ) = CostLedgerEntry(
        id = id, sessionId = sessionId, stage = stage, providerName = "openai", modelName = "gpt-4.1-mini",
        audioSeconds = audioSeconds, promptTokens = prompt, completionTokens = completion,
        estimatedUsd = usd, createdAtEpochMs = createdAtEpochMs,
    )

    @Test
    fun `entries are split by asr vision and llm capability buckets`() {
        val report = CostLedgerAggregator.aggregate(
            entries = listOf(
                entry("a1", "s1", PipelineStage.ASR, 0.06, audioSeconds = 600.0),
                entry("v1", "s1", PipelineStage.VISION, 0.01, prompt = 1_000, completion = 200),
                entry("m1", "s1", PipelineStage.SUMMARY_MAP, 0.02, prompt = 2_000, completion = 300),
                entry("r1", "s1", PipelineStage.SUMMARY_REDUCE, 0.03, prompt = 3_000, completion = 400),
                entry("q1", "s1", PipelineStage.ASK_QA, 0.04, prompt = 4_000, completion = 500),
            ),
            sessionTitles = mapOf("s1" to "微积分辅导"),
            usdToCnyRate = 7.25,
        )

        assertEquals(0.06, report.asr.estimatedUsd, 1e-9)
        assertEquals(600.0, report.asr.audioSeconds, 1e-9)
        assertEquals(1, report.asr.callCount)
        assertEquals(0.01, report.vision.estimatedUsd, 1e-9)
        assertEquals(1_000L, report.vision.promptTokens)
        assertEquals(200L, report.vision.completionTokens)
        // SUMMARY_MAP + SUMMARY_REDUCE + ASK_QA all roll up into the LLM bucket.
        assertEquals(0.09, report.llm.estimatedUsd, 1e-9)
        assertEquals(9_000L, report.llm.promptTokens)
        assertEquals(1_200L, report.llm.completionTokens)
        assertEquals(3, report.llm.callCount)

        assertEquals(0.16, report.total.estimatedUsd, 1e-9)
        assertEquals(0.16 * 7.25, report.total.estimatedCny, 1e-9)
        assertEquals(5, report.total.callCount)
        assertEquals(10_000L, report.total.promptTokens)
        assertEquals(1_400L, report.total.completionTokens)
        assertEquals(600.0, report.total.audioSeconds, 1e-9)
    }

    @Test
    fun `per-session breakdown aggregates each session exactly and sorts by total spend`() {
        val report = CostLedgerAggregator.aggregate(
            entries = listOf(
                entry("a1", "s1", PipelineStage.ASR, 0.06, audioSeconds = 600.0),
                entry("v1", "s1", PipelineStage.VISION, 0.01, prompt = 1_000, completion = 200),
                entry("a2", "s2", PipelineStage.ASR, 0.30, audioSeconds = 3_000.0),
                entry("q2", "s2", PipelineStage.ASK_QA, 0.02, prompt = 500, completion = 100),
                entry("v3", "s3", PipelineStage.VISION, 0.005, prompt = 300, completion = 50),
            ),
            sessionTitles = mapOf("s1" to "微积分辅导", "s2" to "会议记录", "s3" to "访谈"),
            usdToCnyRate = 7.25,
        )

        assertEquals(listOf("s2", "s1", "s3"), report.sessions.map { it.sessionId })
        val s1 = report.sessions.first { it.sessionId == "s1" }
        assertEquals("微积分辅导", s1.sessionTitle)
        assertEquals(0.07, s1.totalUsd, 1e-9)
        assertEquals(0.07 * 7.25, s1.totalCny, 1e-9)
        assertEquals(0.06, s1.asr.estimatedUsd, 1e-9)
        assertEquals(0.01, s1.vision.estimatedUsd, 1e-9)
        assertEquals(0.0, s1.llm.estimatedUsd, 0.0)
        assertEquals(2, s1.callCount)
        assertEquals(0.32, report.sessions.first { it.sessionId == "s2" }.totalUsd, 1e-9)
    }

    @Test
    fun `session ordering falls back to most recent entry when totals tie`() {
        val report = CostLedgerAggregator.aggregate(
            entries = listOf(
                entry("old", "s1", PipelineStage.ASR, 0.10, createdAtEpochMs = 100L),
                entry("new", "s2", PipelineStage.ASR, 0.10, createdAtEpochMs = 900L),
            ),
            sessionTitles = emptyMap(),
            usdToCnyRate = 7.25,
        )
        assertEquals(listOf("s2", "s1"), report.sessions.map { it.sessionId })
    }

    @Test
    fun `unknown session titles fall back to the session id`() {
        val report = CostLedgerAggregator.aggregate(
            entries = listOf(entry("a1", "s1", PipelineStage.ASR, 0.01)),
            sessionTitles = emptyMap(),
            usdToCnyRate = 7.25,
        )
        assertEquals("s1", report.sessions.single().sessionTitle)
    }

    @Test
    fun `empty ledger yields a zeroed report`() {
        val report = CostLedgerAggregator.aggregate(emptyList(), emptyMap(), 7.25)
        assertEquals(0, report.total.callCount)
        assertEquals(0.0, report.total.estimatedUsd, 0.0)
        assertEquals(0.0, report.total.estimatedCny, 0.0)
        assertTrue(report.sessions.isEmpty())
        assertEquals(0.0, report.asr.estimatedUsd, 0.0)
        assertEquals(0.0, report.vision.estimatedUsd, 0.0)
        assertEquals(0.0, report.llm.estimatedUsd, 0.0)
    }

    @Test
    fun `hostile usd values are sanitized instead of poisoning the totals`() {
        val hostile = entry("bad", "s1", PipelineStage.ASR, Double.NaN, audioSeconds = -60.0).copy(
            estimatedUsd = Double.NEGATIVE_INFINITY,
            promptTokens = -5L,
        )
        val report = CostLedgerAggregator.aggregate(listOf(hostile), mapOf("s1" to "t"), usdToCnyRate = Double.NaN)
        assertEquals(0.0, report.total.estimatedUsd, 0.0)
        assertEquals(0.0, report.total.estimatedCny, 0.0)
        assertEquals(0.0, report.total.audioSeconds, 0.0)
        assertEquals(0L, report.total.promptTokens)
        assertEquals(1, report.total.callCount)
    }
}
