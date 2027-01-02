package com.subtitleedit.util.asr

import java.io.File
import java.io.RandomAccessFile

/** Read ONNX names and external tensor references without creating a session or loading weights. */
internal class OnnxGraphInfo private constructor(
    val inputs: Set<String>,
    val outputs: Set<String>,
    private val external: Map<String, Long>,
) {
    fun requireWeights(graph: File): List<File> {
        if (external.isEmpty()) return emptyList()
        val root = graph.canonicalFile.parentFile ?: error("模型目录不可用")
        return external.map { (name, minimum) ->
            val data = File(root, name).canonicalFile
            require(data.toPath().startsWith(root.toPath()) && data != graph.canonicalFile) {
                "外部权重必须位于模型目录内"
            }
            require(data.isFile && data.canRead() && data.length() >= minimum) {
                "缺少或无法读取配套权重 $name，请按模型内记录的相对路径放置"
            }
            data
        }
    }

    fun accepts(vararg names: String) = inputs.containsAll(names.toList())

    companion object {
        private data class Key(val file: File, val length: Long, val modified: Long)
        private val cache = object : LinkedHashMap<Key, OnnxGraphInfo>(32, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, OnnxGraphInfo>) = size > 32
        }

        fun read(file: File): OnnxGraphInfo {
            val key = Key(file, file.length(), file.lastModified())
            require(file.isFile && file.canRead() && key.length > 0) { "模型文件不可读：${file.name}" }
            synchronized(cache) { cache[key]?.let { return it } }
            val info = RandomAccessFile(file, "r").use { parse(OnnxReader(it), key.length) }
            synchronized(cache) { cache[key] = info }
            return info
        }

        private fun parse(reader: OnnxReader, length: Long): OnnxGraphInfo {
            val inputs = mutableSetOf<String>()
            val outputs = mutableSetOf<String>()
            val external = mutableMapOf<String, Long>()
            val graph = reader.message(length, 7) ?: error("文件中没有 ONNX 计算图")
            reader.fields(graph) { field, end ->
                when (field) {
                    5 -> readTensor(reader, end, external)
                    11, 12 -> {
                        val names = if (field == 11) inputs else outputs
                        require(names.size < 4096)
                        reader.message(end, 1)?.let { names += reader.text(it) }
                    }
                }
            }
            require(inputs.isNotEmpty() && outputs.isNotEmpty()) { "未找到 ONNX 输入和输出" }
            return OnnxGraphInfo(inputs, outputs, external)
        }

        private fun readTensor(reader: OnnxReader, end: Long, files: MutableMap<String, Long>) {
            var location: String? = null
            var offset = 0L
            var bytes = 1L
            while (true) {
                val entry = reader.message(end, 13) ?: break
                var key = ""
                var value = ""
                reader.fields(entry) { field, limit ->
                    when (field) {
                        1 -> key = reader.text(limit)
                        2 -> value = reader.text(limit)
                    }
                }
                when (key) {
                    "location" -> location = value
                    "offset" -> offset = value.toLong()
                    "length" -> {
                        val length = value.toLong()
                        require(length >= 0) { "ONNX 外部权重长度无效" }
                        bytes = length.coerceAtLeast(1L)
                    }
                }
            }
            val name = location ?: return
            require(name.isNotBlank() && !File(name).isAbsolute && '\u0000' !in name &&
                '\\' !in name && ".." !in name.split('/') && offset in 0..Long.MAX_VALUE - bytes
            ) { "ONNX 外部权重路径或范围无效" }
            require(files.size < 4096 || name in files)
            files[name] = maxOf(files[name] ?: 0, offset + bytes)
        }
    }
}

/** Small seekable protobuf reader. Length-delimited fields such as raw_data are skipped in O(1). */
internal class OnnxReader(private val file: RandomAccessFile) {
    private val buffer = ByteArray(8192)
    private var start = -1L
    private var count = 0
    var position = 0L
        private set

    fun tag(end: Long): Int {
        val tag = varint(end)
        require(tag in 8..Int.MAX_VALUE.toLong()) { "ONNX 字段无效" }
        return tag.toInt()
    }

    private fun byte(end: Long): Int {
        require(position < end) { "ONNX 文件不完整" }
        if (position < start || position >= start + count) {
            start = position
            file.seek(position)
            count = file.read(buffer)
            require(count > 0) { "ONNX 文件不完整" }
        }
        return buffer[(position++ - start).toInt()].toInt() and 255
    }

    fun varint(end: Long): Long {
        var result = 0L
        for (shift in 0..63 step 7) {
            val byte = byte(end)
            require(shift < 63 || byte <= 1) { "ONNX 数值越界" }
            result = result or ((byte and 127).toLong() shl shift)
            if (byte and 128 == 0) return result
        }
        error("ONNX 数值无效")
    }

    private fun limit(length: Long, end: Long): Long {
        require(length >= 0 && length <= end - position) { "ONNX 字段越界或文件不完整" }
        return position + length
    }

    fun message(end: Long, field: Int, occurrence: Int = 0): Long? {
        var found = 0
        while (position < end) {
            val tag = tag(end)
            if (tag ushr 3 == field) {
                require(tag and 7 == 2) { "ONNX 字段类型错误" }
                val childEnd = limit(varint(end), end)
                if (found++ == occurrence) return childEnd
                position = childEnd
            } else skip(tag, end)
        }
        return null
    }

    fun fields(end: Long, block: (Int, Long) -> Unit) {
        while (position < end) {
            val tag = tag(end)
            if (tag and 7 == 2) {
                val limit = limit(varint(end), end)
                block(tag ushr 3, limit)
                position = limit
            } else skip(tag, end)
        }
    }

    fun text(end: Long): String {
        require(end - position in 0..8192) { "ONNX 字段过长" }
        return ByteArray((end - position).toInt()) { byte(end).toByte() }.decodeToString()
    }

    fun skip(tag: Int, end: Long) {
        when (tag and 7) {
            0 -> varint(end)
            1 -> position = limit(8, end)
            2 -> position = limit(varint(end), end)
            5 -> position = limit(4, end)
            else -> error("不支持的 ONNX 字段")
        }
    }
}
