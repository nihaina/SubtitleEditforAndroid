package com.subtitleedit.util.asr

import com.subtitleedit.util.AsrModelChoice
import java.io.File

internal enum class AsrPart { ENCODER, DECODER, JOINER, TOKENS }

/** A user's explicit selection can span directories. Only an ONNX graph's own external
 * tensors have to stay at the relative locations stored in that graph. */
internal data class LocalAsrFiles(
    val encoder: File? = null,
    val decoder: File? = null,
    val joiner: File? = null,
    val tokens: File? = null,
) {
    fun with(part: AsrPart, file: File) = when (part) {
        AsrPart.ENCODER -> copy(encoder = file)
        AsrPart.DECODER -> copy(decoder = file)
        AsrPart.JOINER -> copy(joiner = file)
        AsrPart.TOKENS -> copy(tokens = file)
    }

    fun requireComplete(choice: AsrModelChoice): LocalAsrFiles {
        val model = requireNotNull(encoder) { "请选择模型文件" }
        val vocabulary = requireNotNull(tokens) { "请选择词表或分词器目录" }
        val graph = requirePart(choice, AsrPart.ENCODER, model)
        requirePart(choice, AsrPart.TOKENS, vocabulary)
        if (choice == AsrModelChoice.SENSEVOICE) return this
        if (choice == AsrModelChoice.PARAKEET_CTC && decoder == null && joiner == null) return this
        if (choice == AsrModelChoice.PARAKEET_CTC) {
            require("encoded" in requireNotNull(graph).outputs) { "此编码器仅支持 CTC，请勿搭配 TDT 组件" }
        }
        requirePart(choice, AsrPart.DECODER, requireNotNull(decoder) { "请选择 Decoder" })
        requirePart(choice, AsrPart.JOINER, requireNotNull(joiner) {
            if (choice.variant != null) "请选择 Conv Frontend" else "请选择 Joiner"
        })
        return this
    }

    companion object {
        fun tokenizerReady(folder: File?) = folder != null && folder.isDirectory &&
            listOf("merges.txt", "vocab.json").all {
                val file = File(folder, it)
                file.isFile && file.canRead() && file.length() > 0
            }

        private fun isVocabulary(file: File): Boolean {
            if (!file.isFile || !file.canRead() || file.length() == 0L) return false
            // Only sample the first row here. SpeechVocabulary checks every ID at session creation.
            val prefix = ByteArray(4096)
            val n = file.inputStream().use { it.read(prefix) }
            return n > 0 && String(prefix, 0, n, Charsets.UTF_8)
                .substringBefore('\n').trimEnd().endsWith(" 0")
        }

        fun requirePart(choice: AsrModelChoice, part: AsrPart, file: File): OnnxGraphInfo? {
            if (part == AsrPart.TOKENS) {
                if (choice.variant != null) {
                    require(tokenizerReady(file)) { "请选择包含 vocab.json 和 merges.txt 的分词器目录" }
                } else {
                    require(isVocabulary(file)) { "请选择每行包含词元和编号的词表文件" }
                }
                return null
            }
            val info = OnnxGraphInfo.read(file)
            require(matches(choice, part, info)) { "${file.name} 的输入或输出与所选模型组件不匹配" }
            info.requireWeights(file)
            return info
        }

        private fun matches(choice: AsrModelChoice, part: AsrPart, graph: OnnxGraphInfo): Boolean = with(graph) {
            when {
                choice == AsrModelChoice.SENSEVOICE -> part == AsrPart.ENCODER &&
                    accepts("x", "x_length", "language", "text_norm") && "logits" in outputs
                choice.variant != null -> when (part) {
                    AsrPart.ENCODER -> accepts("features") && "audio" in outputs
                    AsrPart.DECODER -> accepts("input_ids", "audio", "indexes", "key_0", "value_0") &&
                        "logits" in outputs && "next_key_0" in outputs
                    AsrPart.JOINER -> accepts("chunks", "length") && "features" in outputs
                    else -> false
                }
                else -> when (part) {
                    AsrPart.ENCODER -> accepts("audio") &&
                        (if (choice == AsrModelChoice.PARAKEET_CTC) "ctc_logits" else "encoded") in outputs
                    AsrPart.DECODER -> accepts("token", "s0", "s1") &&
                        outputs.containsAll(listOf("prediction", "next0", "next1"))
                    AsrPart.JOINER -> accepts("encoder", "prediction") && "scores" in outputs
                    else -> false
                }
            }
        }

        /** Inspect the actual graph ports. A folder containing multiple variants is ambiguous. */
        fun fromDirectory(choice: AsrModelChoice, folder: File): LocalAsrFiles {
            val entries = requireNotNull(folder.listFiles()) { "无法读取模型目录" }
            val graphs = entries.mapNotNull { file ->
                if (!file.isFile) return@mapNotNull null
                runCatching { file to OnnxGraphInfo.read(file) }.getOrNull()
            }
            fun pick(part: AsrPart): File? {
                val found = graphs.filter { matches(choice, part, it.second) }
                require(found.size <= 1) { "目录中存在多个匹配的模型，请分别选择组件" }
                return found.singleOrNull()?.first
            }
            val vocab = if (choice.variant != null) {
                folder.takeIf(::tokenizerReady) ?: entries.filter { it.isDirectory }.singleOrNull(::tokenizerReady)
            } else {
                entries.singleOrNull { it.name.equals("tokens.txt", true) && isVocabulary(it) }
                    ?: entries.singleOrNull(::isVocabulary)
            }
            return LocalAsrFiles(
                pick(AsrPart.ENCODER), pick(AsrPart.DECODER), pick(AsrPart.JOINER), vocab
            ).requireComplete(choice)
        }
    }
}
