package com.audframe.core.domain.search

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class SearchHighlightMatcherTest {
    @ParameterizedTest
    @ValueSource(strings = ["", " ", "\t\n"])
    fun `blank query is safe`(blank: String) = assertEquals(emptyList<IntRange>(), SearchHighlightMatcher.findHighlightRanges("微积分", blank))

    @Test
    fun `matches one and two Chinese characters and all repeats`() {
        assertEquals(listOf(1..1, 4..4), SearchHighlightMatcher.findHighlightRanges("导数与导数", "数"))
        assertEquals(listOf(2..3, 7..8), SearchHighlightMatcher.findHighlightRanges("高数错题，再看错题", "错题"))
    }

    @Test
    fun `matches three Chinese characters and case insensitive English`() {
        assertEquals(listOf(2..4), SearchHighlightMatcher.findHighlightRanges("讲解微积分基础", "微积分"))
        assertEquals(listOf(0..5, 17..22), SearchHighlightMatcher.findHighlightRanges("Taylor and LaTeX taylor", "taylor"))
    }

    @Test
    fun `returns non overlapping ordered ranges and ignores absent queries`() {
        assertEquals(listOf(0..1, 2..3), SearchHighlightMatcher.findHighlightRanges("aaaa", "aa"))
        assertEquals(emptyList<IntRange>(), SearchHighlightMatcher.findHighlightRanges("课堂", "不存在"))
    }
}
