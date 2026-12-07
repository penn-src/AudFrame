package com.audframe.core.domain.export

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.pipeline.AdaptiveSummaryPlanner
import com.audframe.core.domain.timeline.TimelineEntry
import com.audframe.core.domain.timeline.TranscriptTimelineMerger
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Model identifiers recorded into the exported YAML frontmatter. */
data class ExportModelInfo(
    val vision: String,
    val asr: String,
    val llm: String,
)

/** Everything the exporter needs. Pure data so the whole export contract is testable without Android. */
data class MarkdownExportInput(
    val session: RecordingSession,
    val note: NoteDocument?,
    val segments: List<TranscriptSegment>,
    val anchors: List<MediaAnchor>,
    val models: ExportModelInfo,
    val totalCostUsd: Double,
    val includeTranscript: Boolean = true,
    /** Injected so snapshot tests never depend on the machine timezone. */
    val zoneOffset: ZoneOffset = ZoneOffset.ofHours(8),
)

/** One photo that must be copied into `assets/` under its collision-free export name. */
data class ExportAsset(
    val anchorId: String,
    val sourceRelativePath: String,
    val exportFileName: String,
)

/** The complete in-memory export; the caller streams it to a directory or a ZIP. */
data class ExportBundle(
    val folderName: String,
    val assets: List<ExportAsset>,
    val noteMarkdown: String,
    val transcriptMarkdown: String?,
)

/**
 * Renders one recording session into the SPEC 5.2 "standard local Markdown folder" layout that opens
 * unchanged in Obsidian / Typora / Notion:
 *
 * ```
 * AudFrame_2026-12-04_高数微积分辅导/
 * |-- note.md        (YAML frontmatter + relative `assets/` photo links)
 * |-- transcript.md  (optional chronological transcript)
 * `-- assets/photo_001420.jpg
 * ```
 *
 * Redacts recognized credential formats and caller-supplied secret matches before serialization.
 */
object MarkdownExporter {

    const val NOTE_FILE_NAME = "note.md"
    const val TRANSCRIPT_FILE_NAME = "transcript.md"
    const val ASSET_DIRECTORY = "assets"

    private const val APP_TAG = "AudFrame"
    private const val FALLBACK_TITLE = "session"
    private const val MAX_TITLE_CODEPOINTS = 48
    private const val SAFE_PHOTO_EXTENSION = ".jpg"

    private val ILLEGAL_FILENAME_CHARS = Regex("""[/\\:*?"<>|]""")
    private val CONTROL_CHARS = Regex("""\p{Cc}""")
    private val WHITESPACE_RUN = Regex("""[\s\p{Z}]+""")
    private val DOT_RUN = Regex("""\.{2,}""")
    private val PLAIN_YAML_SCALAR = Regex("""[A-Za-z_][A-Za-z0-9_-]*""")
    private val RESERVED_YAML_SCALARS = setOf("true", "false", "null", "yes", "no", "on", "off", "y", "n", "~")

    private val MARKDOWN_TOKEN = Regex(
        """(?<!\\)(?<math>\$\$[\s\S]*?(?<!\\)\$\$|(?<!\$)\$(?![\s$])[^\r\n$]*(?:\\\$[^\r\n$]*)*(?<![\s\\])\$(?![\d$]))""" +
            """|(?<image>!?)\[(?<label>[^\[\]\r\n]*)\]\(audframe://(?:photo/(?<photo>[^)\s]+)|seek\?ms=\d+)\)""",
    )
    private val CREDENTIAL = Regex(
        """(?i)\b(?:sk-[\w-]{16,}|AIza[\w-]{35}|gh[pousr]_[\w-]{20,}|github_pat_[\w-]{20,}|xox[baprs]-[\w-]{10,})\b""" +
            """|\bauthorization["']?[ \t]*:[ \t]*(?:bearer|basic)[ \t]+[A-Za-z0-9._~+/=-]+""" +
            """|["']?\b(?:api[ _-]?key|access[ _-]?token|password|passwd|client[ _-]?secret)["']?[ \t]*[:=][ \t]*(?:"[^"\r\n]+"|'[^'\r\n]+'|[^\s",;)\]}&]+)""" +
            """|(?<=://)[^/\s:@]+:[^/\s@]+@""",
    )

    private val DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT)
    private val DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /** Builds the whole export bundle. Deterministic for a fixed [MarkdownExportInput.zoneOffset]. */
    fun export(
        input: MarkdownExportInput,
        unavailablePhotoIds: Set<String> = emptySet(),
        redactKnownSecrets: (String) -> String = { it },
    ): ExportBundle {
        fun redact(value: String): String = CREDENTIAL.replace(redactKnownSecrets(value), "REDACTED")
        val assets = buildAssets(input.session.id, input.anchors).filterNot { it.anchorId in unavailablePhotoIds }
        val fileNameByAnchorId = assets.associate { it.anchorId to it.exportFileName }
        val textInput = input.copy(
            session = input.session.copy(title = redact(input.session.title), scenePresetId = redact(input.session.scenePresetId)),
            models = ExportModelInfo(redact(input.models.vision), redact(input.models.asr), redact(input.models.llm)),
        )
        return ExportBundle(
            folderName = buildFolderName(textInput.session, textInput.zoneOffset),
            assets = assets,
            noteMarkdown = buildNote(textInput, fileNameByAnchorId, ::redact),
            transcriptMarkdown = if (input.includeTranscript) buildTranscript(textInput, fileNameByAnchorId, ::redact) else null,
        )
    }

    // ------------------------------------------------------------------ assets

    /**
     * Every `PHOTO` anchor that owns a file, ordered by `offsetMs` then `id`, renamed to
     * `photo_%06d.jpg`. Same-second burst shots never collide: the second one becomes
     * `photo_000010_2.jpg`, the third `photo_000010_3.jpg`.
     */
    private fun buildAssets(sessionId: String, anchors: List<MediaAnchor>): List<ExportAsset> {
        val photos = anchors
            .asSequence()
            .filter { it.sessionId == sessionId }
            .filter { it.type == AnchorType.PHOTO && it.photoRelativePath?.let(::isSafePhotoPath) == true }
            .sortedWith(compareBy({ it.offsetMs }, { it.id }))
            .toList()
        val takenPerSecond = HashMap<Long, Int>()
        val result = ArrayList<ExportAsset>(photos.size)
        for (anchor in photos) {
            val seconds = anchor.offsetMs.coerceAtLeast(0L) / 1_000L
            val ordinal = (takenPerSecond[seconds] ?: 0) + 1
            takenPerSecond[seconds] = ordinal
            val exportFileName = if (ordinal == 1) {
                String.format(Locale.ROOT, "photo_%06d%s", seconds, SAFE_PHOTO_EXTENSION)
            } else {
                String.format(Locale.ROOT, "photo_%06d_%d%s", seconds, ordinal, SAFE_PHOTO_EXTENSION)
            }
            result += ExportAsset(
                anchorId = anchor.id,
                sourceRelativePath = checkNotNull(anchor.photoRelativePath),
                exportFileName = exportFileName,
            )
        }
        return result
    }

    private fun isSafePhotoPath(path: String): Boolean {
        val name = path.removePrefix("photos/")
        return name != path && name.isNotBlank() && name == name.trim() && !name.startsWith('.') && !name.endsWith('.') &&
            ".." !in name && name.none { it in "/\\:*?\"<>|" || it.isISOControl() }
    }

    // ------------------------------------------------------------------ folder name

    private fun buildFolderName(session: RecordingSession, zoneOffset: ZoneOffset): String {
        val date = LocalDateTime.ofInstant(Instant.ofEpochMilli(session.createdAtEpochMs), zoneOffset).format(DATE_FORMAT)
        return "${APP_TAG}_${date}_${sanitizeTitle(session.title)}"
    }

    /**
     * Cleans a title so it is always a single, safe path segment: illegal filename characters,
     * control characters, `..` runs, leading/trailing dots and whitespace are removed, the result is
     * truncated to [MAX_TITLE_CODEPOINTS] code points (never splitting a surrogate pair / Emoji), and
     * an empty result falls back to [FALLBACK_TITLE].
     */
    internal fun sanitizeTitle(raw: String): String {
        var text = CONTROL_CHARS.replace(raw, " ")
        text = ILLEGAL_FILENAME_CHARS.replace(text, " ")
        text = WHITESPACE_RUN.replace(text, " ")
        text = DOT_RUN.replace(text, ".")
        text = text.trim { it == '.' || it.isWhitespace() }
        val codePoints = text.codePoints().toArray()
        if (codePoints.size > MAX_TITLE_CODEPOINTS) {
            text = String(codePoints, 0, MAX_TITLE_CODEPOINTS)
            text = text.trim { it == '.' || it.isWhitespace() }
        }
        return text.ifEmpty { FALLBACK_TITLE }
    }

    // ------------------------------------------------------------------ note.md

    private fun buildNote(
        input: MarkdownExportInput,
        fileNameByAnchorId: Map<String, String>,
        redact: (String) -> String,
    ): String {
        val frontmatter = buildFrontmatter(input)
        val body = input.note
            ?.takeIf { it.sessionId == input.session.id }
            ?.let { redact(rewriteNoteBody(it.markdownBody, fileNameByAnchorId)) }
            ?: buildPlaceholderBody(input, fileNameByAnchorId)
        return frontmatter + "\n" + body.trimEnd() + "\n"
    }

    private fun buildFrontmatter(input: MarkdownExportInput): String = buildString {
        append("---\n")
        append("title: ").append(yamlDoubleQuoted(input.session.title)).append('\n')
        append("date: ").append(formatDateTime(input.session.createdAtEpochMs, input.zoneOffset)).append('\n')
        append("scene: ").append(yamlScalar(input.session.scenePresetId)).append('\n')
        append("duration: \"").append(formatDuration(input.session.totalDurationMs)).append("\"\n")
        append("speech_duration: \"").append(formatDuration(input.session.speechDurationMs)).append("\"\n")
        append("models:\n")
        append("  vision: ").append(yamlDoubleQuoted(input.models.vision)).append('\n')
        append("  asr: ").append(yamlDoubleQuoted(input.models.asr)).append('\n')
        append("  llm: ").append(yamlDoubleQuoted(input.models.llm)).append('\n')
        append("cost_usd: ").append(formatCost(input.totalCostUsd)).append('\n')
        append("tags: [").append(yamlScalar(APP_TAG)).append(", ").append(yamlScalar(input.session.scenePresetId)).append("]\n")
        append("---\n")
    }

    /**
     * Converts the in-app note protocol into portable Markdown: photo links become relative
     * `assets/` links, seek capsules keep only their readable `[MM:SS]` label, and LaTeX is passed
     * through untouched because none of the rules can match inside a `$...$` span.
     */
    private fun rewriteNoteBody(body: String, fileNameByAnchorId: Map<String, String>): String =
        MARKDOWN_TOKEN.replace(body) { match ->
            if (match.groups["math"] != null) return@replace match.value
            val label = match.groups["label"]?.value.orEmpty()
            val photoId = match.groups["photo"]?.value ?: return@replace "[$label]"
            val fileName = fileNameByAnchorId[photoId] ?: return@replace label
            "${match.groups["image"]?.value.orEmpty()}[$label]($ASSET_DIRECTORY/$fileName)"
        }

    /** No AI note yet: keep the export usable with a clear heading and every photo already taken. */
    private fun buildPlaceholderBody(input: MarkdownExportInput, fileNameByAnchorId: Map<String, String>): String {
        val title = input.session.title.lineSequence().joinToString(" ").trim().ifEmpty { "录音纪要" }
        val photos = input.anchors
            .asSequence()
            .filter { it.sessionId == input.session.id }
            .filter { it.type == AnchorType.PHOTO && fileNameByAnchorId.containsKey(it.id) }
            .sortedWith(compareBy({ it.offsetMs }, { it.id }))
            .toList()
        return buildString {
            append("# ").append(title).append("\n\n")
            append("这场录音还没有生成 AI 纪要，以下为本次录制拍摄的全部照片，原图保存在 `assets/` 目录。")
            if (photos.isNotEmpty()) {
                append("\n\n## 📷 照片\n")
                photos.forEach { anchor ->
                    append("\n- ![照片 @ ").append(AdaptiveSummaryPlanner.formatTimestamp(anchor.offsetMs))
                        .append("]($ASSET_DIRECTORY/").append(fileNameByAnchorId.getValue(anchor.id)).append(')')
                }
            }
        }
    }

    // ------------------------------------------------------------------ transcript.md

    /** Chronological transcript reusing the same single-timeline merger as the in-app transcript tab. */
    private fun buildTranscript(
        input: MarkdownExportInput,
        fileNameByAnchorId: Map<String, String>,
        redact: (String) -> String,
    ): String {
        val segments = input.segments.filter { it.sessionId == input.session.id }
        val entries = TranscriptTimelineMerger.merge(segments, input.anchors, input.session.id)
        val blocks = ArrayList<String>(entries.size + 1)
        input.session.title.lineSequence().joinToString(" ").trim().takeIf(String::isNotEmpty)?.let { blocks += "# $it" }
        entries.forEach { entry ->
            when (entry) {
                is TimelineEntry.SegmentEntry -> blocks += renderTranscriptSegment(entry.segment)
                is TimelineEntry.AnchorEntry -> blocks += renderTranscriptAnchor(entry.anchor, fileNameByAnchorId)
            }
        }
        return redact(blocks.joinToString("\n\n")) + "\n"
    }

    private fun renderTranscriptSegment(segment: TranscriptSegment): String {
        val timestamp = "[${AdaptiveSummaryPlanner.formatTimestamp(segment.startSessionMs)}]"
        val speaker = segment.speakerLabel?.trim().orEmpty()
        val text = segment.text.trim()
        return if (speaker.isEmpty()) "$timestamp $text" else "$timestamp **$speaker**：$text"
    }

    private fun renderTranscriptAnchor(anchor: MediaAnchor, fileNameByAnchorId: Map<String, String>): String {
        val timestamp = AdaptiveSummaryPlanner.formatTimestamp(anchor.offsetMs)
        return when (anchor.type) {
            AnchorType.PHOTO -> {
                val fileName = fileNameByAnchorId[anchor.id]
                val details = listOfNotNull(
                    anchor.tag?.takeIf(String::isNotBlank)?.let { "标签: $it" },
                    anchor.userNote?.takeIf(String::isNotBlank)?.let { "短注: $it" },
                    anchor.visionResult?.summary?.takeIf(String::isNotBlank)?.let { "摘要: $it" },
                )
                buildString {
                    if (fileName != null) {
                        append("![照片 @ ").append(timestamp).append("]($ASSET_DIRECTORY/").append(fileName).append(')')
                    } else {
                        append("> 📷 [").append(timestamp).append("] 照片文件缺失")
                    }
                    if (details.isNotEmpty()) append("\n> ").append(details.joinToString(" · "))
                }
            }
            AnchorType.BOOKMARK -> {
                val details = listOfNotNull(
                    anchor.tag?.takeIf(String::isNotBlank),
                    anchor.userNote?.takeIf(String::isNotBlank),
                )
                buildString {
                    append("> 🔖 [").append(timestamp).append(']')
                    if (details.isNotEmpty()) append(' ').append(details.joinToString(" · "))
                }
            }
        }
    }

    // ------------------------------------------------------------------ scalars

    /** Always double quoted, with YAML-significant characters escaped so the frontmatter stays parseable. */
    internal fun yamlDoubleQuoted(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { character ->
            when (character) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character.isISOControl() || character in "\u2028\u2029\uFFFE\uFFFF") {
                    append(String.format(Locale.ROOT, "\\u%04x", character.code))
                } else {
                    append(character)
                }
            }
        }
        append('"')
    }

    /** Plain scalar when it is provably safe for YAML, otherwise a double-quoted scalar. */
    internal fun yamlScalar(value: String): String =
        if (PLAIN_YAML_SCALAR.matches(value) && value.lowercase(Locale.ROOT) !in RESERVED_YAML_SCALARS) value else yamlDoubleQuoted(value)

    /** Non-negative, finite, 2-4 decimals, never scientific notation. */
    internal fun formatCost(value: Double): String {
        val safe = if (value.isFinite() && value > 0.0) value else 0.0
        val stripped = BigDecimal.valueOf(safe).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
        return stripped.setScale(stripped.scale().coerceAtLeast(2), RoundingMode.UNNECESSARY).toPlainString()
    }

    /** `02:14:35` style wall-clock duration; negative input is clamped to zero. */
    internal fun formatDuration(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    private fun formatDateTime(epochMs: Long, zoneOffset: ZoneOffset): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zoneOffset).format(DATE_TIME_FORMAT) + formatOffset(zoneOffset)

    /** `+08:00` / `-05:00` / `Z`-free explicit offset, so the frontmatter never depends on the JVM zone. */
    internal fun formatOffset(zoneOffset: ZoneOffset): String {
        val totalSeconds = zoneOffset.totalSeconds
        val sign = if (totalSeconds < 0) '-' else '+'
        val abs = if (totalSeconds < 0) -totalSeconds else totalSeconds
        val hours = abs / 3_600
        val minutes = (abs % 3_600) / 60
        val seconds = abs % 60
        return if (seconds == 0) {
            String.format(Locale.ROOT, "%c%02d:%02d", sign, hours, minutes)
        } else {
            String.format(Locale.ROOT, "%c%02d:%02d:%02d", sign, hours, minutes, seconds)
        }
    }
}
