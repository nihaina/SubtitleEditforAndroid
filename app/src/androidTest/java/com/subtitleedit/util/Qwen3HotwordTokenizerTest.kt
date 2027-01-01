package com.subtitleedit.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class Qwen3HotwordTokenizerTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun measuresSpaceJoinedSystemMessageAndStopsAtWholeWords() {
        val dir = folder.newFolder()
        val vocab = JSONObject()
        listOf("<|im_start|>", "<|im_end|>", "<|audio_start|>", "s", "y", "t", "e", "m", "Ċ",
            "u", "r", "a", "b", "Ġ", "Ġb", "1", "2", "12").forEachIndexed { i, token -> vocab.put(token, i) }
        File(dir, "vocab.json").writeText(vocab.toString())
        File(dir, "tokenizer_config.json").writeText("{}")
        File(dir, "merges.txt").writeText("#version: 0.2\nĠ b\n1 2\n")
        assertEquals(2 to 2, QwenBpeTokenizer(dir).measure("a,b", 2))
        assertEquals(1 to 1, QwenBpeTokenizer(dir).measure("a,b", 1))
        assertEquals(0 to 0, QwenBpeTokenizer(dir).measure("12", 1))
        assertEquals(1 to 2, QwenBpeTokenizer(dir).measure("12", 2))
        val plan = Qwen3AsrHotwords.prepare("a, b\na\nb", Qwen3AsrBudget.fromCacheLength(512), dir)
        assertEquals("a,b", plan.csv)
        assertEquals(2, plan.budget.hotwordTokens)
    }

    @Test fun utf8RoundTripWithSpacesAndSupplementaryLetters() {
        val dir = folder.newFolder()
        val vocab = JSONObject()
        val base = (33..126).toList() + (161..172).toList() + (174..255).toList()
        val alphabet = base + (256 until 256 + (256 - base.size)).toList()
        alphabet.forEachIndexed { index, code -> vocab.put(code.toChar().toString(), index) }
        File(dir, "vocab.json").writeText(vocab.toString())
        File(dir, "merges.txt").writeText("#version: 0.2\n")
        val tokenizer = QwenBpeTokenizer(dir)
        val text = "日本語 中文 文字🎤 123"
        assertEquals(text, tokenizer.decode(tokenizer.encode(text).map(Long::toInt)))
    }

    @Test fun missingOrMalformedTokenizerCannotTerminateSettings() {
        val dir = folder.newFolder()
        assertTrue(runCatching { QwenBpeTokenizer(dir).measure("a", 128) }.isFailure)
        File(dir, "vocab.json").writeText("bad json")
        File(dir, "tokenizer_config.json").writeText("{}")
        File(dir, "merges.txt").writeText("a b")
        assertTrue(runCatching { QwenBpeTokenizer(dir).measure("a", 128) }.isFailure)
    }
}
