package com.audframe.core.ai.asr

/**
 * Removes Whisper's well-known silence-hallucination boilerplate (subtitle credits, subscribe /
 * "thanks for watching" templates, Amara credits, Chinese subtitle credits) and compresses a phrase
 * that is repeated >= 4 times consecutively into a single occurrence.
 */
object WhisperHallucinationFilter {

    private const val REPEAT_THRESHOLD = 4

    /** Embedded credit fragments removed wherever they appear inside a line. */
    private val EMBEDDED_PATTERNS = listOf(
        Regex("""(?i)subtitles?\s+by\s+the\s+amara\.org\s+community\.?"""),
        Regex("""(?i)subs?\s+by\s+amara\.org\.?"""),
        Regex("""(?i)字幕由\s*amara\.org\s*社区提供\.?"""),
    )

    /** Whole-line templates removed only when the entire (trimmed) line matches. */
    private val WHOLE_LINE_PATTERNS = listOf(
        Regex("""(?i)^\s*(please\s+)?subscribe(\s+(and|&)\s+.*)?\s*[!！.。]*\s*$"""),
        Regex("""(?i)^\s*thanks?\s+(you\s+)?for\s+watching\s*[!！.。]*\s*$"""),
        Regex("""(?i)^\s*thank\s+you\s*[!！.。]*\s*$"""),
        Regex("""(?i)^\s*see\s+you\s+in\s+the\s+next\s+video\s*[!！.。]*\s*$"""),
        Regex("""^\s*谢谢观看\s*[!！.。]*\s*$"""),
        Regex("""^\s*感谢观看\s*[!！.。]*\s*$"""),
        Regex("""^\s*请订阅我的频道\s*[!！.。]*\s*$"""),
        Regex("""^\s*订阅我的频道\s*[!！.。]*\s*$"""),
        Regex("""^\s*字幕由.*?提供\s*[!！.。]*\s*$"""),
    )

    fun clean(text: String): String {
        if (text.isEmpty()) return ""
        if (WHOLE_LINE_PATTERNS.any { it.matches(text) }) return ""
        var result = text
        EMBEDDED_PATTERNS.forEach { pattern -> result = pattern.replace(result, "") }
        result = result.replace(Regex("""[ \t]{2,}"""), " ").trim()
        result = collapseRepeats(result)
        return result
    }

    /** Applies [clean] to every segment and drops the ones that become blank. */
    fun filterSegments(items: List<String>): List<String> = items.map(::clean).filter(String::isNotEmpty)

    /**
     * Collapses any run of >= [REPEAT_THRESHOLD] identical adjacent whitespace-separated tokens
     * into a single occurrence. Runs shorter than the threshold are preserved verbatim.
     */
    internal fun collapseRepeats(text: String): String {
        val tokens = text.split(' ').filter(String::isNotEmpty)
        if (tokens.size < REPEAT_THRESHOLD) return tokens.joinToString(" ")
        val out = ArrayList<String>(tokens.size)
        var index = 0
        while (index < tokens.size) {
            var runEnd = index
            while (runEnd < tokens.size && tokens[runEnd] == tokens[index]) runEnd++
            val runLength = runEnd - index
            repeat(if (runLength >= REPEAT_THRESHOLD) 1 else runLength) { out += tokens[index] }
            index = runEnd
        }
        return out.joinToString(" ")
    }
}
