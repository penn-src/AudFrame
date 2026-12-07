package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdaptiveSummaryPlannerTest {

    private fun transcript(id: String, startMs: Long, endMs: Long, text: String, speaker: String? = null) =
        TranscriptSegment(
            id = id, sessionId = "s1", chunkId = "c0",
            startSessionMs = startMs, endSessionMs = endMs, speakerLabel = speaker, text = text,
        )

    private fun photo(id: String, offsetMs: Long, summary: String, status: StepStatus = StepStatus.COMPLETED) =
        MediaAnchor(
            id = id, sessionId = "s1", type = AnchorType.PHOTO, offsetMs = offsetMs,
            visionStatus = status,
            visionResult = if (status == StepStatus.COMPLETED) VisionAnalysisResult(summary, "OCR $id", listOf("术语")) else null,
        )

    private fun bookmark(id: String, offsetMs: Long, tag: String?, note: String? = null) =
        MediaAnchor(id = id, sessionId = "s1", type = AnchorType.BOOKMARK, offsetMs = offsetMs, tag = tag, userNote = note)

    @Test
    fun `short recording is planned as a single pass with time ordered multimodal document`() {
        val segments = (0 until 20).map { i -> transcript("t$i", i * 10_000L, (i + 1) * 10_000L, "这是第 $i 句讲解内容。", speaker = "老师") }
        val plan = AdaptiveSummaryPlanner.plan(
            segments, listOf(photo("p1", 155_000L, "黑板上的极限公式")), modelMaxContextTokens = 128_000,
        )
        val single = plan as SummaryPlan.SinglePass
        assertTrue(single.document.isNotEmpty())
        assertTrue(single.estimatedTokens in 1 until 32_000)
        assertTrue(single.document.contains("[PHOTO#p1 @ 02:35] 黑板上的极限公式"))
        assertTrue(single.document.contains("[00:00] 老师: 这是第 0 句讲解内容。"))
        // Time ordered: photo at 2:35 comes after the sentence at 2:30 and before 2:40.
        val idx15 = single.document.indexOf("这是第 15 句")
        val idxPhoto = single.document.indexOf("PHOTO#p1")
        val idx16 = single.document.indexOf("这是第 16 句")
        assertTrue(idx15 < idxPhoto && idxPhoto < idx16)
    }

    @Test
    fun `rolling map reduce uses 12 minute blocks starting at zero with 90s overlap`() {
        val segments = (0 until 160).map { i -> transcript("t$i", i * 15_000L, (i + 1) * 15_000L, "课堂讲解句子内容编号" + i) }
        val plan = AdaptiveSummaryPlanner.plan(segments, emptyList(), modelMaxContextTokens = 2_000)
        val rolling = plan as SummaryPlan.RollingMapReduce
        assertTrue(rolling.blocks.size >= 2)
        assertTrue(rolling.estimatedTokens > 0)
        assertTrue(rolling.blocks.first().startMs == 0L)
        assertEquals(AdaptiveSummaryPlanner.BLOCK_MS, 720_000L)
        assertEquals(AdaptiveSummaryPlanner.OVERLAP_MS, 90_000L)
        // Block k>0 starts 90s before the previous block's end and carries that overlap text.
        val block0 = rolling.blocks[0]
        val block1 = rolling.blocks[1]
        assertEquals(720_000L - 90_000L, block1.startMs)
        val overlapStartIndex = (630_000L / 15_000L).toInt()
        assertTrue(block1.text.contains("课堂讲解句子内容编号$overlapStartIndex"))
        assertTrue(block0.text.contains("课堂讲解句子内容编号${overlapStartIndex}"))
        for (block in rolling.blocks) {
            assertTrue(TimeWindowedPromptBuilder.estimateTokens(block.text) < 2_000 * 0.65)
        }
    }

    @Test
    fun `rolling blocks carry the previous block's trailing resolved photos as carry-over context`() {
        val segments = (0 until 400).map { i -> transcript("t$i", i * 6_000L, (i + 1) * 6_000L, "长课堂讲解句子内容" + i) }
        // Block 0 = [0, 12:00); block 1 = [10:30, 22:30). A photo at 11:30 would be inside block 1's
        // overlap, so the "trailing photo of block 0" must be taken before 10:30.
        val anchors = listOf(
            photo("p-late-0", 600_000L, "第零块末尾板书"),
            photo("p-in-1", 780_000L, "第一块板书"),
            photo("p-in-2", 1_800_000L, "第二块板书"),
        )
        val plan = AdaptiveSummaryPlanner.plan(segments, anchors, modelMaxContextTokens = 6_000)
        val rolling = plan as SummaryPlan.RollingMapReduce
        assertTrue(rolling.blocks.size >= 3)

        val block0 = rolling.blocks[0]
        val block1 = rolling.blocks[1]
        assertTrue(block0.text.contains("第零块末尾板书"))
        assertFalse(block0.text.contains("[当前黑板/PPT延续画面]"))
        assertTrue(block1.text.contains("[当前黑板/PPT延续画面]"))
        assertTrue(block1.text.contains("第零块末尾板书"), "previous block's trailing photo is carried over")
        assertFalse(block1.text.contains("第二块板书"))
        // The header is the first line(s); the 90 s overlap text from block 0 is still present in the body.
        assertTrue(block1.text.contains("长课堂讲解句子内容105"), "90 s overlap text from block 0 is carried")
        // Block 0 itself never carries a header.
        assertTrue(block0.text.startsWith("[00:00]"))
    }

    @Test
    fun `carry-over injects at most the two most recent trailing photos`() {
        val segments = (0 until 400).map { i -> transcript("t$i", i * 6_000L, (i + 1) * 6_000L, "长课堂讲解句子内容" + i) }
        val anchors = listOf(
            photo("p-a", 590_000L, "板书A"),
            photo("p-b", 620_000L, "板书B"),
            photo("p-c", 700_000L, "板书C"),
            photo("p-d", 715_000L, "板书D"),
        )
        val plan = AdaptiveSummaryPlanner.plan(segments, anchors, modelMaxContextTokens = 6_000) as SummaryPlan.RollingMapReduce
        // Block 1 starts at 10:30; A (9:50) and B (10:20) precede it but C (11:40) / D (11:55) do not,
        // so C/D must be in the body and only A/B can be carried over.
        val lines = plan.blocks[1].text.lineSequence().toList()
        assertEquals("[当前黑板/PPT延续画面]", lines.first())
        val header = lines.take(3).joinToString("\n")
        assertTrue(header.contains("板书A"))
        assertTrue(header.contains("板书B"))
        assertFalse(header.contains("板书C"))
        assertFalse(header.contains("板书D"))
        // Most recent first inside the carry-over header.
        assertTrue(header.indexOf("板书B") < header.indexOf("板书A"))
        // C/D belong to block 1's own timeline and appear in the body, not the header.
        val body = lines.drop(3).joinToString("\n")
        assertTrue(body.contains("板书C"))
        assertTrue(body.contains("板书D"))
    }

    @Test
    fun `bookmarks with tags and notes are embedded into the timeline document`() {
        val segments = listOf(transcript("t0", 0L, 10_000L, "开始上课。"))
        val anchors = listOf(bookmark("b1", 5_000L, "考点", "这里会考"))
        val plan = AdaptiveSummaryPlanner.plan(segments, anchors, modelMaxContextTokens = 128_000) as SummaryPlan.SinglePass
        assertTrue(plan.document.contains("[00:05] [BOOKMARK @ 00:05]") || plan.document.contains("[BOOKMARK @ 00:05] 考点 · 这里会考"))
        assertTrue(plan.document.contains("考点"))
        assertTrue(plan.document.contains("这里会考"))
    }

    @Test
    fun `unresolved photo anchors never leak into the document`() {
        val anchors = listOf(photo("p-pending", 5_000L, "未解析", status = StepStatus.PENDING))
        val plan = AdaptiveSummaryPlanner.plan(listOf(transcript("t0", 0L, 10_000L, "开始上课。")), anchors, 128_000) as SummaryPlan.SinglePass
        assertFalse(plan.document.contains("未解析"))
    }

    @Test
    fun `photo anchors without any transcript still produce a valid single pass plan`() {
        val anchors = listOf(photo("p1", 0L, "白板内容"), photo("p2", 700_000L, "PPT 内容"))
        val plan = AdaptiveSummaryPlanner.plan(emptyList(), anchors, modelMaxContextTokens = 128_000)
        val single = plan as SummaryPlan.SinglePass
        assertTrue(single.document.contains("PHOTO#p1"))
        assertTrue(single.document.contains("PHOTO#p2"))
    }

    @Test
    fun `dense block is subdivided below the safe token cap`() {
        val segments = (0 until 600).map { i -> transcript("t$i", i * 1_200L, (i + 1) * 1_200L, "极密集的课堂讲解内容句子" + i) }
        val plan = AdaptiveSummaryPlanner.plan(segments, emptyList(), modelMaxContextTokens = 800)
        val rolling = plan as SummaryPlan.RollingMapReduce
        assertTrue(rolling.blocks.size >= 3)
        for (block in rolling.blocks) {
            assertTrue(TimeWindowedPromptBuilder.estimateTokens(block.text) < 800 * 0.65, "block exceeded safe window")
        }
    }

    @Test
    fun `empty inputs still yield a single pass plan`() {
        val plan = AdaptiveSummaryPlanner.plan(emptyList(), emptyList(), modelMaxContextTokens = 128_000)
        assertTrue(plan is SummaryPlan.SinglePass)
    }
}
