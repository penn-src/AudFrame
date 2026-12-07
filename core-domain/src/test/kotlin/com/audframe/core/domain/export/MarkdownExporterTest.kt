package com.audframe.core.domain.export

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.ZoneOffset

class MarkdownExporterTest {

    private companion object {
        const val D = "$"
        const val INLINE_MATH = "${D}\\lim_{x \\to 0} \\frac{e^x - 1 - x}{x^2}$D"
        const val DISPLAY_MATH = "$D$D\n\\int_0^1 x^2 \\, dx = \\frac{1}{3}\n$D$D"

        /** 2026-12-04T19:30:00+08:00. */
        const val CREATED_AT = 1_796_383_800_000L

        /** 2026-12-04T20:30:00Z. */
        const val CREATED_AT_UTC_20_30 = 1_796_416_200_000L
    }

    private fun session(
        title: String = "高数微积分错题辅导",
        createdAtEpochMs: Long = CREATED_AT,
        scenePresetId: String = "tutoring",
    ) = RecordingSession(
        id = "session-1",
        title = title,
        scenePresetId = scenePresetId,
        createdAtEpochMs = createdAtEpochMs,
        totalDurationMs = 8_075_000L, // 02:14:35
        speechDurationMs = 6_492_000L, // 01:48:12
    )

    private fun note(body: String) = NoteDocument(
        id = "note-1",
        sessionId = "session-1",
        presetId = "tutoring",
        modelUsed = "gpt-4.1",
        createdAtEpochMs = CREATED_AT + 60_000L,
        suggestedTitle = "高数微积分错题辅导",
        markdownBody = body,
    )

    private fun photo(id: String, offsetMs: Long, path: String? = "photos/$id.jpg", summary: String? = null, tag: String? = null) = MediaAnchor(
        id = id,
        sessionId = "session-1",
        type = AnchorType.PHOTO,
        offsetMs = offsetMs,
        photoRelativePath = path,
        tag = tag,
        visionStatus = StepStatus.COMPLETED,
        visionResult = summary?.let { VisionAnalysisResult(summary = it, extractedMarkdown = "", extractedTerms = emptyList()) },
    )

    private fun bookmark(id: String, offsetMs: Long, tag: String? = null, note: String? = null) = MediaAnchor(
        id = id,
        sessionId = "session-1",
        type = AnchorType.BOOKMARK,
        offsetMs = offsetMs,
        tag = tag,
        userNote = note,
    )

    private fun segment(id: String, start: Long, end: Long, text: String, speaker: String? = null) = TranscriptSegment(
        id = id,
        sessionId = "session-1",
        chunkId = "chunk-0",
        startSessionMs = start,
        endSessionMs = end,
        speakerLabel = speaker,
        text = text,
    )

    private fun input(
        note: NoteDocument?,
        anchors: List<MediaAnchor> = emptyList(),
        segments: List<TranscriptSegment> = emptyList(),
        title: String = "高数微积分错题辅导",
        includeTranscript: Boolean = true,
        totalCostUsd: Double = 0.24,
        zoneOffset: ZoneOffset = ZoneOffset.ofHours(8),
        scenePresetId: String = "tutoring",
    ) = MarkdownExportInput(
        session = session(title = title, scenePresetId = scenePresetId),
        note = note,
        segments = segments,
        anchors = anchors,
        models = ExportModelInfo(vision = "gpt-4o-mini", asr = "whisper-1", llm = "gpt-4.1"),
        totalCostUsd = totalCostUsd,
        includeTranscript = includeTranscript,
        zoneOffset = zoneOffset,
    )

    private val frontmatter = listOf(
        "---",
        "title: \"高数微积分错题辅导\"",
        "date: 2026-12-04T19:30:00+08:00",
        "scene: tutoring",
        "duration: \"02:14:35\"",
        "speech_duration: \"01:48:12\"",
        "models:",
        "  vision: \"gpt-4o-mini\"",
        "  asr: \"whisper-1\"",
        "  llm: \"gpt-4.1\"",
        "cost_usd: 0.24",
        "tags: [AudFrame, tutoring]",
        "---",
    ).joinToString("\n")

    // ------------------------------------------------------------------ full snapshot

    @Test
    fun `note markdown snapshot matches SPEC 5_2 frontmatter and body protocol`() {
        val body = listOf(
            "## 课堂概览",
            "本次辅导围绕微积分极限求解展开 [00:00](audframe://seek?ms=0)。",
            "",
            "## 逐题精讲",
            "- **错因定位**：第二行展开 $INLINE_MATH 时漏了负号 [00:08](audframe://seek?ms=8500)。",
            "- **板书照片**：![照片#1](audframe://photo/p1)",
            "",
            DISPLAY_MATH,
            "",
            "补充说明见 [板书照片](audframe://photo/p1)。",
        ).joinToString("\n")
        val bundle = MarkdownExporter.export(input(note = note(body), anchors = listOf(photo("p1", 1_420_000L))))

        assertEquals("AudFrame_2026-12-04_高数微积分错题辅导", bundle.folderName)
        assertEquals(listOf(ExportAsset("p1", "photos/p1.jpg", "photo_001420.jpg")), bundle.assets)
        assertEquals(
            listOf(
                frontmatter,
                "",
                "## 课堂概览",
                "本次辅导围绕微积分极限求解展开 [00:00]。",
                "",
                "## 逐题精讲",
                "- **错因定位**：第二行展开 $INLINE_MATH 时漏了负号 [00:08]。",
                "- **板书照片**：![照片#1](assets/photo_001420.jpg)",
                "",
                DISPLAY_MATH,
                "",
                "补充说明见 [板书照片](assets/photo_001420.jpg)。",
                "",
            ).joinToString("\n"),
            bundle.noteMarkdown,
        )
        assertTrue(bundle.noteMarkdown.endsWith("\n"))
        assertFalse(bundle.noteMarkdown.endsWith("\n\n"))
    }

    @Test
    fun `transcript markdown interleaves segments photos and bookmarks on one timeline`() {
        val bundle = MarkdownExporter.export(
            input(
                note = note("# 纪要\n\n正文"),
                anchors = listOf(
                    bookmark("b1", 4_500L, tag = "考点", note = "泰勒展开要验证连续性"),
                    photo("p1", 9_500L, summary = "手写泰勒展开第二行符号错误", tag = "板书"),
                ),
                segments = listOf(
                    segment("t1", 0L, 4_000L, "我们来看刚才拍下的这道题。", speaker = "老师"),
                    segment("t2", 5_000L, 9_000L, "嗯，我看到这里应该保留负 x。", speaker = "学生"),
                    segment("t3", 10_000L, 12_000L, "没有说话人标签的句子。"),
                ),
            ),
        )

        assertEquals(
            listOf(
                "# 高数微积分错题辅导",
                "",
                "[00:00] **老师**：我们来看刚才拍下的这道题。",
                "",
                "> 🔖 [00:04] 考点 · 泰勒展开要验证连续性",
                "",
                "[00:05] **学生**：嗯，我看到这里应该保留负 x。",
                "",
                "![照片 @ 00:09](assets/photo_000009.jpg)",
                "> 标签: 板书 · 摘要: 手写泰勒展开第二行符号错误",
                "",
                "[00:10] 没有说话人标签的句子。",
                "",
            ).joinToString("\n"),
            bundle.transcriptMarkdown,
        )
    }

    // ------------------------------------------------------------------ frontmatter escaping

    @Test
    fun `yaml frontmatter escapes double quotes backslashes colons and newlines`() {
        val bundle = MarkdownExporter.export(
            input(
                note = note("# 纪要"),
                title = "他说\"你好\"\n下一行\\路径: C:\\tmp",
                totalCostUsd = 0.123456,
            ),
        )

        assertTrue(bundle.noteMarkdown.contains("title: \"他说\\\"你好\\\"\\n下一行\\\\路径: C:\\\\tmp\""))
        assertTrue(bundle.noteMarkdown.contains("cost_usd: 0.1235"))
        assertFalse(bundle.noteMarkdown.contains("cost_usd: 0.123456"))
    }

    @Test
    fun `scene id with colon is quoted in frontmatter and tags`() {
        val bundle = MarkdownExporter.export(input(note = note("# 纪要"), scenePresetId = "lecture: calculus", totalCostUsd = 0.0))

        assertTrue(bundle.noteMarkdown.contains("scene: \"lecture: calculus\""))
        assertTrue(bundle.noteMarkdown.contains("tags: [AudFrame, \"lecture: calculus\"]"))
    }

    @Test
    fun `cost is sanitized when negative NaN or infinite`() {
        fun costOf(value: Double): String {
            val bundle = MarkdownExporter.export(input(note = note("# 纪要"), totalCostUsd = value))
            return bundle.noteMarkdown.lineSequence().first { it.startsWith("cost_usd:") }.removePrefix("cost_usd:").trim()
        }

        assertEquals("0.00", costOf(Double.NaN))
        assertEquals("0.00", costOf(Double.NEGATIVE_INFINITY))
        assertEquals("0.00", costOf(-3.5))
        assertEquals("0.24", costOf(0.24))
        assertEquals("0.0001", costOf(1.0e-4))
        assertEquals("0.00", costOf(1.0e-9))
    }

    // ------------------------------------------------------------------ folder name

    @Test
    fun `folder name sanitizes illegal characters and path traversal`() {
        fun folderOf(title: String) = MarkdownExporter.export(input(note = null, title = title)).folderName

        assertEquals("AudFrame_2026-12-04_a b c d", folderOf("../a/b:c*d?"))
        assertEquals("AudFrame_2026-12-04_a.b.c", folderOf("..a..b..c.."))
        assertEquals("AudFrame_2026-12-04_session", folderOf("   "))
        assertEquals("AudFrame_2026-12-04_session", folderOf("..."))
        assertEquals("AudFrame_2026-12-04_带 斜杠 的 标题", folderOf("带/斜杠\\的:标题"))
        assertEquals("AudFrame_2026-12-04_emoji 📚 标题", folderOf("emoji 📚 标题"))
        assertEquals("AudFrame_2026-12-04_session", folderOf("\u0001\u0002"))
    }

    @Test
    fun `folder name can never escape the export root`() {
        val hostile = listOf(
            "../../../etc/passwd",
            "..\\..\\windows\\system32",
            "/absolute/path",
            "C:\\Users\\victim",
            "a/b",
            "..",
            ".",
        )
        hostile.forEach { title ->
            val folder = MarkdownExporter.export(input(note = null, title = title)).folderName
            assertFalse(folder.contains("/"), "folder for '$title' must not contain '/': $folder")
            assertFalse(folder.contains("\\"), "folder for '$title' must not contain '\\': $folder")
            assertFalse(folder.contains(".."), "folder for '$title' must not contain '..': $folder")
            assertEquals(folder, folder.trim())
        }
    }

    @Test
    fun `folder name truncates long titles without splitting emoji surrogate pairs`() {
        val sanitized = MarkdownExporter.export(input(note = null, title = "题".repeat(60)))
            .folderName.removePrefix("AudFrame_2026-12-04_")
        assertEquals(48, sanitized.codePointCount(0, sanitized.length))
        assertTrue(sanitized.all { it == '题' })

        val emojiSanitized = MarkdownExporter.export(input(note = null, title = "📚".repeat(60)))
            .folderName.removePrefix("AudFrame_2026-12-04_")
        assertEquals(48, emojiSanitized.codePointCount(0, emojiSanitized.length))
        assertFalse(emojiSanitized.contains('\uFFFD'))
        assertTrue(emojiSanitized.startsWith("📚"))
    }

    @Test
    fun `folder name date honors the injected zone offset`() {
        fun folderAt(offset: ZoneOffset) = MarkdownExporter.export(
            input(note = null, title = "t", zoneOffset = offset).copy(
                session = session(title = "t", createdAtEpochMs = CREATED_AT_UTC_20_30),
            ),
        ).folderName

        assertEquals("AudFrame_2026-12-05_t", folderAt(ZoneOffset.ofHours(8)))
        assertEquals("AudFrame_2026-12-04_t", folderAt(ZoneOffset.ofHours(-5)))
    }

    @Test
    fun `frontmatter date and offset honor the injected zone offset`() {
        val bundle = MarkdownExporter.export(
            input(note = note("# 纪要"), zoneOffset = ZoneOffset.ofHours(-5)).copy(
                session = session(createdAtEpochMs = CREATED_AT_UTC_20_30),
            ),
        )

        assertTrue(bundle.noteMarkdown.contains("date: 2026-12-04T15:30:00-05:00"))
    }

    // ------------------------------------------------------------------ assets

    @Test
    fun `photo links are rewritten to assets and same-second bursts never collide`() {
        val anchors = listOf(
            photo("p-b", 10_000L),
            photo("p-a", 10_500L),
            photo("p-c", 10_200L),
            photo("p-other", 3_215_000L),
            bookmark("b1", 10_000L),
            photo("no-file", 11_000L, path = null),
            photo("blank-path", 12_000L, path = ""),
        )
        val bundle = MarkdownExporter.export(
            input(
                note = note("![甲](audframe://photo/p-b)\n\n![乙](audframe://photo/p-c)\n\n![丙](audframe://photo/unknown)"),
                anchors = anchors,
            ),
        )

        // Stable order is (offsetMs, id): p-b at 10_000ms, p-c at 10_200ms, p-a at 10_500ms.
        assertEquals(
            listOf(
                ExportAsset("p-b", "photos/p-b.jpg", "photo_000010.jpg"),
                ExportAsset("p-c", "photos/p-c.jpg", "photo_000010_2.jpg"),
                ExportAsset("p-a", "photos/p-a.jpg", "photo_000010_3.jpg"),
                ExportAsset("p-other", "photos/p-other.jpg", "photo_003215.jpg"),
            ),
            bundle.assets,
        )
        val names = bundle.assets.map { it.exportFileName }
        assertEquals(names.size, names.toSet().size)
        assertEquals(
            "![甲](assets/photo_000010.jpg)\n\n![乙](assets/photo_000010_2.jpg)\n\n丙",
            bundle.noteMarkdown.substringAfterLast("---\n").trim(),
        )
    }

    @Test
    fun `unsafe source paths do not become export assets or links`() {
        val bundle = MarkdownExporter.export(
            input(
                note = note("![甲](audframe://photo/p1)"),
                anchors = listOf(photo("p1", 1_420_000L, path = "photos/../../escape.png"),
                    photo("p2", 1_420_000L, path = "/photos/absolute.jpg")),
            ),
        )

        assertTrue(bundle.assets.isEmpty())
        assertEquals("甲", bundle.noteMarkdown.substringAfterLast("---\n").trim())
    }

    // ------------------------------------------------------------------ protocol cleaning

    @Test
    fun `seek links keep a readable timestamp and drop the custom scheme`() {
        val bundle = MarkdownExporter.export(
            input(note = note("开头 [00:00](audframe://seek?ms=0) 中段 [01:23](audframe://seek?ms=83000) 结束。")),
        )

        val body = bundle.noteMarkdown.substringAfterLast("---\n").trim()
        assertEquals("开头 [00:00] 中段 [01:23] 结束。", body)
        assertFalse(body.contains("audframe://"))
    }

    @Test
    fun `latex formulas survive export byte for byte`() {
        val body = listOf(
            "公式 $INLINE_MATH 与矩阵",
            "",
            DISPLAY_MATH,
            "",
            "以及 ${D}a$D 单字符。",
        ).joinToString("\n")
        val bundle = MarkdownExporter.export(input(note = note(body)))

        assertTrue(bundle.noteMarkdown.contains(INLINE_MATH))
        assertTrue(bundle.noteMarkdown.contains(DISPLAY_MATH))
        assertTrue(bundle.noteMarkdown.contains("${D}a$D"))
    }

    @Test
    fun `multilingual content survives export without corruption`() {
        val body = "中文：泰勒展开与洛必达法则。\n\nEnglish: Taylor expansion and L'Hôpital's rule.\n\n日本語：テイラー展開とロピタルの定理。"
        val bundle = MarkdownExporter.export(input(note = note(body)))

        assertTrue(bundle.noteMarkdown.contains("中文：泰勒展开与洛必达法则。"))
        assertTrue(bundle.noteMarkdown.contains("English: Taylor expansion and L'Hôpital's rule."))
        assertTrue(bundle.noteMarkdown.contains("日本語：テイラー展開とロピタルの定理。"))
        assertFalse(bundle.noteMarkdown.contains("�"))
    }

    // ------------------------------------------------------------------ edge cases

    @Test
    fun `missing note degrades to a placeholder with every photo listed`() {
        val bundle = MarkdownExporter.export(
            input(
                note = null,
                anchors = listOf(photo("p1", 1_420_000L), photo("p2", 3_215_000L), bookmark("b1", 5_000L)),
                segments = listOf(segment("t1", 0L, 4_000L, "只有逐字稿")),
            ),
        )

        assertEquals(
            listOf(
                frontmatter,
                "",
                "# 高数微积分错题辅导",
                "",
                "这场录音还没有生成 AI 纪要，以下为本次录制拍摄的全部照片，原图保存在 `assets/` 目录。",
                "",
                "## 📷 照片",
                "",
                "- ![照片 @ 23:40](assets/photo_001420.jpg)",
                "- ![照片 @ 53:35](assets/photo_003215.jpg)",
                "",
            ).joinToString("\n"),
            bundle.noteMarkdown,
        )
    }

    @Test
    fun `includeTranscript false omits transcript markdown`() {
        val bundle = MarkdownExporter.export(
            input(
                note = note("# 纪要"),
                anchors = listOf(photo("p1", 1_420_000L)),
                segments = listOf(segment("t1", 0L, 4_000L, "句子")),
                includeTranscript = false,
            ),
        )

        assertNull(bundle.transcriptMarkdown)
        assertEquals(listOf("photo_001420.jpg"), bundle.assets.map { it.exportFileName })
    }

    @Test
    fun `transcript is empty-safe when there is nothing to render`() {
        val bundle = MarkdownExporter.export(input(note = note("# 纪要")))

        assertEquals("# 高数微积分错题辅导\n", bundle.transcriptMarkdown)
    }

    @Test
    fun `anchors from other sessions are ignored by the transcript timeline`() {
        val foreign = photo("foreign", 1_000L).copy(sessionId = "other-session")
        val bundle = MarkdownExporter.export(
            input(note = note("# 纪要"), anchors = listOf(photo("p1", 2_000L), foreign), segments = listOf(segment("t1", 0L, 1_000L, "句子"))),
        )

        assertEquals(listOf("p1"), bundle.assets.map { it.anchorId })
        assertFalse(bundle.transcriptMarkdown.orEmpty().contains("foreign"))
    }

    @Test
    fun `credentials in user content and model metadata are redacted before serialization`() {
        val token = "sk-" + "test".repeat(8)
        val password = "test-password-value"
        val bundle = MarkdownExporter.export(
            input(
                note = note("# 纪要\n\nAuthorization: Bearer $token"),
                title = "辅导 $token",
                anchors = listOf(photo("p1", 1_000L)),
                segments = listOf(segment("t1", 0, 1000, "password: $password")),
            ).copy(models = ExportModelInfo(token, "模型", "llm")),
        )

        val everything = bundle.folderName + bundle.noteMarkdown + bundle.transcriptMarkdown.orEmpty()
        assertFalse(everything.contains(token))
        assertFalse(everything.contains(password))
        assertTrue(everything.contains("辅导"))
        assertTrue(everything.contains("模型"))
    }

    @Test
    fun `citation-like syntax inside math is preserved while outside citations are rewritten`() {
        val link = "[00:10](audframe://seek?ms=10000)"
        val math = "${D}\\text{$link}$D\n\n$D$D\n\\text{$link}\n$D$D"
        val bundle = MarkdownExporter.export(input(note = note("$math\n\n$link")))
        assertEquals("$math\n\n[00:10]\n", bundle.noteMarkdown.substringAfter("\n---\n\n"))
    }

    @Nested
    inner class UnitTests {
        @Test
        fun `yaml double quoted escapes every significant character`() {
            assertEquals(
                "\"a\\\\b\\\"c\\nd\\re\\tf\\u0001g\"",
                MarkdownExporter.yamlDoubleQuoted("a\\b\"c\nd\re\tf\u0001g"),
            )
        }

        @Test
        fun `yaml scalar quotes only when necessary`() {
            assertEquals("tutoring", MarkdownExporter.yamlScalar("tutoring"))
            assertEquals("\"lecture: calculus\"", MarkdownExporter.yamlScalar("lecture: calculus"))
            assertEquals("\"true\"", MarkdownExporter.yamlScalar("true"))
            assertEquals("\"null\"", MarkdownExporter.yamlScalar("null"))
            assertEquals("\"with space\"", MarkdownExporter.yamlScalar("with space"))
            assertEquals("gpt-4o-mini", MarkdownExporter.yamlScalar("gpt-4o-mini"))
            assertEquals("\"\"", MarkdownExporter.yamlScalar(""))
        }

        @Test
        fun `durations format as wall clock`() {
            assertEquals("00:00:00", MarkdownExporter.formatDuration(-5L))
            assertEquals("00:00:00", MarkdownExporter.formatDuration(0L))
            assertEquals("00:01:05", MarkdownExporter.formatDuration(65_000L))
            assertEquals("02:14:35", MarkdownExporter.formatDuration(8_075_000L))
        }

        @Test
        fun `zone offsets format as explicit ISO offsets`() {
            assertEquals("+08:00", MarkdownExporter.formatOffset(ZoneOffset.ofHours(8)))
            assertEquals("-05:00", MarkdownExporter.formatOffset(ZoneOffset.ofHours(-5)))
            assertEquals("+05:30", MarkdownExporter.formatOffset(ZoneOffset.ofHoursMinutes(5, 30)))
            assertEquals("+00:00", MarkdownExporter.formatOffset(ZoneOffset.UTC))
        }
    }
}
