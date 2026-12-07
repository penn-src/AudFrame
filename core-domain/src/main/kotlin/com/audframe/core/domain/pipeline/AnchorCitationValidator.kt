package com.audframe.core.domain.pipeline

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteCitation

/** Result of locally validating and normalizing an LLM-generated summary against real anchors. */
data class ValidatedSummary(
    val markdownBody: String,
    val citations: List<NoteCitation>,
)

/**
 * Guarantees that every clickable `audframe://seek?ms=...` / `audframe://photo/{anchorId}` capsule in
 * an AI note points at a real position/photo (SPEC 4.2: local citation validation).
 *
 * Timestamps: valid → normalized seek link + [NoteCitation]; slightly out of range (within
 * [CLAMP_TOLERANCE_MS] past the end) → clamped to `totalDurationMs`; grossly out of range → link
 * stripped to plain text and not cited.
 *
 * Photos: only anchors in `validPhotoAnchors` (`type == PHOTO`) survive, normalized to
 * `![照片#N](audframe://photo/{anchorId})` with a precise [NoteCitation] (`offsetMs`, `anchorId`).
 */
object AnchorCitationValidator {

    /** Timestamps at most this far past `totalDurationMs` are auto-corrected instead of dropped. */
    const val CLAMP_TOLERANCE_MS: Long = 15_000L

    private const val ESCAPE = "\u0001"
    private const val PHOTO_LINK_LABEL_PREFIX = "照片#"

    private val SEEK_LINK = Regex("""\[([^\]\n]+)\]\(audframe://seek\?ms=(\d+)\)""")
    private val PHOTO_LINK = Regex("""!\[([^\]\n]*)\]\(audframe://photo/([^)\s]+)\)""")
    private val BARE_TIMESTAMP = Regex("""\[\s*(\d{1,3}:\d{2}(?::\d{2})?)\s*\]""")
    private val PHOTO_REF = Regex("""\[PHOTO#\s*([A-Za-z0-9_-]+)\s*\]""")
    private val RESIDUAL_PHOTO_REF = Regex("""\[PHOTO#[^\]\n]*\]""")
    private val MULTI_HORIZONTAL_SPACE = Regex("""[ \t]{2,}""")

    fun validate(markdown: String, validPhotoAnchors: List<MediaAnchor>, totalDurationMs: Long): ValidatedSummary {
        val duration = totalDurationMs.coerceAtLeast(0L)
        val photos = validPhotoAnchors.filter { it.type == AnchorType.PHOTO }.sortedWith(compareBy({ it.offsetMs }, { it.id }))
        val ordinalById = HashMap<String, Int>()
        photos.forEachIndexed { index, anchor -> ordinalById.putIfAbsent(anchor.id, index + 1) }
        val photoById = photos.associateBy { it.id }

        // Citations are de-duplicated and finally ordered by first appearance in the text.
        val citations = ArrayList<Pair<Int, NoteCitation>>()
        val seen = HashSet<String>()
        val protected = ArrayList<String>()

        fun protect(text: String): String {
            protected += text
            return "$ESCAPE${protected.size - 1}$ESCAPE"
        }

        fun cite(position: Int, offsetMs: Long, anchorId: String?, label: String) {
            val key = if (anchorId != null) "photo:$anchorId" else "seek:$offsetMs"
            if (seen.add(key)) citations += position to NoteCitation(offsetMs = offsetMs, anchorId = anchorId, label = label)
        }

        /** Resolves a timestamp against the real duration; `null` means hallucinated. */
        fun resolveTimestamp(ms: Long): Long? = when {
            ms <= duration -> ms
            ms <= duration + CLAMP_TOLERANCE_MS -> duration
            else -> null
        }

        /** Keeps the LLM's own label style (`MM:SS` vs `H:MM:SS`) when it is still accurate. */
        fun renderSeek(ms: Long, originalLabel: String): String {
            val parsed = parseTimestamp(originalLabel)
            val label = if (parsed == ms) originalLabel else AdaptiveSummaryPlanner.formatTimestamp(ms)
            return "[$label](audframe://seek?ms=$ms)"
        }

        fun renderPhoto(anchorId: String): String {
            val ordinal = ordinalById.getValue(anchorId)
            return "![${PHOTO_LINK_LABEL_PREFIX}$ordinal](audframe://photo/$anchorId)"
        }

        // Positions are taken on the evolving text; because placeholders have a fixed, short shape and
        // replacements never grow the text beyond the original link length, relative order is stable.
        // 1) Existing seek links: the label is the source of truth when it parses; the numeric ms is
        //    normalized from it so a mismatch between the two can never seek to a wrong position.
        var text = SEEK_LINK.replace(markdown) { match ->
            val label = match.groupValues[1].trim()
            val parsed = parseTimestamp(label)
            val ms = parsed ?: match.groupValues[2].toLongOrNull() ?: return@replace match.value
            val target = resolveTimestamp(ms) ?: return@replace protect("[$label]")
            cite(match.range.first, target, null, AdaptiveSummaryPlanner.formatTimestamp(target))
            protect(renderSeek(target, label))
        }

        // 2) Existing photo links: keep only real PHOTO anchors.
        text = PHOTO_LINK.replace(text) { match ->
            val anchorId = match.groupValues[2]
            val anchor = photoById[anchorId] ?: return@replace protect(match.groupValues[1])
            cite(match.range.first, anchor.offsetMs, anchor.id, "$PHOTO_LINK_LABEL_PREFIX${ordinalById.getValue(anchor.id)}")
            protect(renderPhoto(anchor.id))
        }

        // 3) Bare timestamps → clickable seek links (label kept in its original `MM:SS` / `H:MM:SS` form).
        text = BARE_TIMESTAMP.replace(text) { match ->
            val label = match.groupValues[1]
            val ms = parseTimestamp(label) ?: return@replace match.value
            val target = resolveTimestamp(ms) ?: return@replace match.value
            cite(match.range.first, target, null, AdaptiveSummaryPlanner.formatTimestamp(target))
            protect(renderSeek(target, label))
        }

        // 4) `[PHOTO#id]` / `[PHOTO#N]` → normalized photo link; unknown → stripped.
        var strippedPhotoRef = false
        text = PHOTO_REF.replace(text) { match ->
            val ref = match.groupValues[1]
            val anchor = photoById[ref] ?: ref.toIntOrNull()?.let { ordinal -> photos.getOrNull(ordinal - 1) }
            if (anchor == null) {
                strippedPhotoRef = true
                return@replace ""
            }
            cite(match.range.first, anchor.offsetMs, anchor.id, "$PHOTO_LINK_LABEL_PREFIX${ordinalById.getValue(anchor.id)}")
            protect(renderPhoto(anchor.id))
        }

        // 5) Fallback cleanup: strip any remaining `[PHOTO#...]` placeholder (Chinese labels, ellipsis, etc.).
        if (RESIDUAL_PHOTO_REF.containsMatchIn(text)) {
            strippedPhotoRef = true
            text = RESIDUAL_PHOTO_REF.replace(text, "")
        }

        // Restore protected fragments (loop until stable because placeholders are never re-matched).
        var restored = text
        while (true) {
            val next = Regex("$ESCAPE(\\d+)$ESCAPE").replace(restored) { m -> protected[m.groupValues[1].toInt()] }
            if (next == restored) break
            restored = next
        }
        if (strippedPhotoRef) {
            restored = collapseExtraSpacesPerLine(restored)
        }
        return ValidatedSummary(restored, citations.sortedBy { it.first }.map { it.second })
    }

    private fun collapseExtraSpacesPerLine(markdown: String): String =
        markdown.split('\n').joinToString("\n") { line ->
            val leading = line.takeWhile { it == ' ' || it == '\t' }
            val body = line.drop(leading.length)
            leading + MULTI_HORIZONTAL_SPACE.replace(body, " ").trimEnd()
        }

    /** Parses `MM:SS` or `H:MM:SS` / `HH:MM:SS` into milliseconds; invalid → `null`. */
    internal fun parseTimestamp(raw: String): Long? {
        val parts = raw.split(':')
        if (parts.size !in 2..3) return null
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        // Minutes may exceed 59 (`[60:10]` is a common way to express "1:00:10"); seconds must be valid.
        if (numbers.size >= 2 && numbers.last() !in 0..59) return null
        if (numbers.size == 3 && numbers[1] !in 0..59) return null
        return when (numbers.size) {
            2 -> numbers[0] * 60_000L + numbers[1] * 1_000L
            else -> numbers[0] * 3_600_000L + numbers[1] * 60_000L + numbers[2] * 1_000L
        }
    }
}
