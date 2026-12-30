package com.subtitleedit.util.realtime

import com.subtitleedit.util.TimeUtils
import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The decoder appends only completed audio windows. Export starts after it has drained. */
internal class RealtimeTranscript(private val startedAt: LocalDateTime = LocalDateTime.now()) {
    private data class Line(val startSample: Long, val endSample: Long, val text: String)

    private val lines = mutableListOf<Line>()
    val isEmpty get() = lines.isEmpty()

    fun append(startSample: Long, sampleCount: Int, text: String) {
        if (sampleCount <= 0 || text.isBlank()) return
        val start = startSample.coerceAtLeast(0)
        lines += Line(start, start + sampleCount, text.trim().lineSequence().joinToString(" "))
    }

    fun save(softwareDirectory: File, includeTimes: Boolean): File {
        check(!isEmpty)
        val directory = File(softwareDirectory, "streaming")
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("无法创建目录 ${directory.absolutePath}")

        val name = "实时字幕_${startedAt.format(FILE_TIME)}"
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
                        writer.write("[${time(line.startSample)} - ${time(line.endSample)}] ")
                    }
                    writer.write(line.text)
                    writer.newLine()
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

    private companion object {
        val FILE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)
    }
}
