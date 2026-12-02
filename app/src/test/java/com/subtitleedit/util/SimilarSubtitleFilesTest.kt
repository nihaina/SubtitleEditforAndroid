package com.subtitleedit.util

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SimilarSubtitleFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun includesTheFiftyPercentBoundaryAndSortsBySimilarityThenFilename() {
        val media = folder.newFile("AbCd.mp4")
        val boundary = folder.newFile("abXY.SRT")
        val near = folder.newFile("abce.ass")
        val equallyNear = folder.newFile("abcc.srt")
        val exact = folder.newFile("abcd.lrc")
        folder.newFile("aXYZ.srt")
        folder.newFile("abcd.mp3")
        folder.newFolder("abcd.txt")
        folder.newFolder("nested").resolve("abcd.vtt").createNewFile()

        assertEquals(listOf(exact, equallyNear, near, boundary), FileUtils.findSimilarSubtitleFiles(media))
    }

    @Test
    fun includesLanguageSuffixesAndComparesSupplementaryUnicodeAsSingleCharacters() {
        val media = folder.newFile("海🌍.mp4")
        val suffix = folder.newFile("海🌍.中.srt")
        val substitution = folder.newFile("海🌞.srt")
        folder.newFile("海🌎🌏.lrc")

        assertEquals(listOf(suffix, substitution), FileUtils.findSimilarSubtitleFiles(media))
    }

    @Test
    fun matchesReorderedTitleAndArtistWithFullWidthPlusAndAmpersand() {
        val media = folder.newFile("Aiobahn ＋81 DEMONDICE - DEMON'S SHOT (feat. DEMONDICE).flac")
        val subtitle = folder.newFile("DEMON'S SHOT (feat. DEMONDICE) - Aiobahn +81&DEMONDICE.lrc")

        assertEquals(listOf(subtitle), FileUtils.findSimilarSubtitleFiles(media))
    }

    @Test
    fun matchesAcrossDotsUnderscoresSpacesAndFullWidthLetters() {
        val media = folder.newFile("My.Song.Name.flac")
        val underscores = folder.newFile("My_Song_Name.lrc")
        val fullWidth = folder.newFile("Ｍｙ Ｓｏｎｇ Ｎａｍｅ.ass")

        assertEquals(listOf(underscores, fullWidth), FileUtils.findSimilarSubtitleFiles(media))
    }

    @Test
    fun matchesLanguageLiveAndResolutionSuffixes() {
        val media = folder.newFile("Dawn.flac")
        val language = folder.newFile("Dawn.chs.lrc")
        val live = folder.newFile("Dawn (Live).ass")
        val resolution = folder.newFile("Dawn [1080p].srt")

        assertEquals(listOf(live, resolution, language), FileUtils.findSimilarSubtitleFiles(media))
    }

    @Test
    fun matchesChineseWordChangesAndOrderingUsingBigrams() {
        val media = folder.newFile("【０１】 星空漫游 - 山海之间.mp4")
        val translated = folder.newFile("【01】_星空漫游_山海之间_简中.ass")
        val reordered = folder.newFile("山海之间_星空漫游_【01】.ass")
        val changed = folder.newFile("山海之间_星空漫步_【01】.ass")

        assertEquals(listOf(reordered, translated, changed), FileUtils.findSimilarSubtitleFiles(media))
    }

    @Test
    fun sharedFeatureCreditLiveAndResolutionDoNotMatchUnrelatedTitles() {
        val media = folder.newFile("Moon (feat. A Very Long Guest Artist) (Live) [1080p].flac")
        folder.newFile("Rain (feat. A Very Long Guest Artist).ass")
        folder.newFile("Rock_Live.lrc")
        folder.newFile("Hill [1080p].srt")
        folder.newFile("Zephyr (feat. A Very Long Guest Artist) (Live) [1080p].vtt")

        assertEquals(emptyList<java.io.File>(), FileUtils.findSimilarSubtitleFiles(media))
    }

    @Test
    fun exactFilenameBeatsStrippedMetadataWhenBothScoreFullSimilarity() {
        val media = folder.newFile("Dawn.flac")
        val live = folder.newFile("Dawn (Live).ass")
        val exact = folder.newFile("Dawn.srt")

        assertEquals(listOf(exact, live), FileUtils.findSimilarSubtitleFiles(media))
    }
}
