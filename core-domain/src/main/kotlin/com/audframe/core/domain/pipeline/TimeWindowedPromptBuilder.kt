package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.StepStatus

/**
 * Builds a bounded ASR `prompt` for a specific audio chunk using:
 * 1) Visual terms extracted from **resolved** photos (`PHOTO && visionStatus == COMPLETED && visionResult != null`)
 *    located inside `[chunkStart - windowMs, chunkEnd + windowMs]` (default ±5 minutes), ordered by
 *    distance to the chunk interval (nearest first) and de-duplicated.
 * 2) Tail context from the preceding chunk transcript for cross-chunk continuity.
 *
 * The result is strictly kept under [maxTokens] (default 180). When the terms alone would blow the
 * budget, the transcript tail keeps a guaranteed minimum share so it is never starved out entirely.
 */
object TimeWindowedPromptBuilder {

    const val DEFAULT_WINDOW_MS: Long = 5 * 60 * 1_000L
    const val DEFAULT_MAX_TOKENS: Int = 180

    /** Minimum share of the budget reserved for the preceding-transcript tail when both compete. */
    internal const val TAIL_MIN_SHARE: Double = 0.30

    private const val KEYWORD_PREFIX = "关键词: "
    private const val TAIL_PREFIX = "前文: "

    fun buildPrompt(
        chunkStartMs: Long,
        chunkEndMs: Long,
        anchors: List<MediaAnchor>,
        previousTranscriptTail: String? = null,
        windowMs: Long = DEFAULT_WINDOW_MS,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
    ): String {
        if (maxTokens <= 0) return ""
        val rangeStart = (chunkStartMs - windowMs).coerceAtLeast(0L)
        val rangeEnd = chunkEndMs + windowMs
        val chunkMid = (chunkStartMs + chunkEndMs) / 2

        val nearbyTerms = anchors
            .asSequence()
            .filter { anchor ->
                anchor.type == AnchorType.PHOTO &&
                    anchor.visionStatus == StepStatus.COMPLETED &&
                    anchor.visionResult != null &&
                    anchor.offsetMs in rangeStart..rangeEnd
            }
            // Distance to the chunk interval (0 while inside), tie-broken by distance to the chunk midpoint.
            .sortedWith(
                compareBy<MediaAnchor> { intervalDistance(it.offsetMs, chunkStartMs, chunkEndMs) }
                    .thenBy { kotlin.math.abs(it.offsetMs - chunkMid) },
            )
            .flatMap { it.visionResult?.extractedTerms.orEmpty().asSequence() }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

        val tail = previousTranscriptTail?.trim().orEmpty()
        if (nearbyTerms.isEmpty() && tail.isEmpty()) return ""

        val keywordLine = if (nearbyTerms.isEmpty()) "" else KEYWORD_PREFIX + nearbyTerms.joinToString("、")
        val tailLine = if (tail.isEmpty()) "" else TAIL_PREFIX + tail
        val fullPrompt = listOf(keywordLine, tailLine).filter(String::isNotEmpty).joinToString("\n")
        if (estimateTokens(fullPrompt) <= maxTokens) return fullPrompt

        val separatorTokens = if (nearbyTerms.isNotEmpty() && tail.isNotEmpty()) estimateTokens("\n") else 0
        val keywordFullTokens = estimateTokens(keywordLine)
        val tailFullTokens = estimateTokens(tailLine)
        val keywordBudget: Int
        val tailBudget: Int
        when {
            nearbyTerms.isEmpty() -> {
                keywordBudget = 0
                tailBudget = maxTokens
            }
            tail.isEmpty() -> {
                keywordBudget = maxTokens
                tailBudget = 0
            }
            else -> {
                // Both budgets include their prefixes. A short tail returns its unused allowance to
                // the terms; otherwise each side keeps its guaranteed share of the total budget.
                val tailMax = maxOf(
                    (maxTokens * TAIL_MIN_SHARE).toInt(),
                    maxTokens - keywordFullTokens - separatorTokens,
                ).coerceAtLeast(0)
                tailBudget = minOf(tailFullTokens, tailMax)
                keywordBudget = (maxTokens - separatorTokens - tailBudget).coerceAtLeast(0)
            }
        }

        val sections = mutableListOf<String>()
        if (nearbyTerms.isNotEmpty() && keywordBudget > 0) {
            val truncated = truncateLine(keywordLine, KEYWORD_PREFIX.length, keywordBudget)
            if (truncated.length > KEYWORD_PREFIX.length) sections += truncated
        }
        if (tail.isNotEmpty() && tailBudget > 0) {
            val truncated = truncateLine(tailLine, TAIL_PREFIX.length, tailBudget)
            if (truncated.length > TAIL_PREFIX.length) sections += truncated
        }
        return sections.joinToString("\n")
    }

    /** Distance from [offsetMs] to the `[startMs, endMs]` interval; 0 when inside. */
    private fun intervalDistance(offsetMs: Long, startMs: Long, endMs: Long): Long =
        when {
            offsetMs < startMs -> startMs - offsetMs
            offsetMs > endMs -> offsetMs - endMs
            else -> 0L
        }

    /**
     * Truncates the payload after [headerLength] characters so the full line stays within [budget]
     * tokens, trimming dangling separators so a cut never leaves `、` at the end of a term list.
     */
    private fun truncateLine(line: String, headerLength: Int, budget: Int): String {
        if (estimateTokens(line) <= budget) return line
        var low = headerLength
        var high = line.length
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (estimateTokens(line.substring(0, mid)) <= budget) low = mid else high = mid - 1
        }
        return line.substring(0, low)
            .trimEnd()
            .trimEnd('、', ',', '，', ';', '；')
    }

    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjkCount = 0
        var asciiWords = 0
        var inAsciiWord = false
        for (ch in text) {
            when {
                ch.code >= 0x2E80 -> {
                    cjkCount++
                    inAsciiWord = false
                }
                ch.isLetterOrDigit() -> {
                    if (!inAsciiWord) {
                        asciiWords++
                        inAsciiWord = true
                    }
                }
                else -> {
                    inAsciiWord = false
                }
            }
        }
        return kotlin.math.ceil(cjkCount * 1.2 + asciiWords * 1.3).toInt().coerceAtLeast(1)
    }
}
