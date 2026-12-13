package com.subtitleedit.util

internal object AsrHotwords {
    const val FUN_ASR_MAX_TOKENS = 256
    const val MAX_WORD_LENGTH = 128
    private val separators = charArrayOf('\n', '\r', ',', '，', '、', ';', '；', '\u2028', '\u2029')

    // Older preferences use lines, while already queued jobs contain comma-separated words.
    fun parse(text: String): List<String> = text.splitToSequence(*separators)
        .map(String::trim).filter(String::isNotEmpty).distinct().toList()

    fun validWord(word: String): Boolean = word.isNotBlank() && word.length <= MAX_WORD_LENGTH &&
        word.none { it in separators || it.isISOControl() }

    data class Usage(val total: Int, val used: Int, val tokens: Int) {
        val limited get() = used < total
    }

    /** Bound the work even for old or restored lists. Never cut through a word or reorder the list. */
    fun measure(words: List<String>, limit: Int, countTokens: (List<String>) -> Int): Usage {
        var count = words.take(limit).takeWhile(::validWord).size
        if (count == 0) return Usage(words.size, 0, 0)
        fun size(n: Int) = countTokens(words.take(n))
        var tokens = size(count)
        if (tokens > limit) {
            var low = 0
            var high = count
            while (low + 1 < high) {
                val mid = (low + high) / 2
                if (size(mid) <= limit) low = mid else high = mid
            }
            count = low
            tokens = if (count == 0) 0 else size(count)
        }
        return Usage(words.size, count, tokens)
    }
}

/** One recognizer has a fixed language and hotword snapshot. Only the audio slots vary by segment. */
internal class FunAsrNanoPrompt(
    language: String?,
    hotwords: String,
    inverseTextNormalization: Boolean = true,
    encode: (String) -> LongArray,
) {
    private companion object {
        const val IM_START = 151644L
        const val IM_END = 151645L
    }

    val usage: AsrHotwords.Usage
    private val prefix: LongArray
    private val suffix: LongArray
    val audioOffset get() = prefix.size

    init {
        val words = AsrHotwords.parse(hotwords)
        usage = AsrHotwords.measure(words, AsrHotwords.FUN_ASR_MAX_TOKENS) { encode(it.joinToString(", ")).size }
        val prompt = buildString {
            if (usage.used > 0) {
                append("请结合上下文信息，更加准确地完成语音转写任务。如果没有相关信息，我们会留空。\n\n\n**上下文信息：**\n\n\n")
                append("热词列表：[")
                append(words.take(usage.used).joinToString(", "))
                append("]\n")
            }
            append(if (language.isNullOrBlank() || language == "自动检测" || language == "auto") "语音转写" else "语音转写成$language")
            if (!inverseTextNormalization) append("，不进行文本规整")
            append('：')
        }
        val separator = longArrayOf(IM_END) + encode("\n") + IM_START
        prefix = longArrayOf(IM_START) + encode("system\nYou are a helpful assistant.") +
            separator + encode("user\n$prompt")
        suffix = separator + encode("assistant\n")
    }

    fun ids(audioTokens: Int): LongArray = LongArray(prefix.size + audioTokens + suffix.size).also {
        prefix.copyInto(it)
        suffix.copyInto(it, prefix.size + audioTokens)
    }
}
