package com.audframe.core.domain.qa

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteCitation
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.QaRole
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult
import com.audframe.core.domain.pipeline.AnchorCitationValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AskAudioPromptBuilderTest {
    private fun segment(id: String, start: Long, text: String) = TranscriptSegment(
        id = id, sessionId = "s1", chunkId = "c1", startSessionMs = start,
        endSessionMs = start + 5_000, text = text,
    )

    private fun photo(id: String, text: String, offset: Long = 8_000) = MediaAnchor(
        id = id, sessionId = "s1", type = AnchorType.PHOTO, offsetMs = offset,
        visionStatus = StepStatus.COMPLETED,
        visionResult = VisionAnalysisResult(summary = text, extractedMarkdown = text,
            extractedTerms = listOf("泰勒展开"), errorDiagnosis = "符号错误"),
    )

    @Test
    fun `relevant transcript photo and adjacent context are selected first`() {
        val prompt = AskAudioPromptBuilder.build(
            sessions = listOf(AskAudioSessionContext("s1", "高数辅导", 60_000,
                segments = listOf(segment("a", 0, "开场安排"), segment("b", 5_000, "无关的作业"),
                    segment("c", 10_000, "泰勒展开要保留负号"), segment("d", 15_000, "接着看洛必达")),
                anchors = listOf(photo("real-photo", "泰勒展开的错题")))),
            question = "泰勒展开的符号错误是什么？",
        )
        assertTrue(prompt.selectedSegmentCount >= 3)
        assertEquals(1, prompt.selectedPhotoCount)
        assertTrue(prompt.userPrompt.contains("[00:10]"))
        assertTrue(prompt.userPrompt.contains("[PHOTO#1 | id=real-photo]"))
        assertTrue(prompt.systemPrompt.contains("[PHOTO#anchorId]"))
        assertTrue(prompt.systemPrompt.contains("不得编造"))
    }

    @Test
    fun `budget truncates evidence and falls back to timeline coverage without keyword match`() {
        val segments = (0 until 40).map { segment("s$it", it * 5_000L, "第${it}段：" + "课堂内容".repeat(20)) }
        val prompt = AskAudioPromptBuilder.build(
            sessions = listOf(AskAudioSessionContext("s1", "长课", 200_000, segments)),
            question = "没有命中词的问题", maxContextChars = 1_200,
        )
        assertTrue(prompt.selectedSegmentCount in 1 until 40)
        assertTrue(prompt.userPrompt.length <= 1_600)
        assertTrue(prompt.userPrompt.contains("[00:00]"))
    }

    @Test
    fun `multiple sessions and last three rounds remain chronological`() {
        val history = (0L..7L).map { QaMessage("m$it", listOf("s1"), if (it % 2L == 0L) QaRole.USER else QaRole.ASSISTANT,
            "round-$it", createdAtEpochMs = it) }
        val prompt = AskAudioPromptBuilder.build(
            sessions = listOf(
                AskAudioSessionContext("s1", "第一场", 20_000, listOf(segment("a", 0, "微积分"))),
                AskAudioSessionContext("s2", "第二场", 20_000, listOf(segment("b", 0, "待办事项").copy(sessionId = "s2"))),
            ),
            history = history, question = "综合两场总结",
        )
        assertFalse(prompt.userPrompt.contains("round-1"))
        val first = prompt.userPrompt.indexOf("round-2")
        val last = prompt.userPrompt.indexOf("round-7")
        assertTrue(first in 0 until last)
        assertTrue(prompt.userPrompt.indexOf("第一场") < prompt.userPrompt.indexOf("第二场"))
        assertTrue(prompt.userPrompt.endsWith("综合两场总结"))
    }

    @Test
    fun `validated answer drops fake photo and out of range time but keeps real evidence`() {
        val answer = "负号写反了 [00:08] [PHOTO#real-photo]，另一个结论 [99:59] [PHOTO#fake]。"
        val result = AnchorCitationValidator.validate(answer, listOf(photo("real-photo", "错题")), 60_000)
        assertEquals(listOf(NoteCitation(8_000, label = "00:08"), NoteCitation(8_000, "real-photo", "照片#1")), result.citations)
        assertTrue(result.markdownBody.contains("audframe://photo/real-photo"))
        assertFalse(result.markdownBody.contains("PHOTO#fake"))
        assertFalse(result.markdownBody.contains("audframe://seek?ms=5999000"))
    }
    @Test
    fun `high scoring ending survives noisy prefix and long summary cannot starve transcript`() {
        val noise = (0 until 80).map { segment("noise-$it", it * 5_000L, "第${it}句的是普通课堂过渡内容") }
        val core = segment("core", 450_000, "量子引力核心结论：末尾证据必须保留")
        val prompt = AskAudioPromptBuilder.build(
            sessions = listOf(AskAudioSessionContext(
                sessionId = "s1", title = "长录音", totalDurationMs = 500_000,
                segments = noise + List(9) { segment("tail-$it", (80 + it) * 5_000L, "普通结尾") } + core,
                activeNoteSummary = "摘要".repeat(5_000),
            )),
            question = "量子引力核心结论", maxContextChars = 1_200,
        )
        assertTrue(prompt.userPrompt.contains("末尾证据必须保留"), "the high-scoring final segment must not be truncated by timeline order")
        assertTrue(prompt.selectedSegmentCount > 0, "the summary must leave budget for transcript evidence")
        assertTrue(prompt.userPrompt.length <= 1_400)
    }

}
