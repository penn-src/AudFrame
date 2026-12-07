package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment

/**
 * Adaptive Stage 3 planning (SPEC 4.2): a short/medium session is summarized in one LLM pass with
 * full global context, while a long session is split into 12-minute rolling blocks with 90 s of text
 * overlap and cross-block photo carry-over.
 */
sealed interface SummaryPlan {
    /** Chosen when `estimatedTokens < 32_000 && estimatedTokens < modelMaxContextTokens * 0.65`. */
    data class SinglePass(val document: String, val estimatedTokens: Int) : SummaryPlan

    data class RollingMapReduce(val blocks: List<SummaryBlock>, val estimatedTokens: Int) : SummaryPlan
}

data class SummaryBlock(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    /** Rendered prompt text (already includes overlap text and the carry-over photo header). */
    val text: String,
)

object AdaptiveSummaryPlanner {

    const val SINGLE_PASS_TOKEN_LIMIT: Int = 32_000
    const val SINGLE_PASS_CONTEXT_SHARE: Double = 0.65
    const val BLOCK_MS: Long = 12 * 60 * 1_000L
    const val OVERLAP_MS: Long = 90 * 1_000L
    const val MAX_CARRY_OVER_PHOTOS: Int = 2
    const val CARRY_OVER_HEADER: String = "[当前黑板/PPT延续画面]"

    fun plan(
        transcriptSegments: List<TranscriptSegment>,
        anchors: List<MediaAnchor>,
        modelMaxContextTokens: Int,
    ): SummaryPlan {
        val entries = buildEntries(transcriptSegments, anchors)
        if (entries.isEmpty()) return SummaryPlan.SinglePass("", 0)

        val resolvedPhotos = anchors.filter { it.isResolvedPhoto() }
        val totalTokens = estimateEntryTokens(entries)
        val safeLimit = (modelMaxContextTokens * SINGLE_PASS_CONTEXT_SHARE).toInt()
        val singlePass = totalTokens < SINGLE_PASS_TOKEN_LIMIT && totalTokens < safeLimit
        if (singlePass) return SummaryPlan.SinglePass(entries.joinToString("\n") { it.text }, totalTokens)

        val blocks = buildBlocks(entries, resolvedPhotos, safeLimit)
        return SummaryPlan.RollingMapReduce(blocks, totalTokens)
    }

    // ------------------------------------------------------------------ entries

    /** One time-ordered line of the multimodal document stream. */
    private data class Entry(val offsetMs: Long, val text: String, val sourceId: String)

    private fun buildEntries(segments: List<TranscriptSegment>, anchors: List<MediaAnchor>): List<Entry> {
        val entries = ArrayList<Entry>(segments.size + anchors.size)
        segments.forEach { segment ->
            val body = segment.text.trim()
            if (body.isEmpty()) return@forEach
            val speaker = segment.speakerLabel?.takeIf { it.isNotBlank() }?.let { "$it: " }.orEmpty()
            val line = "[${formatTimestamp(segment.startSessionMs)}] $speaker$body"
            entries += Entry(segment.startSessionMs, line, segment.id)
        }
        anchors.forEach { anchor ->
            when (anchor.type) {
                AnchorType.PHOTO -> if (anchor.isResolvedPhoto()) {
                    entries += Entry(anchor.offsetMs, renderPhotoLine(anchor), anchor.id)
                }
                AnchorType.BOOKMARK -> {
                    val parts = listOfNotNull(
                        anchor.tag?.takeIf(String::isNotBlank),
                        anchor.userNote?.takeIf(String::isNotBlank),
                    )
                    val suffix = if (parts.isEmpty()) "" else " " + parts.joinToString(" · ")
                    val line = "[BOOKMARK @ ${formatTimestamp(anchor.offsetMs)}]$suffix"
                    entries += Entry(anchor.offsetMs, line, anchor.id)
                }
            }
        }
        return entries.sortedWith(compareBy({ it.offsetMs }, { it.sourceId }))
    }

    /** `[PHOTO#id @ MM:SS] summary；错因: ...；标签: ...；备注: ...` */
    internal fun renderPhotoLine(anchor: MediaAnchor): String {
        val result = anchor.visionResult ?: return ""
        val details = buildString {
            append(result.summary.trim())
            result.errorDiagnosis?.takeIf(String::isNotBlank)?.let { append("；错因: $it") }
            anchor.tag?.takeIf(String::isNotBlank)?.let { append("；标签: $it") }
            anchor.userNote?.takeIf(String::isNotBlank)?.let { append("；备注: $it") }
        }.trim()
        val prefix = "[PHOTO#${anchor.id} @ ${formatTimestamp(anchor.offsetMs)}]"
        return if (details.isBlank()) prefix else "$prefix $details"
    }

    private fun MediaAnchor.isResolvedPhoto(): Boolean =
        type == AnchorType.PHOTO && visionStatus == StepStatus.COMPLETED && visionResult != null

    // ------------------------------------------------------------------ blocks

    private fun buildBlocks(entries: List<Entry>, resolvedPhotos: List<MediaAnchor>, safeLimit: Int): List<SummaryBlock> {
        val timelineEnd = entries.maxOf { it.offsetMs } + 1L
        val step = (BLOCK_MS - OVERLAP_MS).coerceAtLeast(1L)

        val blocks = ArrayList<SummaryBlock>()
        var blockIndex = 0
        var cursor = 0L
        while (cursor < timelineEnd) {
            val windowEnd = minOf(cursor + BLOCK_MS, timelineEnd)
            val header = buildCarryOverHeader(resolvedPhotos, cursor)
            val body = entries.filter { it.offsetMs in cursor until windowEnd }.joinToString("\n") { it.text }
            val fullText = listOf(header, body).filter(String::isNotBlank).joinToString("\n")

            // Fallback: a dense 12-minute block that still exceeds the safe window is split further by time.
            val pieces = if (TimeWindowedPromptBuilder.estimateTokens(fullText) < safeLimit || safeLimit <= 0) {
                listOf(Piece(cursor, windowEnd, fullText))
            } else {
                subdivide(entries, cursor, windowEnd, header, safeLimit)
            }
            pieces.forEach { piece ->
                blocks += SummaryBlock(blockIndex, piece.startMs, piece.endMs, piece.text)
                blockIndex++
            }
            if (windowEnd >= timelineEnd) break
            cursor += step
        }
        return blocks
    }

    private data class Piece(val startMs: Long, val endMs: Long, val text: String)

    /**
     * Splits an over-budget window into time-ordered sub-windows, each under [safeLimit].
     * A single entry that alone exceeds the limit is still emitted (truncated at the line boundary)
     * so a plan is always produced; the LLM prompt builder handles the remainder.
     */
    private fun subdivide(entries: List<Entry>, startMs: Long, endMs: Long, header: String, safeLimit: Int): List<Piece> {
        val windowEntries = entries.filter { it.offsetMs in startMs until endMs }
        if (windowEntries.isEmpty()) return listOf(Piece(startMs, endMs, header))

        val headerTokens = if (header.isBlank()) 0 else TimeWindowedPromptBuilder.estimateTokens(header) + 1
        val budget = (safeLimit - headerTokens).coerceAtLeast(1)
        val pieces = ArrayList<Piece>()
        var current = ArrayList<Entry>()
        var currentTokens = 0

        fun flush() {
            if (current.isEmpty()) return
            val text = listOf(header, current.joinToString("\n") { it.text }).filter(String::isNotBlank).joinToString("\n")
            pieces += Piece(current.first().offsetMs, current.last().offsetMs + 1L, text)
            current = ArrayList()
            currentTokens = 0
        }

        for (entry in windowEntries) {
            val entryTokens = TimeWindowedPromptBuilder.estimateTokens(entry.text) + 1
            if (current.isNotEmpty() && currentTokens + entryTokens > budget) flush()
            current += entry
            currentTokens += entryTokens
        }
        flush()
        return pieces
    }

    /**
     * Cross-block photo carry-over: for block `k > 0`, the 1~2 most recent resolved photos taken before
     * the block start are injected as `[当前黑板/PPT延续画面]` so "shoot first, explain later" context
     * survives the block boundary.
     */
    private fun buildCarryOverHeader(resolvedPhotos: List<MediaAnchor>, blockStartMs: Long): String {
        if (blockStartMs <= 0L) return ""
        val recent = resolvedPhotos
            .filter { it.offsetMs < blockStartMs }
            .sortedByDescending { it.offsetMs }
            .take(MAX_CARRY_OVER_PHOTOS)
        if (recent.isEmpty()) return ""
        return recent.joinToString(prefix = "$CARRY_OVER_HEADER\n", separator = "\n") { renderPhotoLine(it) }
    }

    private fun estimateEntryTokens(entries: List<Entry>): Int =
        TimeWindowedPromptBuilder.estimateTokens(entries.joinToString("\n") { it.text })

    /** `MM:SS` below one hour, `H:MM:SS` from one hour onwards. */
    internal fun formatTimestamp(ms: Long): String {
        val totalSeconds = (ms / 1_000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
        } else {
            "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
        }
    }
}
