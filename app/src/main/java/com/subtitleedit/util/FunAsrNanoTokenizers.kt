package com.subtitleedit.util

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.FloatBuffer
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Base64
import java.util.concurrent.CancellationException

private const val UNICODE_WHITESPACE = "\\p{Z}\\u0009-\\u000D\\u0085"

/** Byte-level BPE vocabulary used by the exported Qwen3 decoder. */
internal class QwenBpeTokenizer(directory: File) {
    private val ids = HashMap<String, Int>()
    private val tokens = HashMap<Int, String>()
    private val ranks = HashMap<Pair<String, String>, Int>()
    private val byteChars: CharArray
    private val charBytes: Map<Char, Byte>
    private val pattern = Regex(
        "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|" +
            "\\p{N}| ?[^$UNICODE_WHITESPACE\\p{L}\\p{N}]+[\\r\\n]*|" +
            "[$UNICODE_WHITESPACE]*[\\r\\n]+|[$UNICODE_WHITESPACE]+(?![^$UNICODE_WHITESPACE])|" +
            "[$UNICODE_WHITESPACE]+"
    )

    init {
        val byteCodes = (33..126).toMutableList().apply { addAll(161..172); addAll(174..255) }
        val chars = byteCodes.toMutableList()
        var extra = 0
        for (byte in 0..255) if (byte !in byteCodes) { byteCodes += byte; chars += 256 + extra++ }
        byteChars = CharArray(256)
        byteCodes.forEachIndexed { index, byte -> byteChars[byte] = chars[index].toChar() }
        charBytes = byteCodes.indices.associate { chars[it].toChar() to byteCodes[it].toByte() }
        val vocabulary = JSONObject(File(directory, "vocab.json").readText())
        vocabulary.keys().forEach { token ->
            val id = vocabulary.getInt(token)
            ids[token] = id
            tokens[id] = token
        }
        File(directory, "merges.txt").useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith("#version:") }.forEachIndexed { rank, line ->
                val pair = line.split(' ', limit = 2)
                require(pair.size == 2) { "Qwen tokenizer 合并规则无效" }
                ranks[pair[0] to pair[1]] = rank
            }
        }
    }

    fun measure(csv: String, limit: Int): Pair<Int, Int> {
        val usage = AsrHotwords.measure(csv.split(','), limit) { encode(it.joinToString(" ")).size }
        return usage.used to usage.tokens
    }

    fun encode(text: String): LongArray {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        return pattern.findAll(normalized).flatMap { match ->
            val symbols = match.value.toByteArray(StandardCharsets.UTF_8)
                .map { byteChars[it.toInt() and 255].toString() }.toMutableList()
            mergeBpe(symbols) { a, b -> ranks[a to b] }
            symbols.asSequence().map { token ->
                (ids[token] ?: error("Qwen tokenizer 缺少 token: $token")).toLong()
            }
        }.toList().toLongArray()
    }

    fun decode(values: List<Int>): String {
        val bytes = ArrayList<Byte>()
        for (id in values) {
            val token = tokens[id] ?: continue
            for (char in token) bytes += charBytes[char] ?: error("Qwen tokenizer 字节映射无效")
        }
        return bytes.toByteArray().toString(StandardCharsets.UTF_8)
    }
}

/** The CTC vocabulary uses raw byte strings as BPE units. */
internal class FunAsrNanoCtcTokenizer(file: File) {
    data class Token(val id: Int, val bytes: ByteArray, val start: Int, val end: Int)
    private val ranks = HashMap<String, Int>()
    private val tokens = arrayOfNulls<String>(FunAsrNanoRecognizer.CTC_CLASSES)
    private val pattern = Regex(
        "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| " +
            "[^$UNICODE_WHITESPACE\\p{L}\\p{N}]+|" +
            "[$UNICODE_WHITESPACE]+(?![^$UNICODE_WHITESPACE])|[$UNICODE_WHITESPACE]+"
    )

    init {
        file.useLines { lines ->
            lines.filter { it.isNotBlank() }.forEach { line ->
                val parts = line.split(' ', limit = 2)
                require(parts.size == 2) { "CTC tokenizer 格式无效" }
                val bytes = if (parts[0].all { it == '=' }) ByteArray(0) else Base64.getDecoder().decode(parts[0])
                val token = bytes.toString(StandardCharsets.ISO_8859_1)
                val id = parts[1].trim().toInt()
                ranks[token] = id
                if (id in tokens.indices) tokens[id] = token
            }
        }
    }

    fun encode(text: String): List<Token> {
        val result = mutableListOf<Token>()
        for (match in pattern.findAll(text)) {
            val raw = match.value.toByteArray(StandardCharsets.UTF_8)
            val matchByteOffset = text.substring(0, match.range.first)
                .toByteArray(StandardCharsets.UTF_8).size
            val symbols = raw.map { byte -> (byte.toInt() and 255).toChar().toString() }.toMutableList()
            val whole = raw.toString(StandardCharsets.ISO_8859_1)
            if (whole in ranks) {
                symbols.clear()
                symbols += whole
            } else {
                mergeBpe(symbols) { a, b -> ranks[a + b] }
            }
            var byteOffset = 0
            for (symbol in symbols) {
                val bytes = symbol.toByteArray(StandardCharsets.ISO_8859_1)
                val id = ranks[symbol] ?: error("CTC tokenizer 缺少 token")
                result += Token(id, bytes, matchByteOffset + byteOffset, matchByteOffset + byteOffset + bytes.size)
                byteOffset += bytes.size
            }
        }
        return result
    }

    fun decodeIds(ids: IntArray): String {
        val bytes = ByteArrayOutputStream()
        for (id in ids) {
            val token = tokens[id] ?: error("CTC tokenizer 缺少 token: $id")
            bytes.write(token.toByteArray(StandardCharsets.ISO_8859_1))
        }
        return bytes.toString(StandardCharsets.UTF_8.name())
    }

    fun greedyDecode(
        logits: FloatBuffer,
        frameCount: Int,
        isCancelled: () -> Boolean = { false },
    ): String {
        val classes = FunAsrNanoRecognizer.CTC_CLASSES
        require(frameCount >= 0 && logits.remaining().toLong() >= frameCount.toLong() * classes) {
            "Fun-ASR-Nano CTC logits 长度无效"
        }
        if (isCancelled()) throw CancellationException("用户取消")
        val bytes = ByteArrayOutputStream()
        val offset = logits.position()
        var previous = FunAsrNanoCtcAlignment.CTC_BLANK
        for (frame in 0 until frameCount) {
            if (isCancelled()) throw CancellationException("用户取消")
            val start = offset + frame * classes
            var bestId = 0
            var bestScore = logits.get(start)
            for (id in 1 until classes) {
                val score = logits.get(start + id)
                if (score > bestScore) {
                    bestId = id
                    bestScore = score
                }
            }
            if (bestId != FunAsrNanoCtcAlignment.CTC_BLANK && bestId != previous) {
                val token = tokens[bestId] ?: error("CTC tokenizer 缺少 token: $bestId")
                bytes.write(token.toByteArray(StandardCharsets.ISO_8859_1))
            }
            previous = bestId
        }
        return bytes.toString(StandardCharsets.UTF_8.name())
    }
}

private fun mergeBpe(symbols: MutableList<String>, rank: (String, String) -> Int?) {
    while (symbols.size > 1) {
        var bestIndex = -1
        var bestRank = Int.MAX_VALUE
        for (index in 0 until symbols.lastIndex) {
            val candidate = rank(symbols[index], symbols[index + 1]) ?: continue
            if (candidate < bestRank) { bestRank = candidate; bestIndex = index }
        }
        if (bestIndex < 0) break
        symbols[bestIndex] += symbols[bestIndex + 1]
        symbols.removeAt(bestIndex + 1)
    }
}

/** Reassemble UTF-8 token fragments and retain characters omitted by the CTC pattern. */
internal fun funAsrNanoBuildTokenSpans(
    text: String,
    targets: List<FunAsrNanoCtcTokenizer.Token>,
    starts: IntArray,
    ends: IntArray,
    sampleCount: Int,
): List<FunAsrNanoRecognizer.TokenSpan> {
    val bytes = text.toByteArray(StandardCharsets.UTF_8)
    val spans = mutableListOf<FunAsrNanoRecognizer.TokenSpan>()
    var index = 0
    var byteStart = 0
    while (index < targets.size) {
        val first = index
        while (index < targets.lastIndex && targets[index].end < bytes.size &&
            (bytes[targets[index].end].toInt() and 0xc0) == 0x80) index++
        val byteEnd = if (index == targets.lastIndex) bytes.size else targets[index + 1].start
        val tokenText = bytes.copyOfRange(byteStart, byteEnd).toString(StandardCharsets.UTF_8)
        val endMs = minOf(ends[index] * 60L, sampleCount * 1000L / 16000L)
        spans += FunAsrNanoRecognizer.TokenSpan(tokenText, starts[first] * 60L, endMs)
        byteStart = byteEnd
        index++
    }
    return spans
}
