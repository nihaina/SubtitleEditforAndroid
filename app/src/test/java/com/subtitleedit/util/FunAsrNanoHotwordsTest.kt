package com.subtitleedit.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FunAsrNanoHotwordsTest {
    @Test fun oldPreferencesAndQueuedJobsPreserveOrderAndPhrases() {
        val expected = listOf("USB DAC", "采样率", "C++")
        assertEquals(expected, FunAsrNanoHotwords.parse(" USB DAC\r\n\n采样率\nC++\rUSB DAC "))
        assertEquals(expected, FunAsrNanoHotwords.parse("USB DAC,采样率,C++"))
        assertEquals(expected, FunAsrNanoHotwords.parse("USB DAC， 采样率、C++；"))
    }

    @Test fun singleWordMayContainSpacesButNotListDelimiters() {
        assertTrue(FunAsrNanoHotwords.validWord("USB DAC"))
        assertTrue(FunAsrNanoHotwords.validWord("A".repeat(128)))
        for (bad in listOf("", " ", "a,b", "a，b", "a\nb", "a；b", "a、b", "a\tb", "A".repeat(129))) {
            assertFalse(bad, FunAsrNanoHotwords.validWord(bad))
        }
    }

    @Test fun exactBudgetIncludesSeparatorsAndStopsBeforeNextWholeWord() {
        val words = listOf("x".repeat(128), "y".repeat(126), "z")
        val usage = FunAsrNanoHotwords.measure(words) { LongArray(it.length) }
        assertEquals(FunAsrNanoHotwords.Usage(3, 2, 256), usage)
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
        assertEquals(FunAsrNanoHotwords.Usage(2, 0, 0), prompt.usage)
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
