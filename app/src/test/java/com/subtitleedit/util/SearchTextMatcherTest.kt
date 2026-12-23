package com.subtitleedit.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextMatcherTest {
    @Test
    fun contains_isCaseInsensitiveByDefault() {
        assertTrue(SearchTextMatcher.contains("Hello", "hello"))
    }

    @Test
    fun contains_canMatchCase() {
        assertFalse(SearchTextMatcher.contains("Hello", "hello", matchCase = true))
        assertTrue(SearchTextMatcher.contains("Hello", "Hello", matchCase = true))
    }

    @Test
    fun contains_wholeWordRejectsPartOfLatinWord() {
        assertFalse(SearchTextMatcher.contains("scatter", "cat", wholeWord = true))
        assertTrue(SearchTextMatcher.contains("a cat!", "cat", wholeWord = true))
    }

    @Test
    fun contains_wholeWordUsesUnicodeWordCharacters() {
        assertFalse(SearchTextMatcher.contains("そうです", "う", wholeWord = true))
        assertTrue(SearchTextMatcher.contains("「う」", "う", wholeWord = true))
    }

    @Test
    fun findMatchStarts_keepsOverlappingMatches() {
        assertEquals(listOf(0, 1), SearchTextMatcher.findMatchStarts("aaa", "aa"))
    }

    @Test
    fun denseAndUnicodeHitsMatchTheLiteralSearchAtEveryOffset() {
        val content = "😀 aaa AaA a.c 「う」字e\u0301 字 Ħ 䜣 01:00.000 \\E\n".repeat(17)
        for (query in listOf("😀", "a", "aa", "AaA", "字", "う", "a.c", "e\u0301", "\\E", "00", "0", " ", "😀 a", "a\n", "missing")) {
            for (matchCase in listOf(false, true)) for (wholeWord in listOf(false, true)) {
                val reference = requireNotNull(SearchTextMatcher.literalRegex(query, matchCase, wholeWord))
                val expected = content.indices.filter { reference.find(content, it)?.range?.first == it }
                val actual = SearchTextMatcher.findMatchStarts(content, query, matchCase, wholeWord)
                assertEquals("$query case=$matchCase word=$wholeWord", expected, actual)
            }
        }
    }

    @Test
    fun caseInsensitiveOverlapsAndWordBoundariesArePreserved() {
        assertEquals(listOf(0, 1, 2), SearchTextMatcher.findMatchStarts("aaAA", "aA"))
        assertEquals(listOf(1, 2, 3), SearchTextMatcher.findMatchStarts("a!!!a", "!"))
        assertEquals(listOf(1, 2), SearchTextMatcher.findMatchStarts("a!!!a", "!!"))
        assertEquals(listOf(2), SearchTextMatcher.findMatchStarts("a!!!a", "!", wholeWord = true))
        assertEquals(emptyList<Int>(), SearchTextMatcher.findMatchStarts("", "x"))
        assertEquals(emptyList<Int>(), SearchTextMatcher.findMatchStarts("x", ""))
    }

    @Test
    fun queryRegexCharactersAreLiteral() {
        assertEquals(listOf(0), SearchTextMatcher.findMatchStarts("a.c abc", "a.c"))
    }
}
