package com.subtitleedit.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.k2fsa.sherpa.onnx.Qwen3HotwordTokenizer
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
        assertEquals(2 to 2, Qwen3HotwordTokenizer.measure(dir.path, "a,b", 2))
        assertEquals(1 to 1, Qwen3HotwordTokenizer.measure(dir.path, "a,b", 1))
        assertEquals(0 to 0, Qwen3HotwordTokenizer.measure(dir.path, "12", 1))
        assertEquals(1 to 2, Qwen3HotwordTokenizer.measure(dir.path, "12", 2))
        val plan = Qwen3AsrHotwords.prepare("a, b\na\nb", Qwen3AsrBudget.fromCacheLength(512), dir)
        assertEquals("a,b", plan.csv)
        assertEquals(2, plan.budget.hotwordTokens)
    }

    @Test fun budgetAccountsForReplacedQwenControlTokens() {
        val dir = folder.newFolder()
        val vocab = JSONObject()
        listOf("<|im_start|>", "<|im_end|>", "<|audio_start|>", "s", "y", "t", "e", "m", "Ċ",
            "u", "r", "a", "b").forEachIndexed { i, token -> vocab.put(token, i) }
        val added = JSONObject()
        listOf("<digits>", "<nofiller>", "<verbatim>", "<nodigits>").forEachIndexed { i, token ->
            added.put((100 + i).toString(), JSONObject().put("content", token).put("special", true))
        }
        File(dir, "vocab.json").writeText(vocab.toString())
        File(dir, "tokenizer_config.json").writeText(JSONObject().put("added_tokens_decoder", added).toString())
        File(dir, "merges.txt").writeText("#version: 0.2\n")

        // Rumble's three default controls are already part of the empty prompt.
        assertEquals(1 to 1, Qwen3HotwordTokenizer.measure(dir.path, "a", 1))
        // An explicit <nodigits> replaces all three, leaving room for two text tokens.
        assertEquals(1 to 0, Qwen3HotwordTokenizer.measure(dir.path, "<nodigits>ab", 0))
    }

    @Test fun missingOrMalformedTokenizerCannotTerminateSettings() {
        val dir = folder.newFolder()
        assertTrue(runCatching { Qwen3HotwordTokenizer.measure(dir.path, "a", 128) }.exceptionOrNull() is IllegalStateException)
        File(dir, "vocab.json").writeText("bad json")
        File(dir, "tokenizer_config.json").writeText("{}")
        File(dir, "merges.txt").writeText("a b")
        assertTrue(runCatching { Qwen3HotwordTokenizer.measure(dir.path, "a", 128) }.exceptionOrNull() is IllegalStateException)
    }
}
