package com.subtitleedit.editor

import com.subtitleedit.editor.EditorFileSessionController.OpenedUriKind
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.CutPasteController
import com.subtitleedit.util.SubtitleFormattingTagOps
import com.subtitleedit.util.SubtitleParser.SubtitleFormat
import com.subtitleedit.util.SubtitleStyleOps
import org.junit.Assert.*
import org.junit.Test

class EditorBusinessControllersTest {
    @Test
    fun previewUsesAdjacentGapsAndAppliesOnlyChosenGroups() {
        val entries = listOf(
            SubtitleEntry(1, 0, 1500, "a", cueIdentifier = "first"),
            SubtitleEntry(2, 500, 900, "b", endTimeModified = true),
            SubtitleEntry(3, 1000, 1200, "c"),
            SubtitleEntry(4, 1301, 1600, "d"),
            SubtitleEntry(5, 1600, 1800, "e"),
            SubtitleEntry(6, 2000, 2200, "f"),
        )
        val groups = EditorMergeController.groups(entries, 100)
        val preview = EditorMergeController.preview(groups)
        assertEquals(listOf(0, 3), preview.map { it.entryPosition })
        assertEquals("a\nb\nc", preview.first().originalText)
        assertEquals("a；b；c", preview.first().translatedText)
        val result = EditorMergeController.apply(groups, listOf(preview.first().copy(translatedText = "edit")))
        assertEquals(listOf("edit", "d", "e", "f"), result.entries.map { it.text })
        val first = result.entries.first()
        assertEquals(0L, first.startTime)
        assertEquals(1500L, first.endTime)
        assertTrue(first.endTimeModified)
        assertEquals("first", first.cueIdentifier)
        assertFalse(entries.any { it.stableId == first.stableId })
        assertEquals(entries.take(3).map { it.stableId }.toSet(), result.replacedIds)
        assertEquals(entries.drop(3), result.entries.drop(1))
        assertNotSame(entries.last(), result.entries.last())
        assertEquals("a", entries.first().text)
    }

    @Test
    fun emptyOrUnselectedPreviewNeverReplacesAnIdentity() {
        assertTrue(EditorMergeController.groups(emptyList(), 0).isEmpty())
        val entries = listOf(SubtitleEntry(text = "one"), SubtitleEntry(text = "two"))
        val result = EditorMergeController.apply(EditorMergeController.groups(entries, 0), emptyList())
        assertEquals(entries, result.entries)
        assertTrue(result.replacedIds.isEmpty())
    }

    @Test
    fun formattingOnlyReadsTargetsAndPreservesBlankRows() {
        val reads = mutableListOf<Int>()
        val entries = object : AbstractList<SubtitleEntry>() {
            override val size = 20000
            override fun get(index: Int): SubtitleEntry {
                reads += index
                return SubtitleEntry(text = if (index == 500) "<b></b>" else "plain")
            }
        }
        val result = EditorFormattingController.removeTags(
            entries, setOf(900, 500, -1, 20000), SubtitleFormattingTagOps.Kind.BOLD
        )
        assertEquals(listOf(500 to ""), result)
        assertEquals(listOf(500, 900), reads)
        val toggled = EditorFormattingController.toggle(entries, setOf(900), SubtitleStyleOps.Style.BOLD)
        assertEquals(listOf(900 to "<b>plain</b>"), toggled)
    }

    @Test
    fun vttPlacementRecognizesExplicitCoordinatesAndRespectsPickerOverride() {
        val entries = listOf(SubtitleEntry(cueSettings = "position:30% line:60%"))
        fun placement(override: Int?) = EditorFormattingController.initialPlacement(
            entries, setOf(0), SubtitleFormat.VTT, override, null, false
        )
        assertTrue(placement(null).coordinateEnabled)
        assertFalse(placement(2).coordinateEnabled)
        assertEquals(2, placement(2).alignment)
    }

    @Test
    fun cutTargetsShiftOnlyAfterCheckingForOverlap() {
        val controller = EditorListOperationsController()
        val cuts = CutPasteController()
        val entries = List(6) { SubtitleEntry(text = "row$it") }
        val cut = controller.cut(entries, listOf(4, 1, 4), cuts)
        assertEquals(listOf("row1", "row4"), cut.texts)
        assertNull(controller.pasteTargets(listOf(0, 4), cuts))
        assertEquals(setOf(1, 4), controller.pendingDeletion(entries, cuts))
        assertEquals(listOf(0, 1, 3), controller.pasteTargets(listOf(0, 2, 5), cuts))
        assertEquals(listOf("row2"), controller.copySingle(entries, 2, cuts, cut = false))
        assertFalse(cuts.hasPendingCut())
    }

    @Test
    fun deletingTheLastRowKeepsAnIndependentPasteAnchor() {
        val controller = EditorListOperationsController()
        val cuts = CutPasteController()
        val entry = SubtitleEntry(startTime = 300, endTime = 500, text = "only")
        val entries = listOf(entry)
        val texts = controller.copySingle(entries, 0, cuts, cut = true)!!
        val anchor = controller.anchor(entries, 0, after = true, cuts = cuts)
        entry.startTime = 100
        val command = controller.pasteCommand(anchor, 0, texts)
        assertEquals(0, command.position)
        assertEquals(300L, command.fallbackEntry?.startTime)
        val insert = controller.insertCommand(emptyList(), anchor, after = true, clipboard = texts)
        assertEquals(0, insert.position)
        assertEquals(1, insert.entries.single().index)
        assertEquals("only", insert.entries.single().text)
    }

    @Test
    fun insertTimingAndOffsetSelectionRespectBoundaries() {
        val controller = EditorListOperationsController()
        val entries = List(4) { SubtitleEntry(startTime = it * 1000L) }
        assertNull(controller.timestampInsert(entries, 999, 1000))
        val insert = controller.timestampInsert(entries, 1100, 1000)!!
        assertEquals(2, insert.position)
        assertEquals(1000L, insert.entries.single().startTime)
        assertEquals(1100L, insert.entries.single().endTime)
        assertEquals(setOf(2), controller.offsetTargets(4, 2) { error("unexpected selection scan") })
        assertEquals(setOf(0, 3), controller.offsetTargets(4, -1) { setOf(0, 3) })
        assertEquals(entries.indices.toSet(), controller.offsetTargets(4, 4) { emptySet() })
        assertNull(controller.expandedSelection(setOf(1, 2, 3)))
        assertEquals(setOf(1, 2, 3), controller.expandedSelection(setOf(3, 1)))
    }

    @Test
    fun uriClassificationAndMp3NamingPreserveProviderFallbacks() {
        with(EditorFileSessionController) {
            assertEquals(OpenedUriKind.AUDIO, classify("sound.bin", "Audio/MPEG"))
            assertEquals(OpenedUriKind.VIDEO, classify("Movie.MP4", null))
            assertEquals(OpenedUriKind.SUBTITLE, classify("unnamed", "application/x-subrip"))
            assertEquals(OpenedUriKind.SUBTITLE, classify("captions.SRT", null))
            assertEquals(OpenedUriKind.UNSUPPORTED, classify("random.bin", null))
            assertTrue(isMp3MimeType(" Audio/X-MP3 ; charset=UTF-8"))
            assertFalse(isMp3MimeType("audio/mp4"))
            assertEquals("a_b.mp3", cacheName("a b.bin", true))
            assertEquals("track.MP3", cacheName("track.MP3", true))
            assertEquals("media.mp3", cacheName("", true))
            assertEquals("__.wav", cacheName("录音.wav", false))
        }
    }
}
