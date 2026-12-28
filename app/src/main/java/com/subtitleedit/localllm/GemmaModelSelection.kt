package com.subtitleedit.localllm

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.subtitleedit.util.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Manual import, completed downloads, reset and model deletion share one model lifecycle. */
internal object GemmaModelSelection {
    private val lock = Mutex()

    suspend fun select(context: Context, uri: Uri?) = withContext(Dispatchers.IO) {
        lock.withLock {
            val settings = SettingsManager.getInstance(context)
            val old = settings.getLlmModelPath()
            if (old.isNotBlank()) {
                LocalLlmEngine.unload()
                LiteRtModelFileResolver.clearCopies(context)
                // The delegate's compiled programs and packed weights belong to this selection.
                File(context.cacheDir, "litertlm").listFiles()?.filter { it.isFile }?.forEach { it.delete() }
            }
            if (uri == null) settings.clearLlmModelPath() else settings.setLlmModelPath(uri.toString())
            if (old.startsWith("content:") && old != uri?.toString()) {
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        Uri.parse(old), Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            Unit
        }
    }
}
