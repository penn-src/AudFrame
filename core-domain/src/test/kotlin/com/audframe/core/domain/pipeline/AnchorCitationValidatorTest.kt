package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteCitation
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.VisionAnalysisResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnchorCitationValidatorTest {

    private val duration = 3_600_000L

    private fun photo(id: String, offsetMs: Long) = MediaAnchor(
        id = id, sessionId = "s1", type = AnchorType.PHOTO, offsetMs = offsetMs, visionStatus = StepStatus.COMPLETED,
        visionResult = VisionAnalysisResult("summary", "md", listOf("t")),
    )

    private val anchors = listOf(photo("a1", 60_000L), photo("a2", 300_000L))

    @Test
    fun `valid seek link is normalized and recorded as a citation`() {
        val input = "回顾一下 [01:00](audframe://seek?ms=60000) 的内容。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertTrue(result.markdownBody.contains("[01:00](audframe://seek?ms=60000)"))
        assertEquals(listOf(NoteCitation(60_000L, null, "01:00")), result.citations)
    }

    @Test
    fun `bare MM-SS timestamp is converted into a clickable seek link`() {
        val input = "开头提到了 [05:00] 这个点。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertTrue(result.markdownBody.contains("[05:00](audframe://seek?ms=300000)"))
        assertEquals(300_000L, result.citations.single().offsetMs)
    }

    @Test
    fun `H-MM-SS timestamps are supported`() {
        val input = "见 [0:30:03] 和 [0:59:59]。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertTrue(result.markdownBody.contains("[0:30:03](audframe://seek?ms=1803000)"))
        assertTrue(result.markdownBody.contains("[0:59:59](audframe://seek?ms=3599000)"), "original H:MM:SS label style is preserved")
        assertEquals(listOf(1_803_000L, 3_599_000L), result.citations.map { it.offsetMs })
    }

    @Test
    fun `slightly out of range timestamp is clamped to total duration`() {
        val input = "结尾见 [60:10]。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertTrue(result.markdownBody.contains("[1:00:00](audframe://seek?ms=3600000)"), "clamped label is re-rendered to the real position")
        assertEquals(3_600_000L, result.citations.single().offsetMs)
    }

    @Test
    fun `grossly out of range hallucinated timestamp is degraded to plain text and not cited`() {
        val input = "编造的 [95:00] 时间。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertFalse(result.markdownBody.contains("audframe://seek"))
        assertTrue(result.markdownBody.contains("[95:00]"), "label kept as plain text")
        assertTrue(result.citations.isEmpty())
    }

    @Test
    fun `negative or malformed timestamp stays plain text`() {
        val result = AnchorCitationValidator.validate(" bogus [-1:00] and [99] ", anchors, duration)
        assertFalse(result.markdownBody.contains("audframe://seek"))
        assertTrue(result.citations.isEmpty())
    }

    @Test
    fun `valid photo reference is normalized to photo link with anchor offset`() {
        val input = "看这张 ![错题](audframe://photo/a1) 和 [PHOTO#a2]。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertTrue(result.markdownBody.contains("![照片#1](audframe://photo/a1)"))
        assertTrue(result.markdownBody.contains("![照片#2](audframe://photo/a2)"))
        assertEquals(listOf(NoteCitation(60_000L, "a1", "照片#1"), NoteCitation(300_000L, "a2", "照片#2")), result.citations)
    }

    @Test
    fun `1-based photo ordinal reference resolves against photo anchors`() {
        val input = "结合 [PHOTO#1] 分析，再看 [PHOTO#2]。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertTrue(result.markdownBody.contains("![照片#1](audframe://photo/a1)"))
        assertTrue(result.markdownBody.contains("![照片#2](audframe://photo/a2)"))
        assertEquals(listOf("a1", "a2"), result.citations.map { it.anchorId })
    }

    @Test
    fun `out of range ordinal photo reference is stripped to avoid crash on tap`() {
        val result = AnchorCitationValidator.validate("看 [PHOTO#7] 和 [PHOTO#0]。", anchors, duration)
        assertFalse(result.markdownBody.contains("audframe://photo"))
        assertTrue(result.citations.isEmpty())
    }

    @Test
    fun `hallucinated photo anchor id is stripped`() {
        val result = AnchorCitationValidator.validate("见 ![x](audframe://photo/ghost)。", anchors, duration)
        assertFalse(result.markdownBody.contains("audframe://photo"))
        assertTrue(result.citations.isEmpty())
    }

    @Test
    fun `bookmarks are not valid photo anchors`() {
        val bookmark = MediaAnchor(id = "bm", sessionId = "s1", type = AnchorType.BOOKMARK, offsetMs = 1_000L)
        val result = AnchorCitationValidator.validate("![x](audframe://photo/bm)", anchors + bookmark, duration)
        assertFalse(result.markdownBody.contains("audframe://photo"))
    }

    @Test
    fun `citations are deduplicated and ordered by first appearance`() {
        val input = "[00:30] 然后 [05:00] 又回到 [00:30]，最后 ![p](audframe://photo/a2)。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertEquals(listOf(30_000L, 300_000L, 300_000L), result.citations.map { it.offsetMs })
        assertEquals(listOf(null, null, "a2"), result.citations.map { it.anchorId })
        // [00:30] appears twice but is only cited once.
        assertEquals(3, result.citations.size)
    }

    @Test
    fun `citation timestamps remain clickable when LLM emitted extra whitespace or full-width digits`() {
        val result = AnchorCitationValidator.validate("见 [  05:00  ](audframe://seek?ms=300000)。", anchors, duration)
        assertTrue(result.markdownBody.contains("[05:00](audframe://seek?ms=300000)"))
    }

    @Test
    fun `timestamps embedded in audframe photo links are left untouched`() {
        val result = AnchorCitationValidator.validate("![照片#1](audframe://photo/a1)", anchors, duration)
        assertTrue(result.markdownBody.contains("![照片#1](audframe://photo/a1)"))
    }

    @Test
    fun `ordinary text without citations is unchanged`() {
        val input = "## 纯文本纪要\n\n没有任何引用。"
        val result = AnchorCitationValidator.validate(input, anchors, duration)
        assertEquals(input, result.markdownBody)
        assertTrue(result.citations.isEmpty())
    }

    @Test
    fun `residual Chinese or ellipsis photo placeholders are stripped cleanly when no photos exist`() {
        val input = "推导结论见 [PHOTO#锚点ID] 以及 [PHOTO#...] 说明，结尾还有 [PHOTO#板书1]"
        val result = AnchorCitationValidator.validate(input, emptyList(), duration)

        assertFalse(result.markdownBody.contains("[PHOTO#"))
        assertFalse(result.markdownBody.contains("  "))
        assertEquals("推导结论见 以及 说明，结尾还有", result.markdownBody)
        assertTrue(result.citations.isEmpty())
    }
}
