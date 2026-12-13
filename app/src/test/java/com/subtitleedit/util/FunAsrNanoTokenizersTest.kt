package com.subtitleedit.util

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.FloatBuffer
import java.util.Base64
import java.util.concurrent.CancellationException

class FunAsrNanoTokenizersTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun qwenBpeMergesUtf8AndRetainsUnicodeWhitespace() {
        val directory = temporaryFolder.newFolder("qwen")
        val symbols = byteLevelAlphabet()
        val vocab = JSONObject()
        symbols.forEachIndexed { index, char -> vocab.put(char.toString(), index) }
        val first = symbols[0xe4].toString()
        val second = symbols[0xbd].toString()
        val third = symbols[0xa0].toString()
        vocab.put(first + second, 256)
        vocab.put(first + second + third, 257)
        File(directory, "vocab.json").writeText(vocab.toString())
        File(directory, "merges.txt").writeText("#version: 0.2\n$first $second\n$first$second $third\n")

        val tokenizer = FunAsrNanoQwenTokenizer(directory)
        val text = "你　Hi\u00a0x\n"
        val expected = longArrayOf(257, 0xe3, 0x80, 0x80, 72, 105, 0xc2, 0xa0, 120, 10)
        val ids = tokenizer.encode(text)
        assertArrayEquals(expected, ids)
        assertEquals(text, tokenizer.decode(ids.map(Long::toInt)))
    }

    @Test
    fun ctcByteOffsetsReconstructUnicodeAndOmittedPunctuation() {
        val vocabulary = temporaryFolder.newFile("multilingual.tiktoken")
        val encoder = Base64.getEncoder()
        vocabulary.writeText(buildString {
            for (byte in 0..255) {
                append(encoder.encodeToString(byteArrayOf(byte.toByte())))
                append(' ')
                append(byte)
                append('\n')
            }
            append("= 48474\n")
        })
        val tokenizer = FunAsrNanoCtcTokenizer(vocabulary)
        val text = "你。😀　a\u00a0b\n"
        val targets = tokenizer.encode(text)
        assertEquals(listOf(0xe4, 0xbd, 0xa0, 0xe3, 0x80, 0x80, 97, 0xc2, 0xa0, 98, 10), targets.map { it.id })
        val starts = IntArray(targets.size) { it }
        val ends = IntArray(targets.size) { it + 1 }
        val spans = funAsrNanoBuildTokenSpans(text, targets, starts, ends, 32000)
        assertEquals("你。😀", spans.first().text)
        assertEquals(0L, spans.first().startTimeMs)
        assertEquals(180L, spans.first().endTimeMs)
        assertEquals(text, spans.joinToString("") { it.text })
    }

    @Test
    fun ctcGreedyDecodesUtf8BytesAndCollapsesRepeats() {
        val vocabulary = temporaryFolder.newFile("ctc-greedy.tiktoken")
        val encoder = Base64.getEncoder()
        vocabulary.writeText(buildString {
            for (byte in 0..255) {
                append(encoder.encodeToString(byteArrayOf(byte.toByte())))
                append(" $byte\n")
            }
            append("${encoder.encodeToString("零".toByteArray())} 300\n")
        })
        val tokenizer = FunAsrNanoCtcTokenizer(vocabulary)
        val frames = intArrayOf(0xe4, 0xe4, 0xb8, 0x89, 300, 300, 60_514, 300)
        val classes = FunAsrNanoRecognizer.CTC_CLASSES
        val padding = 3
        val data = FloatArray(padding + frames.size * classes) { -10f }
        frames.forEachIndexed { frame, id -> data[padding + frame * classes + id] = 10f }
        val logits = FloatBuffer.wrap(data).apply { position(padding) }

        assertEquals("三零零", tokenizer.greedyDecode(logits, frames.size))
        assertEquals(padding, logits.position())
    }

    @Test
    fun ctcGreedyValidatesInputAndHonorsCancellation() {
        val vocabulary = temporaryFolder.newFile("ctc-greedy-invalid.tiktoken")
        vocabulary.writeText("YQ== 0\n")
        val tokenizer = FunAsrNanoCtcTokenizer(vocabulary)
        val classes = FunAsrNanoRecognizer.CTC_CLASSES

        assertThrows(IllegalArgumentException::class.java) {
            tokenizer.greedyDecode(FloatBuffer.allocate(classes - 1), 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            tokenizer.greedyDecode(FloatBuffer.allocate(0), -1)
        }
        assertThrows(CancellationException::class.java) {
            tokenizer.greedyDecode(FloatBuffer.allocate(classes), 1) { true }
        }
        val missing = FloatBuffer.allocate(classes)
        missing.put(1, 1f)
        assertThrows(IllegalStateException::class.java) {
            tokenizer.greedyDecode(missing, 1)
        }
    }

    private fun byteLevelAlphabet(): CharArray {
        val bytes = (33..126).toMutableList().apply { addAll(161..172); addAll(174..255) }
        val chars = bytes.toMutableList()
        var extra = 0
        for (byte in 0..255) if (byte !in bytes) { bytes += byte; chars += 256 + extra++ }
        return CharArray(256).also { result -> bytes.forEachIndexed { index, byte -> result[byte] = chars[index].toChar() } }
    }
}
