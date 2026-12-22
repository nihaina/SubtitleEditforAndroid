package com.subtitleedit

import com.subtitleedit.util.AiApiKeys

/** One reservation per platform for the entire file, including both subtitle stages. */
internal class AutoTranslateFileKeys(
    file: AutoTranslateFileSnapshot,
    val translationProvider: String,
    val punctuationProvider: String,
    load: (String) -> AiApiKeys
) : AutoCloseable {
    private val assignments = buildSet {
        if (file.translationEnabled) add(translationProvider)
        if (file.punctuationEnabled && !file.punctuationPredictionCompleted) add(punctuationProvider)
    }.associateWith(load).mapValues { (provider, keys) -> keys.forFile(file.apiKeyIndices[provider]) }

    val indices get() = assignments.mapNotNull { (provider, keys) ->
        keys.fileIndex?.let { provider to it }
    }.toMap()

    val translation: AiApiKeys get() = assignments.getValue(translationProvider)
    val punctuation: AiApiKeys get() = assignments.getValue(punctuationProvider)

    override fun close() = assignments.values.forEach { it.releaseFile() }
}
