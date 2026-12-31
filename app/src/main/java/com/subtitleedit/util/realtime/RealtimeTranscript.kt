package com.subtitleedit.util.realtime

import com.subtitleedit.model.FileBrowserOrder
import com.subtitleedit.util.TimeUtils
import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Main-thread capture and translation callbacks finish before export starts on IO. */
internal class RealtimeTranscript(private val startedAt: LocalDateTime = LocalDateTime.now()) {
    private class Line(val startSample: Long, val endSample: Long, val text: String) {
        var translation: String? = null
    }

    private val lines = mutableListOf<Line>()
    private val awaiting = mutableMapOf<Int, Line>()
    val defaultFileName get() = "实时字幕_${startedAt.format(FILE_TIME)}"
    val isEmpty get() = lines.isEmpty()
    var hasTranslations = false
        private set

    fun append(startSample: Long, sampleCount: Int, text: String, captionIndex: Int? = null) {
        if (sampleCount <= 0 || text.isBlank()) return
        val start = startSample.coerceAtLeast(0)
        val line = Line(start, start + sampleCount, text.singleLine())
        lines += line
        // A language change can leave a transcript line without a corresponding overlay row.
        if (captionIndex != null) awaiting[captionIndex] = line
    }

    fun onCaption(index: Int, caption: RealtimeCaption) {
        if (caption.pending) return
        val line = awaiting.remove(index) ?: return
        val translation = caption.translated?.singleLine() ?: return
        if (translation.isBlank() || translation == line.text || caption.original.singleLine() != line.text) return
        line.translation = translation
        hasTranslations = true
    }

    private fun String.singleLine() = trim().lineSequence().joinToString(" ")

    fun save(
        softwareDirectory: File,
        includeTimes: Boolean,
        includeTranslations: Boolean = false,
        fileName: String = defaultFileName,
    ): File {
        check(!isEmpty)
        fileNameError(fileName)?.let { throw IllegalArgumentException(it) }
        val name = baseName(fileName)
        val directory = File(softwareDirectory, "streaming")
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("无法创建目录 ${directory.absolutePath}")

        var suffix = 0
        var file: File
        do {
            file = File(directory, if (suffix == 0) "$name.txt" else "${name}_$suffix.txt")
            suffix++
        } while (!file.createNewFile())

        try {
            file.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (line in lines) {
                    if (includeTimes) {
                        writer.write("[${time(line.startSample)} - ${time(line.endSample)}]")
                        writer.newLine()
                    }
                    writer.write(line.text)
                    writer.newLine()
                    if (includeTranslations) {
                        line.translation?.let { translation ->
                            writer.write(translation)
                            writer.newLine()
                        }
                    }
                }
            }
            return file
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    private fun time(sample: Long): String =
        TimeUtils.formatForInput(sample * 1000L / ASR_SAMPLE_RATE).dropLast(2)

    companion object {
        private val FILE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)

        private fun baseName(input: String): String {
            val name = input.trim()
            return if (name.endsWith(".txt", ignoreCase = true)) name.dropLast(4).trimEnd() else name
        }

        fun fileNameError(input: String): String? {
            val name = baseName(input)
            FileBrowserOrder.validateName(name)?.let { return it }
            if (name.any { it.isISOControl() }) return "名称不能包含控制字符"
            if ("$name.txt".toByteArray(Charsets.UTF_8).size > 255) return "文件名过长，请缩短后再保存"
            return null
        }
    }
}
