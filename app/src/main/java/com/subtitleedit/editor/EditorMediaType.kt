package com.subtitleedit.editor

import com.subtitleedit.util.FileTypePolicy
import com.subtitleedit.util.FileUtils
import java.io.File

internal enum class EditorMediaType {
    SUBTITLE_ONLY,
    AUDIO,
    VIDEO;

    val hasPlayableMedia: Boolean
        get() = this != SUBTITLE_ONLY

    companion object {
        fun fromFile(file: File): EditorMediaType = when {
            FileUtils.isAudioFile(file) -> AUDIO
            FileTypePolicy.isVideo(file) -> VIDEO
            else -> SUBTITLE_ONLY
        }

        fun fromIntentValue(value: String?): EditorMediaType =
            entries.firstOrNull { it.name == value } ?: SUBTITLE_ONLY
    }
}
