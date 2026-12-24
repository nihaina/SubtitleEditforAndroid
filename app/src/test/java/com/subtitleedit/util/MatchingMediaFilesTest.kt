package com.subtitleedit.util

import com.subtitleedit.editor.EditorMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MatchingMediaFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun matchesOnlyTheFullStemInTheSubtitleDirectory() {
        val subtitle = folder.newFile("第01集.中文.SRT")
        folder.newFile("第01集.mp4")
        folder.newFile("第01集.中文.预告.mkv")
        folder.newFile("第01集.中文.ass")
        folder.newFile("第01集.中文.jpg")
        folder.newFolder("第01集.中文.wav")
        folder.newFolder("nested").resolve("第01集.中文.mp3").createNewFile()
        assertTrue(FileUtils.getPossibleMediaFiles(subtitle).isEmpty())

        val video = folder.newFile("第01集.中文.Mp4")
        assertEquals(listOf(video), FileUtils.getPossibleMediaFiles(subtitle))
        val audio = folder.newFile("第01集.中文.FLAC")
        assertEquals(listOf(audio, video), FileUtils.getPossibleMediaFiles(subtitle))
        assertEquals(EditorMediaType.AUDIO, EditorMediaType.fromFile(audio))
        assertEquals(EditorMediaType.VIDEO, EditorMediaType.fromFile(video))
    }

    @Test fun disablingVideoMatchingKeepsAudioAndExplicitVideoOpening() {
        val subtitle = folder.newFile("episode.srt")
        val video = folder.newFile("episode.MP4")
        assertEquals(listOf(video), FileUtils.getPossibleMediaFiles(subtitle))
        assertTrue(FileUtils.getPossibleMediaFiles(subtitle, includeVideo = false).isEmpty())
        folder.newFile("episode.mkv")
        assertTrue(FileUtils.getPossibleMediaFiles(subtitle, includeVideo = false).isEmpty())
        val audio = folder.newFile("episode.wav")
        assertEquals(listOf(audio), FileUtils.getPossibleMediaFiles(subtitle, includeVideo = false))
        assertEquals(listOf(subtitle), FileUtils.getPossibleSubtitleFiles(video))
    }

    @Test fun pairsAllSupportedSubtitleFormatsButLeavesOtherTextFilesAlone() {
        val audio = folder.newFile("song.mp3")
        for (extension in FileUtils.SUBTITLE_EXTENSIONS) {
            val subtitle = folder.newFile("song.$extension")
            assertEquals(listOf(audio), FileUtils.getPossibleMediaFiles(subtitle))
        }
        assertTrue(FileUtils.getPossibleMediaFiles(folder.newFile("song.json")).isEmpty())
    }
}
