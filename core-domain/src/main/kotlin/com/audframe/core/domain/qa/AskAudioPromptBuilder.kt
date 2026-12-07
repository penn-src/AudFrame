package com.audframe.core.domain.qa

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.QaRole
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.pipeline.AdaptiveSummaryPlanner

/** All source material for one recording, already resolved from local storage. */
data class AskAudioSessionContext(
    val sessionId: String,
    val title: String,
    val totalDurationMs: Long,
    val segments: List<TranscriptSegment> = emptyList(),
    val anchors: List<MediaAnchor> = emptyList(),
    val activeNoteSummary: String? = null,
)

data class AskAudioPrompt(
    val systemPrompt: String,
    val userPrompt: String,
    val selectedSegmentCount: Int,
    val selectedPhotoCount: Int,
)

/**
 * Deterministic, local retrieval for Ask the Audio. It never calls a model or accesses Android.
 * Relevant utterances and their neighbours win; unmatched questions receive timeline coverage.
 */
object AskAudioPromptBuilder {
    const val FIXTURE_MODE_MARKER = "AUDFRAME_ASK_AUDIO_EVIDENCE_QA_V1"
    const val DEFAULT_MAX_CONTEXT_CHARS = 14_000

    val SYSTEM_PROMPT: String = """
        $FIXTURE_MODE_MARKER
        你是 AudFrame 的“问录音”助手。严格基于给定逐字稿、照片视觉内容和近期问答作答，不得编造或补充资料外事实。
        每个关键结论必须附证据：使用 [MM:SS]（一小时以上使用 [H:MM:SS]）及/或 [PHOTO#anchorId]，其中 anchorId 必须逐字来自上下文。
        资料中未提及、无法确定或证据不足时，必须如实告知，不得虚构引用。用简洁 Markdown 回答当前问题。
    """.trimIndent()

    fun build(
        sessions: List<AskAudioSessionContext>,
        question: String,
        history: List<QaMessage> = emptyList(),
        maxContextChars: Int = DEFAULT_MAX_CONTEXT_CHARS,
    ): AskAudioPrompt {
        val safeBudget = maxContextChars.coerceAtLeast(500)
        val queryTokens = tokenize(question)
        val historyText = history.sortedWith(compareBy({ it.createdAtEpochMs }, { it.id })).takeLast(6)
            .joinToString("\n") { "${if (it.role == QaRole.USER) "用户" else "助手"}：${it.contentMarkdown}" }
        val prefix = buildString {
            append("近期问答（最多三轮，时间正序）：\n").append(historyText.ifBlank { "无" }).append("\n\n")
            append("多模态证据上下文：\n")
        }
        val suffix = "\n\n当前问题：\n${question.trim()}"
        var remaining = (safeBudget - prefix.length - suffix.length).coerceAtLeast(0)
        val body = StringBuilder()
        var segmentCount = 0
        var photoCount = 0
        sessions.forEach { session ->
            val orderedSegments = session.segments.sortedWith(compareBy({ it.startSessionMs }, { it.id }))
            val scores = orderedSegments.map { score(it.text, queryTokens, question) }
            val selectedIds = LinkedHashSet<String>()
            if (scores.any { it > 0 }) {
                // Rank evidence before applying the budget. Low-scoring unigram noise at the
                // beginning of a long recording must never crowd out a precise later match.
                scores.mapIndexed { index, score -> index to score }
                    .filter { (_, score) -> score > 0 }
                    .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { it.first })
                    .forEach { (index, _) ->
                        (index - 1..index + 1).forEach { neighbour ->
                            orderedSegments.getOrNull(neighbour)?.let { selectedIds += it.id }
                        }
                    }
            } else if (orderedSegments.isNotEmpty()) {
                // Uniform endpoints and intermediate points preserve coverage of an unmatched long recording.
                val sampleCount = minOf(10, orderedSegments.size)
                (0 until sampleCount).mapTo(selectedIds) { sample ->
                    orderedSegments[sample * (orderedSegments.size - 1) / (sampleCount - 1).coerceAtLeast(1)].id
                }
            }
            val rankedSegments = if (scores.any { it > 0 }) {
                orderedSegments.filter { it.id in selectedIds }
                    .sortedWith(compareByDescending { segment -> scores[orderedSegments.indexOf(segment)] })
            } else {
                orderedSegments.filter { it.id in selectedIds }
            }
            val header = "\n## 会话 ${session.title}（id=${session.sessionId}，总时长 ${formatTime(session.totalDurationMs)}）\n"
            if (remaining < header.length) return@forEach
            body.append(header)
            remaining -= header.length
            session.activeNoteSummary?.takeIf(String::isNotBlank)?.let { summary ->
                // A note is supporting context, not a substitute for timestamped source evidence.
                val summaryLimit = minOf(800, (remaining / 5).coerceAtLeast(0))
                val prefixLength = "当前纪要摘要：".length + 1
                val contentLength = (summaryLimit - prefixLength).coerceAtLeast(0)
                val line = "当前纪要摘要：${summary.take(contentLength)}\n"
                if (line.length <= remaining) {
                    body.append(line)
                    remaining -= line.length
                }
            }
            val photos = session.anchors.filter { it.type == AnchorType.PHOTO && it.visionResult != null }
                .sortedWith(compareBy({ it.offsetMs }, { it.id }))
            val photoScores = photos.associate { it.id to score(anchorText(it), queryTokens, question) }
            val rankedPhotos = photos.filter { photoScores.getValue(it.id) > 0 }
                .ifEmpty { if (queryTokens.isEmpty()) photos.take(2) else emptyList() }
            rankedPhotos.forEach { anchor ->
                val line = formatPhoto(anchor, photos.indexOf(anchor) + 1) + "\n"
                if (line.length <= remaining) {
                    body.append(line)
                    remaining -= line.length
                    photoCount++
                }
            }
            val acceptedSegments = ArrayList<TranscriptSegment>()
            rankedSegments.forEach { segment ->
                val speaker = segment.speakerLabel?.let { " $it" }.orEmpty()
                val line = "[${formatTime(segment.startSessionMs)}]$speaker ${segment.text}\n"
                if (line.length <= remaining) {
                    acceptedSegments += segment
                    remaining -= line.length
                    segmentCount++
                }
            }
            // Restore the single authoritative timeline after relevance-based budget selection.
            acceptedSegments.sortedWith(compareBy({ it.startSessionMs }, { it.id })).forEach { segment ->
                val speaker = segment.speakerLabel?.let { " $it" }.orEmpty()
                body.append("[${formatTime(segment.startSessionMs)}]$speaker ${segment.text}\n")
            }
        }
        return AskAudioPrompt(SYSTEM_PROMPT, prefix + body.toString().trimEnd() + suffix, segmentCount, photoCount)
    }

    private fun formatPhoto(anchor: MediaAnchor, ordinal: Int): String {
        val result = anchor.visionResult ?: return ""
        return "[${formatTime(anchor.offsetMs)}] [PHOTO#$ordinal | id=${anchor.id}] " + listOfNotNull(
            anchor.tag?.let { "标签：$it" }, anchor.userNote?.let { "备注：$it" },
            result.summary.takeIf(String::isNotBlank), result.extractedMarkdown.takeIf(String::isNotBlank),
            result.extractedTerms.takeIf(List<String>::isNotEmpty)?.joinToString("、")?.let { "术语：$it" },
            result.errorDiagnosis?.let { "错因：$it" },
        ).joinToString("\n")
    }

    private fun anchorText(anchor: MediaAnchor): String = with(anchor) {
        listOfNotNull(tag, userNote, visionResult?.summary, visionResult?.extractedMarkdown,
            visionResult?.errorDiagnosis, visionResult?.extractedTerms?.joinToString(" ")).joinToString(" ")
    }

    private fun score(text: String, tokens: Set<String>, question: String): Int {
        if (text.isBlank()) return 0
        var total = if (question.trim().length >= 2 && text.contains(question.trim(), ignoreCase = true)) 12 else 0
        tokens.forEach { token -> if (text.contains(token, ignoreCase = true)) total += if (token.length >= 2) 4 else 1 }
        return total
    }

    /** Chinese unigrams/bigrams plus English/number words; no locale or platform tokenizer required. */
    internal fun tokenize(query: String): Set<String> {
        val tokens = linkedSetOf<String>()
        Regex("[A-Za-z0-9_]+").findAll(query.lowercase()).forEach { tokens += it.value }
        Regex("[\u3400-\u9fff]+").findAll(query).forEach { match ->
            val value = match.value
            value.forEach { tokens += it.toString() }
            value.windowed(2).forEach { tokens += it }
            if (value.length >= 3) tokens += value
        }
        return tokens
    }

    private fun formatTime(ms: Long): String = AdaptiveSummaryPlanner.formatTimestamp(ms.coerceAtLeast(0))
}
