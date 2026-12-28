package com.subtitleedit.util.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDateTime

class RealtimeTranscriptTest {
    @get:Rule val temp = TemporaryFolder()
    private val start = LocalDateTime.of(2026, 5, 9, 7, 8, 3)

    @Test fun plainTextPreservesRepeatedSpeechAndSkipsEmptyResults() {
        val root = temp.newFolder("软件目录")
        val transcript = RealtimeTranscript(start)
        transcript.append(0, 8_000, " 你好 ")
        transcript.append(32_000, 4_000, "  ")
        transcript.append(48_000, 8_000, "你好")
        transcript.append(64_000, 16_000, "Hello\r\nworld")
        val output = transcript.save(root, includeTimes = false)
        assertEquals(File(root, "streaming/实时字幕_20260509_070803.txt"), output)
        assertEquals(listOf("你好", "你好", "Hello world"), output.readLines())
    }

    @Test fun timingsFollowCapturedSamplesIncludingPausesAndLongSessions() {
        val transcript = RealtimeTranscript(start)
        transcript.append(19_200, 32_000, "第一句")
        transcript.append(16_000L * 3_661, 8_000, "第二句")
        val output = transcript.save(temp.root, includeTimes = true)
        assertEquals(
            listOf("[00:00:01.2 - 00:00:03.2] 第一句", "[01:01:01.0 - 01:01:01.5] 第二句"),
            output.readLines(),
        )
    }

    @Test fun simultaneousNamesNeverOverwriteAnotherTranscript() {
        val first = RealtimeTranscript(start).apply { append(0, 16_000, "早") }.save(temp.root, false)
        val next = RealtimeTranscript(start).apply { append(0, 16_000, "晚") }.save(temp.root, false)
        assertEquals("实时字幕_20260509_070803_1.txt", next.name)
        assertEquals(listOf("早"), first.readLines())
        assertEquals(listOf("晚"), next.readLines())
    }

    @Test fun failedSaveCanBeRetriedWithoutDroppingAnyLines() {
        val blocked = temp.newFolder("不可写")
        File(blocked, "streaming").writeText("保留")
        val transcript = RealtimeTranscript(start).apply { append(0, 16_000, "保留字幕") }
        assertThrows(IOException::class.java) { transcript.save(blocked, false) }
        assertEquals("保留", File(blocked, "streaming").readText())
        assertEquals(listOf("保留字幕"), transcript.save(temp.root, false).readLines())
    }

    @Test fun noFileForAnEmptySession() {
        val transcript = RealtimeTranscript()
        transcript.append(0, 1, " ")
        transcript.append(0, 0, "空音频")
        assertThrows(IllegalStateException::class.java) { transcript.save(temp.root, true) }
        assertFalse(File(temp.root, "streaming").exists())
    }
}
