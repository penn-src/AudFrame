package com.audframe.core.domain.markdown

/**
 * Structured representation of a `NoteDocument.markdownBody`. Pure Kotlin, no Android dependency.
 *
 * The grammar is deliberately a strict subset of the contract produced by
 * [com.audframe.core.domain.pipeline.AnchorCitationValidator]:
 *  - `#` / `##` / `###` headings
 *  - `- ` / `* ` unordered (with indent levels and `[ ]` / `[x]` task checkboxes) and `1. ` / `1) ` ordered bullets
 *  - `>` blockquotes, `---` / `***` / `___` dividers, and GFM pipe tables
 *  - `**bold**`, `` `inline code` ``
 *  - `$$...$$` block math, `$...$` inline math
 *  - `[MM:SS](audframe://seek?ms=...)` timestamp capsules, plus bare `[MM:SS]`
 *  - `![label](audframe://photo/{anchorId})` photo cards
 *  - `[label](audframe://photo/{anchorId})` inline photo chips
 */
sealed interface NoteBlock {
    data class Heading(val level: Int, val spans: List<InlineSpan>) : NoteBlock
    data class Paragraph(val spans: List<InlineSpan>) : NoteBlock
    data class BulletItem(
        val orderedIndex: Int?,
        val spans: List<InlineSpan>,
        val indentLevel: Int = 0,
        val checked: Boolean? = null,
    ) : NoteBlock
    data class Quote(val spans: List<InlineSpan>) : NoteBlock
    data class Table(
        val headers: List<List<InlineSpan>>,
        val rows: List<List<List<InlineSpan>>>,
    ) : NoteBlock
    data object Divider : NoteBlock
    data class MathBlock(val rawLatex: String, val displayText: String) : NoteBlock
    data class PhotoCard(val anchorId: String, val label: String) : NoteBlock
}

sealed interface InlineSpan {
    data class Text(val value: String) : InlineSpan
    data class Bold(val value: String) : InlineSpan
    data class InlineCode(val value: String) : InlineSpan
    data class InlineMath(val rawLatex: String, val displayText: String) : InlineSpan
    data class TimestampCapsule(val label: String, val offsetMs: Long) : InlineSpan
    data class PhotoChip(val label: String, val anchorId: String) : InlineSpan
}

object NoteMarkdownParser {

    private const val PHOTO_SCHEME_PREFIX = "audframe://photo/"
    private const val SEEK_SCHEME_PREFIX = "audframe://seek?ms="

    private val BLOCK_MATH = Regex("""\$\$([\s\S]+?)\$\$""")
    private val BOLD_NESTED_ANCHOR_TOKEN = Regex(
        """(!\[([^\]\n]*)\]\(audframe://photo/([^)\s]+)\))""" +
            """|(\[([^\]\n]*)\]\(audframe://photo/([^)\s]+)\))""" +
            """|(\[([^\]\n]*)\]\(audframe://seek\?ms=(\d+)\))""" +
            """|(\[\s*(\d{1,3}:\d{2}(?::\d{2})?)\s*\])""",
    )
    private val INLINE_TOKEN = Regex(
        """(!\[([^\]\n]*)\]\(audframe://photo/([^)\s]+)\))""" +
            """|(\[([^\]\n]*)\]\(audframe://photo/([^)\s]+)\))""" +
            """|(\[([^\]\n]*)\]\(audframe://seek\?ms=(\d+)\))""" +
            """|(\*\*([^*\n]+?)\*\*)""" +
            """|(`([^`\n]+?)`)""" +
            """|(\$([^\s$][^$\n]*?[^\s$]|[^\s$])\$(?!\d))""" +
            """|(\[\s*(\d{1,3}:\d{2}(?::\d{2})?)\s*\])""",
    )

    fun parse(markdown: String): List<NoteBlock> {
        if (markdown.isBlank()) return emptyList()
        val blocks = ArrayList<NoteBlock>()

        // 1) Lift every `$$...$$` block out so its body is never parsed as Markdown.
        var text = markdown
        val mathBlocks = ArrayList<NoteBlock.MathBlock>()
        BLOCK_MATH.replace(markdown) { match ->
            val raw = match.groupValues[1].trim()
            val placeholder = "$MATH_PLACEHOLDER_PREFIX${mathBlocks.size}$MATH_PLACEHOLDER_PREFIX"
            mathBlocks += NoteBlock.MathBlock(raw, LatexDisplayFormatter.format(raw))
            "\n$placeholder\n"
        }.let { text = it }

        val lines = text.lines()
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || isMathPlaceholder(trimmed)) {
                if (isMathPlaceholder(trimmed)) {
                    placeholderIndex(trimmed)?.let { index -> mathBlocks.getOrNull(index)?.let(blocks::add) }
                }
                index++
                continue
            }

            val heading = parseHeading(trimmed)
            if (heading != null) {
                blocks += heading
                index++
                continue
            }

            if (isDivider(trimmed)) {
                blocks += NoteBlock.Divider
                index++
                continue
            }

            if (isQuoteLine(trimmed)) {
                val quoteLines = ArrayList<String>()
                var cursor = index
                while (cursor < lines.size) {
                    val candidate = lines[cursor].trim()
                    if (!isQuoteLine(candidate)) break
                    val stripped = stripQuotePrefix(candidate)
                    if (stripped.isNotEmpty()) quoteLines += stripped
                    cursor++
                }
                if (quoteLines.isNotEmpty()) {
                    blocks += NoteBlock.Quote(parseInline(quoteLines.joinToString("\n")))
                }
                index = cursor
                continue
            }

            val parsedTable = parseTable(lines, index)
            if (parsedTable != null) {
                blocks += parsedTable.first
                index = parsedTable.second
                continue
            }

            val bullet = parseBullet(line)
            if (bullet != null) {
                blocks += bullet
                index++
                continue
            }

            val photoCard = parsePhotoCard(trimmed)
            if (photoCard != null) {
                blocks += photoCard
                index++
                continue
            }

            // Paragraph: consume consecutive non-blank, non-special lines.
            val paragraph = StringBuilder()
            val paragraphEnd: Int
            var cursor = index
            while (cursor < lines.size) {
                val rawCandidate = lines[cursor]
                val candidate = rawCandidate.trim()
                if (candidate.isEmpty() || isMathPlaceholder(candidate) ||
                    parseHeading(candidate) != null || isDivider(candidate) ||
                    isQuoteLine(candidate) || isTableStart(lines, cursor) ||
                    parseBullet(rawCandidate) != null || parsePhotoCard(candidate) != null
                ) {
                    break
                }
                if (paragraph.isNotEmpty()) paragraph.append(' ')
                paragraph.append(candidate)
                cursor++
            }
            paragraphEnd = cursor
            blocks += NoteBlock.Paragraph(parseInline(paragraph.toString()))
            index = paragraphEnd
        }
        return blocks
    }

    // ------------------------------------------------------------------ line classifiers

    private fun isMathPlaceholder(line: String): Boolean =
        line.startsWith(MATH_PLACEHOLDER_PREFIX) && line.endsWith(MATH_PLACEHOLDER_PREFIX) && placeholderIndex(line) != null

    private fun placeholderIndex(line: String): Int? =
        line.removePrefix(MATH_PLACEHOLDER_PREFIX).removeSuffix(MATH_PLACEHOLDER_PREFIX).toIntOrNull()

    private fun parseHeading(line: String): NoteBlock.Heading? {
        if (!line.startsWith('#')) return null
        val level = line.takeWhile { it == '#' }.count()
        if (level !in 1..6) return null
        val content = line.drop(level).trimStart()
        if (content.isEmpty()) return null
        return NoteBlock.Heading(level.coerceAtMost(3), parseInline(content))
    }

    private fun isDivider(line: String): Boolean = DIVIDER_LINE.matches(line)

    private fun isQuoteLine(line: String): Boolean = line.startsWith('>')

    private fun stripQuotePrefix(line: String): String =
        line.dropWhile { it == '>' }.trimStart()

    private fun isTableStart(lines: List<String>, index: Int): Boolean {
        if (index + 1 >= lines.size) return false
        val header = lines[index].trim()
        val separator = lines[index + 1].trim()
        if (!header.contains('|') || !separator.contains('|')) return false
        val headerCells = splitTableRow(header)
        val separatorCells = splitTableRow(separator)
        if (headerCells.isEmpty() || separatorCells.isEmpty()) return false
        if (headerCells.size == 1 && (!header.startsWith('|') || !header.endsWith('|'))) return false
        return separatorCells.all { TABLE_SEPARATOR_CELL.matches(it) }
    }

    private fun parseTable(lines: List<String>, startIndex: Int): Pair<NoteBlock.Table, Int>? {
        if (!isTableStart(lines, startIndex)) return null
        val headerCells = splitTableRow(lines[startIndex].trim())
        val columnCount = headerCells.size
        val headers = headerCells.map(::parseInline)
        val rows = ArrayList<List<List<InlineSpan>>>()
        var cursor = startIndex + 2
        while (cursor < lines.size) {
            val rawCandidate = lines[cursor]
            val candidate = rawCandidate.trim()
            if (candidate.isEmpty() || !candidate.contains('|') ||
                isMathPlaceholder(candidate) || parseHeading(candidate) != null ||
                isDivider(candidate) || isQuoteLine(candidate) || parsePhotoCard(candidate) != null
            ) {
                break
            }
            val rawCells = splitTableRow(candidate)
            val normalizedCells = List(columnCount) { col ->
                rawCells.getOrNull(col)?.let(::parseInline) ?: emptyList()
            }
            rows += normalizedCells
            cursor++
        }
        return NoteBlock.Table(headers = headers, rows = rows) to cursor
    }

    private fun splitTableRow(line: String): List<String> {
        var trimmed = line.trim()
        if (trimmed.startsWith('|')) trimmed = trimmed.drop(1)
        if (trimmed.endsWith('|') && !trimmed.endsWith("""\|""")) trimmed = trimmed.dropLast(1)
        val cells = ArrayList<String>()
        val current = StringBuilder()
        var i = 0
        while (i < trimmed.length) {
            val ch = trimmed[i]
            if (ch == '\\' && i + 1 < trimmed.length && trimmed[i + 1] == '|') {
                current.append('|')
                i += 2
            } else if (ch == '|') {
                cells += current.toString().trim()
                current.setLength(0)
                i++
            } else {
                current.append(ch)
                i++
            }
        }
        cells += current.toString().trim()
        return cells
    }

    private fun parseBullet(rawLine: String): NoteBlock.BulletItem? {
        val leadingWhitespace = rawLine.takeWhile { it == ' ' || it == '\t' }
        var indentUnits = 0
        for (ch in leadingWhitespace) {
            indentUnits += if (ch == '\t') 2 else 1
        }
        val indentLevel = (indentUnits / 2).coerceIn(0, 2)
        val line = rawLine.drop(leadingWhitespace.length).trimEnd()
        val unordered = UNORDERED_BULLET.matchAt(line, 0)
        if (unordered != null) {
            var content = line.drop(unordered.value.length).trim()
            if (content.isEmpty()) return null
            var checked: Boolean? = null
            val taskMatch = TASK_CHECKBOX_PREFIX.matchAt(content, 0)
            if (taskMatch != null) {
                checked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
                content = content.drop(taskMatch.value.length).trim()
                if (content.isEmpty()) return null
            }
            return NoteBlock.BulletItem(
                orderedIndex = null,
                spans = parseInline(content),
                indentLevel = indentLevel,
                checked = checked,
            )
        }
        val ordered = ORDERED_BULLET.matchAt(line, 0)
        if (ordered != null) {
            val content = line.drop(ordered.value.length).trim()
            if (content.isNotEmpty()) {
                val number = ordered.groupValues[1].toIntOrNull()
                return NoteBlock.BulletItem(
                    orderedIndex = number,
                    spans = parseInline(content),
                    indentLevel = indentLevel,
                )
            }
        }
        return null
    }

    private val DIVIDER_LINE = Regex("""^([-*_])(?:\s*\1){2,}$""")
    private val TABLE_SEPARATOR_CELL = Regex("""^:?-{2,}:?$""")
    private val UNORDERED_BULLET = Regex("""^[-*+]\s+""")
    private val TASK_CHECKBOX_PREFIX = Regex("""^\[([ xX])\]\s+""")
    private val ORDERED_BULLET = Regex("""^(\d{1,4})[.)]\s+""")

    private fun parsePhotoCard(line: String): NoteBlock.PhotoCard? {
        if (!line.startsWith("![")) return null
        val match = PHOTO_CARD_LINE.matchAt(line, 0) ?: return null
        return NoteBlock.PhotoCard(match.groupValues[2], match.groupValues[1])
    }

    private val PHOTO_CARD_LINE = Regex("""^!\[([^\]\n]*)\]\(audframe://photo/([^)\s]+)\)$""")

    // ------------------------------------------------------------------ inline parsing

    internal fun parseInline(text: String): List<InlineSpan> {
        if (text.isEmpty()) return emptyList()
        val spans = ArrayList<InlineSpan>()
        var cursor = 0
        INLINE_TOKEN.findAll(text).forEach { match ->
            if (match.range.first > cursor) spans += InlineSpan.Text(text.substring(cursor, match.range.first))
            val bareTimestampOffset = if (match.groups[16] != null) parseTimestampLabel(match.groupValues[17]) else null
            if (match.groups[16] != null && bareTimestampOffset == null) {
                spans += InlineSpan.Text(match.value)
                cursor = match.range.last + 1
                return@forEach
            }
            when {
                match.groups[1] != null -> spans += InlineSpan.PhotoChip(
                    label = match.groupValues[2],
                    anchorId = match.groupValues[3],
                )
                match.groups[4] != null -> spans += InlineSpan.PhotoChip(
                    label = match.groupValues[5],
                    anchorId = match.groupValues[6],
                )
                match.groups[7] != null -> spans += InlineSpan.TimestampCapsule(
                    label = match.groupValues[8],
                    offsetMs = match.groupValues[9].toLongOrNull() ?: 0L,
                )
                match.groups[10] != null -> spans += parseBoldContent(match.groupValues[11])
                match.groups[12] != null -> spans += InlineSpan.InlineCode(match.groupValues[13])
                match.groups[14] != null -> spans += InlineSpan.InlineMath(
                    rawLatex = match.groupValues[15],
                    displayText = LatexDisplayFormatter.format(match.groupValues[15]),
                )
                else -> spans += InlineSpan.TimestampCapsule(
                    label = match.groupValues[17],
                    offsetMs = bareTimestampOffset ?: 0L,
                )
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) spans += InlineSpan.Text(text.substring(cursor))
        return mergeAdjacentText(spans)
    }

    /**
     * Unwraps any nested seek/photo URI links or valid bare `[MM:SS]` timestamps inside `**...**`
     * into real interactive spans so raw `audframe://` URIs are never surfaced as plain bold text.
     */
    private fun parseBoldContent(content: String): List<InlineSpan> {
        if (content.isEmpty()) return emptyList()
        val spans = ArrayList<InlineSpan>()
        var cursor = 0
        BOLD_NESTED_ANCHOR_TOKEN.findAll(content).forEach { match ->
            val anchorSpan: InlineSpan? = when {
                match.groups[1] != null -> InlineSpan.PhotoChip(
                    label = match.groupValues[2],
                    anchorId = match.groupValues[3],
                )
                match.groups[4] != null -> InlineSpan.PhotoChip(
                    label = match.groupValues[5],
                    anchorId = match.groupValues[6],
                )
                match.groups[7] != null -> InlineSpan.TimestampCapsule(
                    label = match.groupValues[8],
                    offsetMs = match.groupValues[9].toLongOrNull() ?: 0L,
                )
                else -> parseTimestampLabel(match.groupValues[11])?.let { offsetMs ->
                    InlineSpan.TimestampCapsule(
                        label = match.groupValues[11],
                        offsetMs = offsetMs,
                    )
                }
            }
            if (anchorSpan == null) return@forEach
            if (match.range.first > cursor) {
                spans += InlineSpan.Bold(content.substring(cursor, match.range.first))
            }
            spans += anchorSpan
            cursor = match.range.last + 1
        }
        if (cursor < content.length) {
            spans += InlineSpan.Bold(content.substring(cursor))
        }
        return spans
    }

    private fun mergeAdjacentText(spans: List<InlineSpan>): List<InlineSpan> {
        if (spans.size < 2) return spans
        val merged = ArrayList<InlineSpan>(spans.size)
        for (span in spans) {
            val last = merged.lastOrNull()
            if (span is InlineSpan.Text && last is InlineSpan.Text) {
                merged[merged.lastIndex] = last.copy(value = last.value + span.value)
            } else {
                merged += span
            }
        }
        return merged
    }

    /** `MM:SS` / `H:MM:SS` → milliseconds; invalid → `null`. */
    internal fun parseTimestampLabel(raw: String): Long? {
        val parts = raw.split(':')
        if (parts.size !in 2..3) return null
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        if (numbers.last() !in 0..59) return null
        if (numbers.size == 3 && numbers[1] !in 0..59) return null
        return when (numbers.size) {
            2 -> numbers[0] * 60_000L + numbers[1] * 1_000L
            else -> numbers[0] * 3_600_000L + numbers[1] * 60_000L + numbers[2] * 1_000L
        }
    }

    private const val MATH_PLACEHOLDER_PREFIX = "\u0002MATH"
}
