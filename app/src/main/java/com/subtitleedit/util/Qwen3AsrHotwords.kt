package com.subtitleedit.util

import com.k2fsa.sherpa.onnx.Qwen3HotwordTokenizer
import java.io.File

/** The prepared CSV and the budget are one snapshot for all streams of a recognizer. */
internal class Qwen3AsrHotwords private constructor(
    val csv: String,
    val usage: AsrHotwords.Usage,
    val budget: Qwen3AsrBudget,
) {
    companion object {
        fun prepare(text: String, base: Qwen3AsrBudget, directory: File): Qwen3AsrHotwords {
            return prepare(AsrHotwords.parse(text), base) { csv, limit ->
                Qwen3HotwordTokenizer.measure(directory.absolutePath, csv, limit)
            }
        }

        fun prepare(
            words: List<String>,
            base: Qwen3AsrBudget,
            measure: (String, Int) -> Pair<Int, Int>,
        ): Qwen3AsrHotwords {
            val candidates = words.take(base.hotwordLimit).takeWhile(AsrHotwords::validWord)
            if (candidates.isEmpty()) {
                return Qwen3AsrHotwords("", AsrHotwords.Usage(words.size, 0, 0), base)
            }
            val (used, tokens) = measure(candidates.joinToString(","), base.hotwordLimit)
            check(used in 0..candidates.size && tokens in 0..base.hotwordLimit)
            val usage = AsrHotwords.Usage(words.size, used, tokens)
            return Qwen3AsrHotwords(
                words.take(usage.used).joinToString(","),
                usage,
                base.withHotwords(usage.tokens),
            )
        }
    }
}
