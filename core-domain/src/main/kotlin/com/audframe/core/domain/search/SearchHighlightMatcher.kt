package com.audframe.core.domain.search

/** Locates every non-overlapping, case-insensitive query occurrence for search-result highlighting. */
object SearchHighlightMatcher {
    fun findHighlightRanges(text: String, query: String): List<IntRange> {
        val needle = query.trim()
        if (needle.isEmpty() || text.isEmpty()) return emptyList()
        val ranges = mutableListOf<IntRange>()
        var fromIndex = 0
        while (fromIndex <= text.length - needle.length) {
            val start = text.indexOf(needle, startIndex = fromIndex, ignoreCase = true)
            if (start < 0) break
            ranges += start until start + needle.length
            fromIndex = start + needle.length
        }
        return ranges
    }
}
