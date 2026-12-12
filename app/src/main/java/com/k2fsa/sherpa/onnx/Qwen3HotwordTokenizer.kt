package com.k2fsa.sherpa.onnx

/** Uses the same QwenAsrTokenizer and system template as the offline decoder. */
internal object Qwen3HotwordTokenizer {
    init {
        System.loadLibrary("sherpa-onnx-jni")
    }

    fun measure(directory: String, csv: String, tokenLimit: Int): Pair<Int, Int> {
        val result = checkNotNull(measureNative(directory, csv, tokenLimit)) {
            "无法读取 Qwen3-ASR 分词文件，请重新导入模型"
        }
        return result[0] to result[1]
    }

    private external fun measureNative(directory: String, csv: String, tokenLimit: Int): IntArray?
}
