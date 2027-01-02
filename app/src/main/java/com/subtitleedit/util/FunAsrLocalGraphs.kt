package com.subtitleedit.util

import com.subtitleedit.util.asr.LocalAsrFiles
import com.subtitleedit.util.asr.OnnxGraphInfo
import java.io.File

/** Keep the assets/models folder layout, but identify local graphs by their tensor names. */
internal class FunAsrLocalGraphs private constructor(private val paths: Map<String, File>) {
    operator fun get(name: String): File = paths.getValue(name.removeSuffix(".int8.onnx"))

    // Same order as the six sessions in funasr_jni.cpp.
    fun nativePaths() = roles.map { paths.getValue(it).absolutePath.encodeToByteArray() }.toTypedArray()

    companion object {
        private val roles = listOf("audio_encoder", "audio_adaptor", "ctc_decoder",
            "qwen3_embed_tokens", "qwen3_prefill", "qwen3_decode")

        private fun role(graph: OnnxGraphInfo) = with(graph) {
            when {
                accepts("fbank") && "encoder_out" in outputs -> "audio_encoder"
                accepts("encoder_out") && "audio_embeddings" in outputs -> "audio_adaptor"
                accepts("encoder_out") && "ctc_logits" in outputs -> "ctc_decoder"
                accepts("input_ids") && "inputs_embeds" in outputs -> "qwen3_embed_tokens"
                accepts("inputs_embeds", "attention_mask", "position_ids") && "next_token_logits" in outputs ->
                    if ("past_key_0" in inputs) "qwen3_decode" else "qwen3_prefill"
                else -> null
            }
        }

        fun resolve(root: File): FunAsrLocalGraphs {
            val models = File(root, "models")
            if (FunAsrNanoModel.isComplete(root)) {
                return FunAsrLocalGraphs(roles.associateWith { File(models, "$it.int8.onnx") })
            }
            require(LocalAsrFiles.tokenizerReady(File(root, "assets/qwen3-tokenizer")) &&
                File(root, "assets/multilingual.tiktoken").let { it.isFile && it.canRead() && it.length() > 0 }) {
                "Fun-ASR-Nano 目录缺少配套的分词器或 CTC 词表"
            }
            val selected = mutableMapOf<String, File>()
            val candidates = requireNotNull(models.listFiles()) { "请选择包含 assets 和 models 的模型目录" }
            for (file in candidates) {
                if (!file.isFile) continue
                val graph = runCatching { OnnxGraphInfo.read(file) }.getOrNull() ?: continue
                val name = role(graph) ?: continue
                graph.requireWeights(file)
                require(selected.put(name, file) == null) { "存在多个 $name 组件，请将所需模型单独放在一个目录" }
            }
            val missing = roles - selected.keys
            require(missing.isEmpty()) { "Fun-ASR-Nano 缺少兼容组件：${missing.joinToString()}" }
            return FunAsrLocalGraphs(selected)
        }

        fun usable(root: File) = runCatching { resolve(root) }.isSuccess
    }
}
