package com.subtitleedit.util.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
            listOf("[00:00:01.2 - 00:00:03.2]", "第一句", "[01:01:01.0 - 01:01:01.5]", "第二句"),
            output.readLines(),
        )
    }

    @Test fun optInExportsOnlyCompletedTranslationsAlongsideTheirOwnOriginal() {
        val transcript = RealtimeTranscript(start)
        transcript.append(0, 32_000, "Hello", 0)
        transcript.onCaption(0, RealtimeCaption("Hello", "未完成", pending = true))
        transcript.append(32_000, 32_000, "换语言时的原文")
        transcript.append(64_000, 32_000, "Hello", 1)
        assertFalse(transcript.hasTranslations)
        transcript.onCaption(1, RealtimeCaption("Hello", "你好呀"))
        transcript.onCaption(0, RealtimeCaption("Hello", " 你\r\n好 "))
        assertTrue(transcript.hasTranslations)
        assertEquals(listOf("Hello", "换语言时的原文", "Hello"), transcript.save(temp.root, false).readLines())
        assertEquals(
            listOf("Hello", "你 好", "换语言时的原文", "Hello", "你好呀"),
            transcript.save(temp.root, includeTimes = false, includeTranslations = true).readLines(),
        )
        assertEquals(
            listOf(
                "[00:00:00.0 - 00:00:02.0]", "Hello", "你 好",
                "[00:00:02.0 - 00:00:04.0]", "换语言时的原文",
                "[00:00:04.0 - 00:00:06.0]", "Hello", "你好呀",
            ),
            transcript.save(temp.root, includeTimes = true, includeTranslations = true).readLines(),
        )
    }

    @Test fun incompleteFailedEchoedAndStaleTranslationsAreNeverExported() {
        val transcript = RealtimeTranscript(start)
        val originals = listOf("partial", "failed", "echo", "revised", "blank")
        originals.forEachIndexed { i, text -> transcript.append(i * 16_000L, 16_000, text, i) }
        transcript.onCaption(0, RealtimeCaption("partial", "半", pending = true))
        transcript.onCaption(1, RealtimeCaption("failed"))
        transcript.onCaption(1, RealtimeCaption("failed", "迟到的回调"))
        transcript.onCaption(2, RealtimeCaption("echo", "echo"))
        transcript.onCaption(3, RealtimeCaption("draft", "错误草稿"))
        transcript.onCaption(4, RealtimeCaption("blank", "  "))
        assertFalse(transcript.hasTranslations)
        assertEquals(originals, transcript.save(temp.root, false, true).readLines())
    }

    @Test fun simultaneousNamesNeverOverwriteAnotherTranscript() {
        val first = RealtimeTranscript(start).apply { append(0, 16_000, "早") }.save(temp.root, false)
        val next = RealtimeTranscript(start).apply { append(0, 16_000, "晚") }.save(temp.root, false)
        assertEquals("实时字幕_20260509_070803_1.txt", next.name)
        assertEquals(listOf("早"), first.readLines())
        assertEquals(listOf("晚"), next.readLines())
    }

    @Test fun customNameAcceptsOptionalTxtExtensionAndPreservesExistingFiles() {
        val transcript = RealtimeTranscript(start).apply { append(0, 16_000, "会议内容") }
        assertEquals("实时字幕_20260509_070803", transcript.defaultFileName)
        val first = transcript.save(temp.root, false, fileName = " 会议 1.2.TXT ")
        assertEquals(File(temp.root, "streaming/会议 1.2.txt"), first)
        first.writeText("已有记录")
        val next = transcript.save(temp.root, false, fileName = "会议 1.2")
        assertEquals("会议 1.2_1.txt", next.name)
        assertEquals("已有记录", first.readText())
        assertEquals(listOf("会议内容"), next.readLines())
    }

    @Test fun invalidNamesFailBeforeCreatingFilesAndCanBeCorrected() {
        val transcript = RealtimeTranscript(start).apply { append(0, 16_000, "保留字幕") }
        for (name in listOf(" ", ".", "..", ".txt", "../越界", "子目录\\记录", "a:b", "a\u0000b", "字".repeat(84))) {
            assertThrows(IllegalArgumentException::class.java) { transcript.save(temp.root, false, fileName = name) }
        }
        assertTrue(temp.root.listFiles()!!.isEmpty())
        assertEquals(listOf("保留字幕"), transcript.save(temp.root, false, fileName = "修正").readLines())
    }

    @Test fun failedSaveCanBeRetriedWithoutDroppingAnyLines() {
        val blocked = temp.newFolder("不可写")
        File(blocked, "streaming").writeText("保留")
        val transcript = RealtimeTranscript(start).apply {
            append(0, 16_000, "保留字幕", 0)
            onCaption(0, RealtimeCaption("保留字幕", "Keep captions"))
        }
        assertThrows(IOException::class.java) { transcript.save(blocked, false, true) }
        assertEquals("保留", File(blocked, "streaming").readText())
        assertEquals(listOf("保留字幕", "Keep captions"), transcript.save(temp.root, false, true).readLines())
    }

    @Test fun noFileForAnEmptySession() {
        val transcript = RealtimeTranscript()
        transcript.append(0, 1, " ")
        transcript.append(0, 0, "空音频")
        assertThrows(IllegalStateException::class.java) { transcript.save(temp.root, true) }
        assertFalse(File(temp.root, "streaming").exists())
    }
}
