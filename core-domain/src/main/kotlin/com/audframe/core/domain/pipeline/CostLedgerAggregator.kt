package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.PipelineStage
import kotlin.math.max

/** Token / audio / spend totals for one capability bucket (ASR, Vision or LLM). */
data class CostBucket(
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val audioSeconds: Double = 0.0,
    val estimatedUsd: Double = 0.0,
    val estimatedCny: Double = 0.0,
    val callCount: Int = 0,
) {
    companion object {
        val EMPTY = CostBucket()
    }
}

/** Capability breakdown of a single recording session, sorted by total spend (then recency). */
data class SessionCostBreakdown(
    val sessionId: String,
    val sessionTitle: String,
    val vision: CostBucket,
    val asr: CostBucket,
    val llm: CostBucket,
    val totalUsd: Double,
    val totalCny: Double,
    val callCount: Int,
    val latestEntryEpochMs: Long,
)

/** Full billing dashboard projection over the real cost ledger. */
data class CostLedgerReport(
    val asr: CostBucket,
    val vision: CostBucket,
    val llm: CostBucket,
    val total: CostBucket,
    val sessions: List<SessionCostBreakdown>,
    val usdToCnyRate: Double,
)

/**
 * Pure aggregation of persisted [CostLedgerEntry] rows into ASR / Vision / LLM buckets, a per-session
 * ranking and the grand total. Hostile values (NaN, Infinity, negatives) are sanitized so the UI can
 * never render `NaN` or a negative bill.
 */
object CostLedgerAggregator {

    fun aggregate(
        entries: List<CostLedgerEntry>,
        sessionTitles: Map<String, String>,
        usdToCnyRate: Double,
    ): CostLedgerReport {
        val rate = if (usdToCnyRate.isFinite() && usdToCnyRate > 0.0) usdToCnyRate else PreFlightPricing.DEFAULT_USD_TO_CNY_RATE
        var asr = CostBucket.EMPTY
        var vision = CostBucket.EMPTY
        var llm = CostBucket.EMPTY
        val perSession = LinkedHashMap<String, CostBucket>()
        val perSessionLatest = HashMap<String, Long>()

        entries.forEach { entry ->
            val bucket = bucketFor(entry)
            val usd = sanitize(entry.estimatedUsd)
            val withCny = bucket.copy(estimatedCny = usd * rate)
            when (entry.stage) {
                PipelineStage.VISION -> vision = vision.plus(withCny)
                PipelineStage.ASR -> asr = asr.plus(withCny)
                PipelineStage.SUMMARY_MAP, PipelineStage.SUMMARY_REDUCE, PipelineStage.ASK_QA -> llm = llm.plus(withCny)
            }
            perSession[entry.sessionId] = (perSession[entry.sessionId] ?: CostBucket.EMPTY).plus(withCny)
            perSessionLatest[entry.sessionId] = maxOf(perSessionLatest[entry.sessionId] ?: Long.MIN_VALUE, entry.createdAtEpochMs)
        }

        val sessions = perSession.map { (sessionId, bucket) ->
            SessionCostBreakdown(
                sessionId = sessionId,
                sessionTitle = sessionTitles[sessionId]?.takeIf(String::isNotBlank) ?: sessionId,
                vision = entries.filter { it.sessionId == sessionId }.filter { it.stage == PipelineStage.VISION }.fold(CostBucket.EMPTY) { acc, e -> acc.plus(bucketFor(e).copy(estimatedCny = sanitize(e.estimatedUsd) * rate)) },
                asr = entries.filter { it.sessionId == sessionId }.filter { it.stage == PipelineStage.ASR }.fold(CostBucket.EMPTY) { acc, e -> acc.plus(bucketFor(e).copy(estimatedCny = sanitize(e.estimatedUsd) * rate)) },
                llm = entries.filter { it.sessionId == sessionId }.filter { it.stage != PipelineStage.VISION && it.stage != PipelineStage.ASR }.fold(CostBucket.EMPTY) { acc, e -> acc.plus(bucketFor(e).copy(estimatedCny = sanitize(e.estimatedUsd) * rate)) },
                totalUsd = bucket.estimatedUsd,
                totalCny = bucket.estimatedCny,
                callCount = bucket.callCount,
                latestEntryEpochMs = perSessionLatest[sessionId] ?: 0L,
            )
        }.sortedWith(compareByDescending<SessionCostBreakdown> { it.totalUsd }.thenByDescending { it.latestEntryEpochMs }.thenBy { it.sessionId })

        val total = CostBucket(
            promptTokens = asr.promptTokens + vision.promptTokens + llm.promptTokens,
            completionTokens = asr.completionTokens + vision.completionTokens + llm.completionTokens,
            audioSeconds = sanitize(asr.audioSeconds + vision.audioSeconds + llm.audioSeconds),
            estimatedUsd = sanitize(asr.estimatedUsd + vision.estimatedUsd + llm.estimatedUsd),
            estimatedCny = sanitize((asr.estimatedUsd + vision.estimatedUsd + llm.estimatedUsd) * rate),
            callCount = asr.callCount + vision.callCount + llm.callCount,
        )
        return CostLedgerReport(asr = asr, vision = vision, llm = llm, total = total, sessions = sessions, usdToCnyRate = rate)
    }

    private fun bucketFor(entry: CostLedgerEntry): CostBucket = CostBucket(
        promptTokens = entry.promptTokens.coerceAtLeast(0L),
        completionTokens = entry.completionTokens.coerceAtLeast(0L),
        audioSeconds = sanitize(entry.audioSeconds),
        estimatedUsd = sanitize(entry.estimatedUsd),
        estimatedCny = 0.0,
        callCount = 1,
    )

    private fun CostBucket.plus(other: CostBucket): CostBucket = CostBucket(
        promptTokens = promptTokens + other.promptTokens,
        completionTokens = completionTokens + other.completionTokens,
        audioSeconds = sanitize(audioSeconds + other.audioSeconds),
        estimatedUsd = sanitize(estimatedUsd + other.estimatedUsd),
        estimatedCny = sanitize(estimatedCny + other.estimatedCny),
        callCount = callCount + other.callCount,
    )

    private fun sanitize(value: Double): Double = if (value.isFinite()) max(0.0, value) else 0.0
}
