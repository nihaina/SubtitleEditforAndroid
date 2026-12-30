package com.subtitleedit.util

import java.io.File

internal object SenseVoiceNpuModelPathPolicy {
    private val durationPattern = Regex("""(?<![0-9])([0-9]+)(?:-|_| |%20)seconds""", RegexOption.IGNORE_CASE)
    private val versionedCache = Regex(
        """/(?:files/models/sensevoice-qnn/([0-9.]+)/(?:5|8|10)s-[a-f0-9]{16}|sensevoice-npu-(?:5|8|10)s-bin-([0-9.]+))/(?:model[.]bin|tokens[.]txt)$"""
    )

    /** Only the app's own versioned BIN pairs are tied to a specific QAIRT release. */
    fun isObsoleteCache(path: String): Boolean {
        val match = versionedCache.find(path) ?: return false
        return match.groupValues[1].ifEmpty { match.groupValues[2] } != QnnRuntimeAvailability.VERSION
    }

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

    data class RestoredPair(val seconds: Int, val model: File, val tokens: File)

    /** An installed context is app-private: its absolute URI is not portable across installs.
     * Only relocate recognized model *pairs*. Never substitute a model of another duration or
     * switch a fingerprinted custom import to the most recent import of the same duration. */
    fun relocateBackupPair(
        model: File, tokens: File, savedSeconds: Int?, managedRoot: File, modelsRoot: File
    ): RestoredPair? {
        val directory = model.parentFile ?: return null
        if (tokens.parentFile != directory || tokens.name != "tokens.txt") return null
        val privateRoot = directory.parentFile?.parentFile
        val identity = Regex("""(5|8|10)s-[0-9a-f]{16}""").matchEntire(directory.name)
        val fingerprinted = model.name == "model.bin" && identity != null &&
            privateRoot?.name == "sensevoice-qnn" && privateRoot.parentFile?.name == "models" &&
            privateRoot.parentFile?.parentFile?.name == "files"
        val catalog = ModelDownloader.SENSEVOICE_NPU_MODELS.firstOrNull { it.directoryName == directory.name }
        val exportKind = InternalModelExport.senseVoiceKinds.firstOrNull { it.directoryName == directory.name }
        val seconds = when {
            fingerprinted -> identity!!.groupValues[1].toInt()
            model.name == "libmodel.so" && catalog != null -> catalog.durationSeconds ?: return null
            model.name == "model.bin" && exportKind != null -> exportKind.durationSeconds
            else -> return null
        }
        if (savedSeconds != null && seconds != savedSeconds) return null
        val files = if (fingerprinted) {
            InternalModelExport.completeSenseVoiceFiles(File(managedRoot, directory.name))
        } else {
            val kind = InternalModelExport.senseVoiceKinds.single { it.durationSeconds == seconds }
            InternalModelExport.completeSenseVoiceFiles(InternalModelExport.directory(modelsRoot, kind))
                ?: findLatestCompleteModel(managedRoot, seconds)
        } ?: return null
        return if (files.first.canRead() && files.second.canRead()) RestoredPair(seconds, files.first, files.second)
        else null
    }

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
