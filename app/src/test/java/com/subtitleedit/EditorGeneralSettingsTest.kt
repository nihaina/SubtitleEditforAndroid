package com.subtitleedit

import com.subtitleedit.editor.editorSaveFileName
import com.subtitleedit.usecase.LoadSubtitleDocumentUseCase
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleParser.SubtitleFormat
import com.subtitleedit.util.SubtitleSourceSynchronizer
import com.subtitleedit.util.settings.SaveAsName
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class EditorGeneralSettingsTest {
    private val loader = LoadSubtitleDocumentUseCase()

    @Test fun saveAsUsesTheChosenStemAndCurrentFormat() {
        val now = LocalDateTime.of(2026, 1, 2, 3, 4, 5)
        fun name(choice: SaveAsName, video: String? = "episode.mkv") =
            editorSaveFileName(choice, "episode.ja.srt", video, SubtitleFormat.VTT, now)
        assertEquals("episode.ja.vtt", name(SaveAsName.SUBTITLE))
        assertEquals("episode.vtt", name(SaveAsName.VIDEO))
        assertEquals("20260102_030405.vtt", name(SaveAsName.TIME))
        assertEquals("episode.ja.vtt", name(SaveAsName.VIDEO, null))
    }

    @Test fun openingBlankSrtOrVttCuesKeepsListAndSourceInSync() {
        val srt = "1\r\n00:00:00,000 --> 00:00:01,000\r\n  \r\n\r\n" +
            "2\r\n00:00:02,000 --> 00:00:03,000\r\ntext\r\n\r\n3\r\n00:00:04,000 --> 00:00:05,000\r\n"
        val vtt = "WEBVTT\n\nempty\n00:00:00.000 --> 00:00:01.000\n\nkept\n00:00:02.000 --> 00:00:03.000\ntext\n"
        for ((name, content) in listOf("caption.srt" to srt, "caption.vtt" to vtt)) {
            val raw = loader.open(content, name, removeBlanks = false)
            assertSame(content, raw.content)
            assertTrue(raw.document.entries.first().text.isBlank())
            val clean = loader.open(content, name, removeBlanks = true)
            assertEquals("text", clean.document.entries.single().text)
            assertEquals(1, clean.document.entries.single().index)
            val reopened = loader.open(clean.content, name, removeBlanks = false)
            assertEquals("text", reopened.document.entries.single().text)
            if (name.endsWith("vtt")) assertEquals("kept", reopened.document.entries.single().cueIdentifier)
        }
    }

    @Test fun blankLrcRowsCanBeEditedWithoutChangingOrdinaryParserOrDuplicatingFinalMarkers() {
        val lyrics = "[ar:A]\n[00:00.00]\n[00:01.00]A\n[00:03.00]\n[00:05.00]B\n[00:07.00]\n"
        val hidden = loader.open(lyrics, "sample.lrc", true).document
        assertEquals(listOf("A", "B"), hidden.entries.map { it.text })
        assertEquals(3000L, hidden.entries.first().endTime)
        val doc = loader.open(lyrics, "sample.lrc", false).document
        assertEquals(listOf("", "A", "", "B", ""), doc.entries.map { it.text })
        assertEquals(lyrics, SubtitleParser.serialize(doc))
        val changed = doc.entries.toMutableList().apply { set(2, get(2).copy(text = "new")) }
        val edited = SubtitleSourceSynchronizer.apply(lyrics, SubtitleFormat.LRC, doc.entries, changed)
        assertEquals(lyrics.replace("[00:03.00]", "[00:03.00]new"), edited)
        assertEquals(2, SubtitleParser.parseLRC(lyrics).size)
        assertEquals(1, loader.open("[00:01.00]\n", "blank.lrc", false).document.entries.size)
    }
}
