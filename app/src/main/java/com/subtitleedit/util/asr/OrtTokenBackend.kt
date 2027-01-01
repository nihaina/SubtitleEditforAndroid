package com.subtitleedit.util.asr

import com.subtitleedit.util.SpeechRecognizer.SubtitleSegment
import com.subtitleedit.util.TokenTimestampSegmenter
import java.io.ByteArrayOutputStream
import java.io.File

internal data class TimedTranscript(
    val tokens: Array<String>,
    val timestamps: FloatArray,
    val durations: FloatArray,
) {
    val text: String get() = tokens.joinToString("").trim()
}

/** Native results are triples of vocabulary ID, first frame and frame count. */
internal class SpeechVocabulary(private val pieces: List<String>) {
    constructor(file: File) : this(file.useLines { lines ->
        lines.mapIndexed { index, line ->
            require(line.substringAfterLast(' ').toIntOrNull() == index) { "词表顺序错误：$index" }
            line.substringBeforeLast(' ')
        }.toList()
    })

    fun decode(triples: IntArray, frameMs: Int, promptFrames: Int = 0): TimedTranscript {
        require(triples.size % 3 == 0)
        val tokens = ArrayList<String>()
        val starts = ArrayList<Float>()
        val durations = ArrayList<Float>()
        val bytes = ByteArrayOutputStream(4)
        var first = 0
        var last = 0
        var sequence = 0

        fun emit(text: String, start: Int, end: Int) {
            if (text.isEmpty()) return
            tokens += text
            starts += start * frameMs / 1000f
            durations += (end - start).coerceAtLeast(1) * frameMs / 1000f
        }
        fun flush() {
            if (bytes.size() > 0) {
                emit(bytes.toByteArray().decodeToString(), first, last)
                bytes.reset()
            }
        }
        for (i in triples.indices step 3) {
            val start = triples[i + 1] - promptFrames
            if (start < 0) continue
            val end = start + triples[i + 2]
            val piece = pieces[triples[i]]
            if (piece.length == 6 && piece.startsWith("<0x") && piece.endsWith('>')) {
                val b = piece.substring(3, 5).toInt(16)
                if (b !in 128..191) flush()
                if (bytes.size() == 0) {
                    first = start
                    sequence = when (b) {
                        in 0xc2..0xdf -> 2
                        in 0xe0..0xef -> 3
                        in 0xf0..0xf4 -> 4
                        else -> 1
                    }
                }
                last = end
                bytes.write(b)
                if (bytes.size() == sequence) flush()
                continue
            }
            flush()
            if (piece.startsWith("<|") || piece in special) continue
            emit(piece.replace('▁', ' '), start, end)
        }
        flush()
        return TimedTranscript(tokens.toTypedArray(), starts.toFloatArray(), durations.toFloatArray())
    }

    /** Match complete words only. A partial spelling must not bias unrelated words. */
    fun hotwords(words: List<String>): IntArray {
        val ids = pieces.withIndex().associate { it.value to it.index }
        val longest = pieces.maxOf(String::length)
        val result = ArrayList<Int>()
        for (word in words) {
            val phrase = "▁" + word.trim().replace(' ', '▁')
            // Choose a longest-piece segmentation that can still consume the entire suffix.
            val next = IntArray(phrase.length + 1) { -1 }
            next[phrase.length] = phrase.length
            for (start in phrase.indices.reversed()) {
                for (end in minOf(phrase.length, start + longest) downTo start + 1) {
                    if (next[end] >= 0 && phrase.substring(start, end) in ids) {
                        next[start] = end
                        break
                    }
                }
            }
            if (next[0] < 0) continue
            var pos = 0
            while (pos < phrase.length) {
                result += ids.getValue(phrase.substring(pos, next[pos]))
                pos = next[pos]
            }
            result += -1
        }
        return result.toIntArray()
    }

    companion object {
        private val special = setOf("<unk>", "<s>", "</s>", "<pad>", "<blank>")
    }
}

internal abstract class OrtTokenBackend(
    name: String,
    tokenTimestamps: Boolean,
    private val frameMs: Int,
    private val promptFrames: Int = 0,
) : AsrBackend(name, tokenTimestamps) {
    protected lateinit var files: AsrModelFiles
        private set
    protected lateinit var vocabulary: SpeechVocabulary
        private set
    private var handle = 0L
    protected val recognizer get() = handle.also { check(it != 0L) { "$name 识别器未初始化" } }
    override val require16kHz = true

    protected abstract fun createSession(): Long

    final override fun open(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?, initializeVad: () -> Unit) {
        check(handle == 0L)
        this.files = files
        initializeVad()
        vocabulary = SpeechVocabulary(File(files.tokens()))
        handle = createSession()
    }

    override fun close() {
        if (handle != 0L) {
            SpeechNative.close(handle)
            handle = 0L
        }
    }

    protected fun runStream(handle: Long, audio: FloatArray, isCancelled: () -> Boolean): TimedTranscript {
        val cancellation = SpeechCancellation(isCancelled)
        cancellation.check()
        val triples = if (audio.none { it != 0f }) intArrayOf() else SpeechNative.run(handle, audio, cancellation)
        return vocabulary.decode(triples, frameMs, promptFrames)
    }

    final override fun decode(
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        retry: ((LongRange) -> String)?,
    ) = decodeInput(input, isCancelled, recognizer)

    protected fun decodeInput(
        input: RecognitionInput,
        isCancelled: () -> Boolean,
        recognizer: Long,
    ): List<SubtitleSegment> {
        val result = runStream(recognizer, input.audioData, isCancelled)
        if (result.tokens.isEmpty()) return emptyList()
        if (!tokenTimestamps) {
            val text = result.text.ifBlank { return emptyList() }
            return listOf(SubtitleSegment(input.bounds.startTimeMs, input.bounds.endTimeMs, text))
        }
        return TokenTimestampSegmenter.fromTokens(
            result.tokens, result.timestamps, result.durations, input.startTimeMs, input.audioEndTimeMs,
            preserveWordBoundaries = true,
        ).map { SubtitleSegment(it.startTimeMs, it.endTimeMs, it.text, it.parts) }
    }
}
