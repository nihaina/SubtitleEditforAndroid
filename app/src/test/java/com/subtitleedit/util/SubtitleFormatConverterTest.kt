package com.subtitleedit.util

import com.subtitleedit.util.SubtitleConversionOptions.Operation
import com.subtitleedit.util.SubtitleFormattingTagOps.Kind
import com.subtitleedit.util.SubtitleParser.SubtitleFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleFormatConverterTest {
    @Test
    fun backwardOffsetPreservesNegativeSrtTimeCodesAndDurations() {
        val content = "1\n00:00:00,500 --> 00:00:01,000\nBefore zero\n\n" +
            "2\n00:00:01,250 --> 00:00:03,000\nCrosses zero"
        val source = SubtitleFormatConverter.Source("input.srt", content, SubtitleFormat.SRT)
        val options = SubtitleConversionOptions(
            enabled = setOf(Operation.OFFSET),
            offsetMs = 1_500L,
            offsetForward = false
        )

        val output = SubtitleFormatConverter.convert(source, SubtitleFormat.SRT, options)

        assertTrue("-00:00:01,000 --> -00:00:00,500\nBefore zero" in output)
        assertTrue("-00:00:00,250 --> 00:00:01,500\nCrosses zero" in output)
    }

    @Test
    fun batchOptionsDeleteBeforeRemovingFormattingAndShiftBothBoundaries() {
        val source = SubtitleFormatConverter.Source(
            "input.srt",
            "1\n00:00:01,000 --> 00:00:02,000\nHeader\n\n" +
                "2\n00:00:02,000 --> 00:00:03,000\n<i>Drop</i>\n\n" +
                "3\n00:00:03,000 --> 00:00:04,000\n<b>Keep</b>\nthis\n\n" +
                "4\n00:00:04,000 --> 00:00:05,000\nFooter",
            SubtitleFormat.SRT
        )
        val options = SubtitleConversionOptions(
            enabled = setOf(Operation.OFFSET, Operation.UNBREAK_LINES, Operation.REMOVE_FORMATTING, Operation.DELETE_LINES),
            deleteLast = 1,
            deleteContaining = "<i>Drop",
            formattingToRemove = setOf(Kind.ALL),
            offsetMs = 250L,
            offsetForward = false
        )
        val updated = SubtitleParser.parseSRT(SubtitleFormatConverter.convert(source, SubtitleFormat.SRT, options)).single()

        assertEquals(1, updated.index)
        assertEquals("Keep this", updated.text)
        assertEquals(2_750L, updated.startTime)
        assertEquals(3_750L, updated.endTime)
    }

    @Test
    fun sameTextMergesIncrementalCaptionsAndRespectsTheGapLimit() {
        val source = SubtitleFormatConverter.Source(
            "input.srt",
            "1\n00:00:01,000 --> 00:00:02,000\n<i>Hello</i>\n\n" +
                "2\n00:00:02,250 --> 00:00:03,000\nhello world\n\n" +
                "3\n00:00:03,251 --> 00:00:04,000\nhello world",
            SubtitleFormat.SRT
        )
        val options = SubtitleConversionOptions(enabled = setOf(Operation.MERGE_SAME_TEXT))
        val output = SubtitleParser.parseSRT(SubtitleFormatConverter.convert(source, SubtitleFormat.SRT, options))

        assertEquals(listOf("hello world", "hello world"), output.map { it.text })
        assertEquals(listOf(1_000L, 3_251L), output.map { it.startTime })
        assertEquals(listOf(3_000L, 4_000L), output.map { it.endTime })
    }

    @Test
    fun sameTimeMergesThreeCuesAndChecksBothBoundaries() {
        val source = SubtitleFormatConverter.Source(
            "input.srt",
            "1\n00:00:01,000 --> 00:00:02,000\nFirst\n\n" +
                "2\n00:00:01,250 --> 00:00:02,250\nSecond\n\n" +
                "3\n00:00:01,500 --> 00:00:02,500\nThird\n\n" +
                "4\n00:00:01,500 --> 00:00:03,100\nKeep separate",
            SubtitleFormat.SRT
        )
        val options = SubtitleConversionOptions(enabled = setOf(Operation.MERGE_SAME_TIMES), makeDialogue = true)
        val output = SubtitleParser.parseSRT(SubtitleFormatConverter.convert(source, SubtitleFormat.SRT, options))

        assertEquals(listOf("- First\n- Second\n- Third", "Keep separate"), output.map { it.text })
        assertEquals(listOf(2_500L, 3_100L), output.map { it.endTime })
    }

    @Test
    fun sentenceOnlyUnbreakLeavesDialogueAndSeparateSentences() {
        val source = SubtitleFormatConverter.Source(
            "input.srt",
            "1\n00:00:01,000 --> 00:00:02,000\n<i>One short</i>\n<i>sentence.</i>\n\n" +
                "2\n00:00:02,000 --> 00:00:03,000\n- Hi.\n- Bye.\n\n" +
                "3\n00:00:03,000 --> 00:00:04,000\nYes!\nReally.",
            SubtitleFormat.SRT
        )
        val options = SubtitleConversionOptions(
            enabled = setOf(Operation.UNBREAK_LINES),
            unbreakShortSentencesOnly = true
        )
        val output = SubtitleParser.parseSRT(SubtitleFormatConverter.convert(source, SubtitleFormat.SRT, options))
        assertEquals(listOf("<i>One short sentence.</i>", "- Hi.\n- Bye.", "Yes!\nReally."), output.map { it.text })
    }

    @Test
    fun sameTimeAutoBreakJoinsShortTextOnlyWhenEnabled() {
        val source = SubtitleFormatConverter.Source(
            "input.srt",
            "1\n00:00:01,000 --> 00:00:02,000\nHello\n\n" +
                "2\n00:00:01,000 --> 00:00:02,000\nworld",
            SubtitleFormat.SRT
        )
        val options = SubtitleConversionOptions(enabled = setOf(Operation.MERGE_SAME_TIMES))
        val joined = SubtitleFormatConverter.convert(source, SubtitleFormat.SRT, options)
        val separate = SubtitleFormatConverter.convert(source, SubtitleFormat.SRT, options.copy(autoBreak = false))

        assertEquals("Hello world", SubtitleParser.parseSRT(joined).single().text)
        assertEquals("Hello\nworld", SubtitleParser.parseSRT(separate).single().text)
    }

    @Test
    fun selectiveFormattingRemovalAlsoClearsNativeVttAlignment() {
        val source = SubtitleFormatConverter.Source(
            "input.vtt",
            "WEBVTT\n\n00:00:01.000 --> 00:00:02.000 align:start position:10% size:80%\n<i><b>Hello</b></i>",
            SubtitleFormat.VTT
        )
        val options = SubtitleConversionOptions(
            enabled = setOf(Operation.REMOVE_FORMATTING),
            formattingToRemove = setOf(Kind.ITALIC, Kind.ALIGNMENT)
        )
        val output = SubtitleFormatConverter.convert(source, SubtitleFormat.VTT, options)
        val entry = SubtitleParser.parseVTT(output).single()

        assertEquals("size:80%", entry.cueSettings)
        assertEquals("<b>Hello</b>", entry.text)
    }

    @Test
    fun sourceFileNameFilterAcceptsSupportedSubtitleAndTextExtensions() {
        assertTrue(SubtitleFormatConverter.isSupportedSourceFileName("captions.SRT"))
        assertTrue(SubtitleFormatConverter.isSupportedSourceFileName("captions.lrc"))
        assertTrue(SubtitleFormatConverter.isSupportedSourceFileName("transcript.txt"))
        assertTrue(SubtitleFormatConverter.isSupportedSourceFileName("captions.vtt"))
    }

    @Test
    fun sourceFileNameFilterRejectsUnsupportedOrMissingExtensions() {
        assertFalse(SubtitleFormatConverter.isSupportedSourceFileName("captions.ass"))
        assertFalse(SubtitleFormatConverter.isSupportedSourceFileName("notes.md"))
        assertFalse(SubtitleFormatConverter.isSupportedSourceFileName("captions"))
    }
}
