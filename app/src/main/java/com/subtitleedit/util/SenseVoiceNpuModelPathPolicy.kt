package com.subtitleedit.util

import java.io.File

internal object SenseVoiceNpuModelPathPolicy {
    private fun matches(directory: File, seconds: Int): Boolean {
        val root = directory.parentFile ?: return false
        if (directory.name == SenseVoiceNpuModelImporter.directoryName(seconds) &&
            root.name == "int8-${QnnRuntimeAvailability.VERSION}" && root.parentFile?.name == "sensevoice-qnn"
        ) return true
        return InternalModelExport.senseVoiceKinds.any { it.durationSeconds == seconds && directory.name == it.directoryName }
    }

    fun isObsoleteCache(path: String): Boolean {
        if (path.isEmpty()) return false
        val folder = File(path).parentFile ?: return true
        return ModelDownloader.SENSEVOICE_NPU_DURATIONS.none { matches(folder, it) }
    }

    data class RestoredPair(val seconds: Int, val model: File, val tokens: File)

    /** Rebase only an exact export or local build of this model, duration, SoC and runtime. */
    fun relocateBackupPair(
        model: File, tokens: File, savedSeconds: Int?, managedRoot: File, modelsRoot: File
    ): RestoredPair? {
        val directory = model.parentFile ?: return null
        if (tokens != File(directory, "tokens.txt") || model.name != "model.bin") return null
        val kind = InternalModelExport.senseVoiceKinds.singleOrNull { matches(directory, it.durationSeconds) }
            ?: return null
        val seconds = kind.durationSeconds
        if (savedSeconds != null && seconds != savedSeconds) return null
        val installed = File(managedRoot, SenseVoiceNpuModelImporter.directoryName(seconds))
        val exported = InternalModelExport.directory(modelsRoot, kind)
        for (location in listOf(installed, exported)) {
            val pair = InternalModelExport.completeSenseVoiceFiles(location) ?: continue
            if (SenseVoiceNpuModelImporter.matchesDevice(pair.first, seconds)) {
                return RestoredPair(seconds, pair.first, pair.second)
            }
        }
        return null
    }
}
