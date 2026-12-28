package com.subtitleedit.translation

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTranslationTextChunkerTest {
    private val limit = PageTranslationTextChunker.MAX_CODE_POINTS

    @Test fun prefersALineBreakOverALaterSentenceBoundary() {
        val line = "text ".repeat(76) + "This paragraph ends before the line break, close to the natural split.\r\n"
        val text = line + "This sentence ends. Another sentence extends well beyond the split."
        val chunks = split(text)

        assertEquals(line, chunks.first())
        assertPreserved(text, chunks)
    }

    @Test fun prefersSentenceThenWordBoundaries() {
        val sentence = "text ".repeat(76) + "This is the first complete sentence and has enough text to be a chunk. "
        val sentenceText = sentence + "Another sentence that continues for a long time before it comes to a close."
        val sentenceChunks = split(sentenceText)
        assertEquals(sentence, sentenceChunks.first())
        assertPreserved(sentenceText, sentenceChunks)

        val words = "word ".repeat(210)
        val wordChunks = split(words)
        assertEquals("word ".repeat(limit / 5), wordChunks.first())
        assertPreserved(words, wordChunks)
    }

    @Test fun limitsUnicodeAndNeverSplitsSurrogatePairsOrCrLf() {
        val text = "A".repeat(limit - 1) + "\r\n" + "🎉𠮷".repeat(215) + " ".repeat(210) + "？".repeat(211)
        val chunks = PageTranslationTextChunker.split(text, Locale.JAPANESE).map { it.text }

        assertEquals("A".repeat(limit - 1), chunks.first())
        assertTrue(chunks[1].startsWith("\r\n"))
        assertPreserved(text, chunks)
    }

    @Test fun keepsShortTextTogether() {
        val text = "第一句。 第二句。\r\n"
        assertEquals(listOf(text), split(text))
        assertTrue(split("").isEmpty())
    }

    @Test fun keepsEvenShortParagraphsIndependent() {
        val text = "First paragraph\r\n \r\nSecond paragraph\n\nThird paragraph"
        val chunks = split(text)
        assertEquals(listOf("First paragraph\r\n \r\n", "Second paragraph\n\n", "Third paragraph"), chunks)
        assertPreserved(text, chunks)
    }

    private fun split(text: String): List<String> = PageTranslationTextChunker.split(text, Locale.ENGLISH).map { it.text }

    private fun assertPreserved(text: String, chunks: List<String>) {
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.codePointCount(0, it.length) in 1..limit })
        assertFalse(chunks.any { Character.isHighSurrogate(it.last()) || Character.isLowSurrogate(it.first()) })
        assertFalse(chunks.zipWithNext().any { (first, second) -> first.endsWith('\r') && second.startsWith('\n') })
    }
}
