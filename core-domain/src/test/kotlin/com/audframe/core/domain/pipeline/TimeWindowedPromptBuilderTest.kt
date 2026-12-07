package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.VisionAnalysisResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimeWindowedPromptBuilderTest {

    private fun photo(
        id: String,
        offsetMs: Long,
        terms: List<String>,
        status: StepStatus = StepStatus.COMPLETED,
    ) = MediaAnchor(
        id = id,
        sessionId = "s1",
        type = AnchorType.PHOTO,
        offsetMs = offsetMs,
        visionStatus = status,
        visionResult = VisionAnalysisResult(summary = "board", extractedMarkdown = "", extractedTerms = terms),
    )

    @Test
    fun `includes only terms inside time window and respects 180 token cap`() {
        val nearAnchor = photo("a1", 620_000L, listOf("拉格朗日中值定理", "罗尔定理", "闭区间连续"))
        val farAnchor = photo("a2", 3_600_000L, listOf("傅里叶级数"))

        val prompt = TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = 600_000L,
            chunkEndMs = 840_000L,
            anchors = listOf(nearAnchor, farAnchor),
            previousTranscriptTail = "刚才我们证明了罗尔定理在闭区间上的成立条件。",
        )

        assertTrue(prompt.contains("拉格朗日中值定理"))
        assertFalse(prompt.contains("傅里叶级数"))
        assertTrue(TimeWindowedPromptBuilder.estimateTokens(prompt) <= TimeWindowedPromptBuilder.DEFAULT_MAX_TOKENS)
    }

    @Test
    fun `terms at exactly the plus minus 5 minute boundary are included and beyond are excluded`() {
        // chunk [600_000, 660_000]; window = [300_000, 960_000]
        val atStart = photo("start", 300_000L, listOf("边界起点术语"))
        val atEnd = photo("end", 960_000L, listOf("边界终点术语"))
        val before = photo("before", 299_999L, listOf("窗口之外术语"))

        val prompt = TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = 600_000L,
            chunkEndMs = 660_000L,
            anchors = listOf(atStart, atEnd, before),
        )

        assertTrue(prompt.contains("边界起点术语"))
        assertTrue(prompt.contains("边界终点术语"))
        assertFalse(prompt.contains("窗口之外术语"))
    }

    @Test
    fun `unresolved failed and bookmark anchors never contribute terms`() {
        val unresolved = photo("pending", 610_000L, listOf("未解析术语"), status = StepStatus.PENDING)
        val failed = photo("failed", 615_000L, listOf("失败术语"), status = StepStatus.FAILED)
        // A PHOTO that is COMPLETED but has a null visionResult must also be ignored.
        val nullResult = MediaAnchor(
            id = "nullResult", sessionId = "s1", type = AnchorType.PHOTO, offsetMs = 620_000L,
            visionStatus = StepStatus.COMPLETED, visionResult = null,
        )
        val bookmark = MediaAnchor(
            id = "bm", sessionId = "s1", type = AnchorType.BOOKMARK, offsetMs = 625_000L,
            visionStatus = StepStatus.COMPLETED,
            visionResult = VisionAnalysisResult(summary = "x", extractedMarkdown = "", extractedTerms = listOf("打点术语")),
        )

        val prompt = TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = 600_000L,
            chunkEndMs = 660_000L,
            anchors = listOf(unresolved, failed, nullResult, bookmark),
        )

        assertEquals("", prompt)
    }

    @Test
    fun `terms are ordered nearest first by distance to the chunk interval and deduplicated`() {
        // chunk [600_000, 660_000]; nearest interval distance ordering
        val far = photo("far", 350_000L, listOf("远端术语", "共享术语"))
        val near = photo("near", 610_000L, listOf("近端术语", "共享术语"))
        val mid = photo("mid", 900_000L, listOf("中间术语"))

        val prompt = TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = 600_000L,
            chunkEndMs = 660_000L,
            anchors = listOf(far, mid, near),
        )

        val keywordLine = prompt.lineSequence().first { it.startsWith("关键词") }
        val terms = keywordLine.removePrefix("关键词:").split("、").map(String::trim)
        assertEquals(listOf("近端术语", "共享术语", "中间术语", "远端术语"), terms)
    }

    @Test
    fun `tail sentences are kept when terms would otherwise consume the whole budget`() {
        val hugeTerms = (1..200).map { "专有术语编号$it" }
        val anchor = photo("a1", 610_000L, hugeTerms)
        val tail = "上一切片最后一句用于衔接上文语境避免跨切片语义断裂。"

        val prompt = TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = 600_000L,
            chunkEndMs = 660_000L,
            anchors = listOf(anchor),
            previousTranscriptTail = tail,
            maxTokens = 180,
        )

        assertTrue(TimeWindowedPromptBuilder.estimateTokens(prompt) <= 180)
        assertTrue(prompt.contains("前文:"), "tail section must survive the term flood")
        // The tail (36 CJK chars ≈ 44 tokens) must retain a reasonable share, not be starved.
        val tailLine = prompt.lineSequence().first { it.startsWith("前文:") }
        assertTrue(TimeWindowedPromptBuilder.estimateTokens(tailLine) >= 30)
    }


    @Test
    fun `long transcript tail and visual terms both survive within budget`() {
        val anchors = listOf(
            photo("a1", 610_000L, listOf("拉格朗日中值定理", "罗尔定理", "柯西中值定理")),
            photo("a2", 620_000L, listOf("泰勒展开", "麦克劳林公式")),
        )
        val tail = "上一切片最后一句用于衔接上下文并解释极限连续与可导之间的关系。".repeat(20)
        assertTrue(TimeWindowedPromptBuilder.estimateTokens(tail) > 250)

        val prompt = TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = 600_000L,
            chunkEndMs = 660_000L,
            anchors = anchors,
            previousTranscriptTail = tail,
            maxTokens = 180,
        )

        assertTrue(prompt.contains("关键词:"))
        assertTrue(prompt.contains("拉格朗日中值定理"))
        assertTrue(prompt.contains("前文:"))
        assertTrue(prompt.contains("上一切片最后一句"))
        assertTrue(TimeWindowedPromptBuilder.estimateTokens(prompt) <= 180)
    }

    @Test
    fun `truncates oversized prompt strictly within token budget`() {
        val hugeTerms = (1..200).map { "专有术语编号$it" }
        val anchor = photo("a1", 10_000L, hugeTerms)

        val prompt = TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = 0L,
            chunkEndMs = 240_000L,
            anchors = listOf(anchor),
            maxTokens = 180,
        )

        assertTrue(prompt.isNotEmpty())
        assertTrue(TimeWindowedPromptBuilder.estimateTokens(prompt) <= 180)
    }

    @Test
    fun `prompt ends cleanly without dangling separator when truncated mid-list`() {
        val hugeTerms = (1..300).map { "术语" + it.toString().padStart(4, '0') + "补充说明文字" }
        val anchor = photo("a1", 10_000L, hugeTerms)

        val prompt = TimeWindowedPromptBuilder.buildPrompt(0L, 240_000L, listOf(anchor), maxTokens = 180)

        assertTrue(TimeWindowedPromptBuilder.estimateTokens(prompt) <= 180)
        assertFalse(prompt.trimEnd().endsWith("、"))
        assertFalse(prompt.trimEnd().endsWith("关键词:"))
    }

    @Test
    fun `only tail context without any photo still builds a prompt`() {
        val prompt = TimeWindowedPromptBuilder.buildPrompt(
            chunkStartMs = 0L,
            chunkEndMs = 100_000L,
            anchors = emptyList(),
            previousTranscriptTail = "上一段讲到了极限的定义。",
        )
        assertTrue(prompt.startsWith("前文:"))
        assertTrue(TimeWindowedPromptBuilder.estimateTokens(prompt) <= 180)
    }
}
