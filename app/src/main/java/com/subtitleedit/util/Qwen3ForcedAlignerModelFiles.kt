package com.subtitleedit.util

import com.subtitleedit.util.Qwen3ForcedAlignerReleaseDownloader.DATA_SIZE
import com.subtitleedit.util.Qwen3ForcedAlignerReleaseDownloader.GRAPH_NAME
import com.subtitleedit.util.Qwen3ForcedAlignerReleaseDownloader.GRAPH_SIZE
import com.subtitleedit.util.asr.OnnxGraphInfo
import java.io.File
import java.nio.file.Files

/** This export stores external tensors in <graph filename>.data, alongside the graph. */
internal object Qwen3ForcedAlignerModelFiles {
    const val DIRECTORY_NAME = "qwen3-forced-aligner-int8-v1.2.0"
    const val TOKENIZER_NAME = "qwen3-forced-aligner-tokenizer-v1.2.0"

    fun sharedTokenizerDirectory(modelsRoot: File): File = File(modelsRoot, TOKENIZER_NAME)

    fun tokenizerForAlignment(selected: File?, modelsRoot: File): File? =
        selected?.takeIf(QwenHuggingFaceTokenizer::hasRequiredFiles)
            ?: sharedTokenizerDirectory(modelsRoot).takeIf(QwenHuggingFaceTokenizer::hasRequiredFiles)

    fun hasSharedTokenizer(modelsRoot: File): Boolean =
        QwenHuggingFaceTokenizer.hasRequiredFiles(sharedTokenizerDirectory(modelsRoot))

    fun findCompleteGraph(directory: File): File? = directory.listFiles()
        ?.firstOrNull { it.name.endsWith(".onnx", ignoreCase = true) && isComplete(it) }

    fun isConfigured(graph: File?, privateFilesDirectory: File): Boolean =
        isUsable(graph) && runCatching {
            !graph!!.canonicalFile.toPath().startsWith(privateFilesDirectory.canonicalFile.toPath())
        }.getOrDefault(false)

    fun configuredGraph(savedGraph: File?, privateFilesDirectory: File): File? =
        savedGraph?.takeIf { isConfigured(it, privateFilesDirectory) }

    fun graphName(names: List<String>): String {
        require(names.size == 2 && names.distinct().size == 2) {
            "请同时选择一个 .onnx 模型和一个配套的 .onnx.data 权重文件（共两个）"
        }
        require(names.all { it.isNotBlank() && it != "." && it != ".." &&
            it.none { ch -> ch == '/' || ch == '\\' || ch == ':' || ch == '\u0000' }
        }) { "模型文件名无效，请保留导出时的原始文件名" }
        val graph = names.singleOrNull { it.endsWith(".onnx", ignoreCase = true) }
        require(graph != null && names.contains("$graph.data")) {
            "请选择同次导出的 .onnx 与同名 .onnx.data 文件，并保留原始文件名"
        }
        return graph
    }

    /** Local graphs may embed the weights or refer to one or more files with arbitrary names. */
    fun externalFiles(graph: File): List<File> {
        val info = OnnxGraphInfo.read(graph)
        require(info.accepts("input_ids", "input_features", "attention_mask", "feature_attention_mask") &&
            "logits" in info.outputs) { "所选文件不是兼容的 Qwen3 强制对齐模型" }
        return info.requireWeights(graph)
    }

    fun select(files: List<File>): File {
        val graph = files.singleOrNull { file ->
            runCatching {
                val info = OnnxGraphInfo.read(file)
                info.accepts("input_features", "input_ids") && "logits" in info.outputs
            }.getOrDefault(false)
        } ?: error("请选择一个兼容的对齐模型，可同时选择它引用的权重文件")
        val external = externalFiles(graph)
        require(files.all { it == graph || it.canonicalFile in external }) { "所选权重与对齐模型不匹配" }
        return graph
    }

    fun isUsable(graph: File?): Boolean = graph != null &&
        (isComplete(graph) || runCatching { externalFiles(graph) }.isSuccess)

    fun weights(graph: File): List<File> = if (isComplete(graph)) listOf(dataFile(graph))
        else runCatching { externalFiles(graph) }.getOrDefault(emptyList())

    fun dataFile(graph: File): File = File(graph.parentFile, "${graph.name}.data")

    fun isComplete(graph: File?): Boolean = graph != null &&
        graph.name == GRAPH_NAME && graph.isFile && graph.canRead() && graph.length() == GRAPH_SIZE &&
        !Files.isSymbolicLink(graph.toPath()) && dataFile(graph).let {
            it.isFile && it.canRead() && it.length() == DATA_SIZE && !Files.isSymbolicLink(it.toPath())
        }
}
