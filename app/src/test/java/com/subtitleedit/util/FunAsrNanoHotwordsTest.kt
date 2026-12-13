package com.subtitleedit.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FunAsrNanoHotwordsTest {
    @Test fun numberRetryKeepsLanguageAndHotwordsAndUsesItsOwnAudioOffset() {
        val calls = mutableListOf<String>()
        val encode = { s: String -> calls.add(s); LongArray(s.length) { 7L } }
        val original = FunAsrNanoPrompt("日语", "字幕,放送", encode = encode)
        val retry = FunAsrNanoPrompt("日语", "字幕,放送", inverseTextNormalization = false, encode = encode)
        val messages = calls.filter { it.startsWith("user\n") }
        assertTrue(messages[0].endsWith("热词列表：[字幕, 放送]\n语音转写成日语："))
        assertEquals(messages[0].dropLast(1) + "，不进行文本规整：", messages[1])
        assertEquals(original.usage, retry.usage)
        assertTrue(retry.audioOffset > original.audioOffset)
        assertArrayEquals(LongArray(3), retry.ids(3).copyOfRange(retry.audioOffset, retry.audioOffset + 3))
        FunAsrNanoPrompt("auto", "", inverseTextNormalization = false, encode = encode)
        assertTrue("user\n语音转写，不进行文本规整：" in calls)
    }

    @Test fun oldPreferencesAndQueuedJobsPreserveOrderAndPhrases() {
        val expected = listOf("USB DAC", "采样率", "C++")
        assertEquals(expected, AsrHotwords.parse(" USB DAC\r\n\n采样率\nC++\rUSB DAC "))
        assertEquals(expected, AsrHotwords.parse("USB DAC,采样率,C++"))
        assertEquals(expected, AsrHotwords.parse("USB DAC， 采样率、C++；"))
    }

    @Test fun singleWordMayContainSpacesButNotListDelimiters() {
        assertTrue(AsrHotwords.validWord("USB DAC"))
        assertTrue(AsrHotwords.validWord("A".repeat(128)))
        for (bad in listOf("", " ", "a,b", "a，b", "a\nb", "a；b", "a、b", "a\tb", "A".repeat(129))) {
            assertFalse(bad, AsrHotwords.validWord(bad))
        }
    }

    @Test fun exactBudgetIncludesSeparatorsAndStopsBeforeNextWholeWord() {
        val words = listOf("x".repeat(128), "y".repeat(126), "z")
        val usage = AsrHotwords.measure(words, 256) { it.joinToString(", ").length }
        assertEquals(AsrHotwords.Usage(3, 2, 256), usage)
        val calls = mutableListOf<String>()
        val prompt = FunAsrNanoPrompt("中文", words.joinToString("\n")) {
            calls.add(it)
            LongArray(it.length)
        }
        assertEquals(usage, prompt.usage)
        assertTrue(calls.single { it.startsWith("user\n") }.endsWith("热词列表：[${words[0]}, ${words[1]}]\n语音转写成中文："))
    }

    @Test fun firstOverBudgetWordDoesNotProduceAnEmptyHotwordInstruction() {
        val calls = mutableListOf<String>()
        val prompt = FunAsrNanoPrompt(null, "大词,小词") {
            calls.add(it)
            LongArray(if (it.startsWith("大词")) 257 else it.length)
        }
        assertEquals(AsrHotwords.Usage(2, 0, 0), prompt.usage)
        assertEquals("user\n语音转写：", calls.single { it.startsWith("user\n") })
    }

    @Test fun segmentsReuseEncodedPromptWithIndependentAudioSlots() {
        val calls = mutableListOf<String>()
        val prompt = FunAsrNanoPrompt("auto", "USB DAC,采样率,USB DAC") {
            calls.add(it)
            LongArray(it.length) { 7L }
        }
        val count = calls.size
        assertTrue(calls.single { it.startsWith("user\n") }.endsWith("热词列表：[USB DAC, 采样率]\n语音转写："))
        val first = prompt.ids(2)
        val second = prompt.ids(5)
        assertEquals(count, calls.size)
        val offset = prompt.audioOffset
        assertArrayEquals(first.copyOf(offset), second.copyOf(offset))
        assertArrayEquals(LongArray(5), second.copyOfRange(offset, offset + 5))
        assertArrayEquals(first.copyOfRange(offset + 2, first.size), second.copyOfRange(offset + 5, second.size))
        assertEquals(151644L, first[0])
        assertEquals(151645L, first[offset + 2])
    }
}
