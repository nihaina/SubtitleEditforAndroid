package com.subtitleedit.util

import android.os.Build
import android.os.Environment
import java.io.File

internal object AndroidDirectoryPolicy {
    // Skip automatic counts, watches and recursive scans. A user-initiated listing
    // can still succeed for the entries Android makes visible to this application.
    fun isRestricted(file: File, isDirectory: Boolean = true): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !isDirectory) return false
        if (!file.name.equals("data", ignoreCase = true) &&
            !file.name.equals("obb", ignoreCase = true)) return false
        val android = file.parentFile ?: return false
        if (!android.name.equals("Android", ignoreCase = true)) return false

        val volume = android.parentFile ?: return false
        val primary = Environment.getExternalStorageDirectory()
        return volume == primary || volume.parent == "/storage" ||
            FilePathPolicy.canonicalOrAbsolute(volume) == FilePathPolicy.canonicalOrAbsolute(primary)
    }
}
