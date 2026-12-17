package com.subtitleedit.util

import java.io.File

internal object SenseVoiceNpuModelPathPolicy {
    private val durationPattern = Regex("""(?<![0-9])([0-9]+)(?:-|_| |%20)seconds""", RegexOption.IGNORE_CASE)

    fun detectDuration(identity: String): Int? =
        durationPattern.findAll(identity).mapNotNull { it.groupValues[1].toIntOrNull() }
            .firstOrNull { it in ModelDownloader.SENSEVOICE_NPU_DURATIONS }

    fun isContextBinarySelection(path: String): Boolean {
        val normalized = path.substringBefore('?').substringBefore('#').replace('\\', '/')
        return normalized.substringAfterLast('/').endsWith(".bin", ignoreCase = true)
    }

    fun isInside(root: File, candidate: File): Boolean = runCatching {
        candidate.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())
    }.getOrDefault(false)

    fun findLatestCompleteModel(root: File, durationSeconds: Int): Pair<File, File>? {
        if (durationSeconds !in ModelDownloader.SENSEVOICE_NPU_DURATIONS) return null
        return root.listFiles()
            ?.asSequence()
            ?.filter { it.isDirectory && it.name.startsWith("${durationSeconds}s-") }
            ?.mapNotNull { directory ->
                val contextBinary = File(directory, "model.bin")
                val tokens = File(directory, "tokens.txt")
                if (
                    contextBinary.isFile && contextBinary.length() > 0L &&
                    tokens.isFile && tokens.length() > 0L
                ) {
                    contextBinary to tokens
                } else {
                    null
                }
            }
            ?.maxByOrNull { (contextBinary, tokens) ->
                maxOf(contextBinary.lastModified(), tokens.lastModified())
            }
    }
}
