package com.subtitleedit.util

import com.subtitleedit.util.asr.OnnxReader
import java.io.File
import java.io.RandomAccessFile

/** Reads the decoder value_0 sequence length from [heads, sequence, head_dim].
 * Seek over graph nodes and weights: never create a second ORT session or load model bytes.
 * Schema: ONNX ModelProto.graph -> GraphProto.input -> ValueInfoProto.type -> tensor shape.
 */
internal object Qwen3AsrModelBudget {
    /** Use a bounded KV budget on mobile for dynamic-cache exports. */
    const val DEFAULT_DYNAMIC_CACHE_LENGTH = 1024

    fun readCacheLength(decoder: File): Int = RandomAccessFile(decoder, "r").use { file ->
        val reader = OnnxReader(file)
        val graph = reader.message(file.length(), 7) ?: error("Qwen decoder 缺少 ONNX graph")
        val input = reader.message(graph, 11, occurrence = 4)
            ?: error("Qwen decoder 缺少第五个 KV cache 输入")
        val type = reader.message(input, 2) ?: error("Qwen decoder KV cache 缺少类型")
        val tensor = reader.message(type, 1) ?: error("Qwen decoder KV cache 不是 tensor")
        val shape = reader.message(tensor, 2) ?: error("Qwen decoder KV cache 缺少 shape")
        val dimension = reader.message(shape, 1, occurrence = 1)
            ?: error("Qwen decoder KV cache 缺少序列维度")
        var value: Long? = null
        while (reader.position < dimension) {
            val tag = reader.tag(dimension)
            when (tag) {
                8 -> value = reader.varint(dimension) // Dimension.dim_value
                18 -> { reader.skip(tag, dimension); value = null } // symbolic dimension
                else -> reader.skip(tag, dimension)
            }
        }
        // Dynamic/non-positive dimensions use the configured length.
        value?.takeIf { it > 0 }?.let {
            require(it <= Int.MAX_VALUE) { "Qwen decoder KV cache 长度超出支持范围" }
            it.toInt()
        } ?: DEFAULT_DYNAMIC_CACHE_LENGTH
    }
}
