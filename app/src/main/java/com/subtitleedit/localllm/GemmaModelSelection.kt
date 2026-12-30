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

    suspend fun switchProvider(context: Context, npu: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            val settings = SettingsManager.getInstance(context)
            if (settings.isLlmNpuEnabled() != npu) {
                LocalLlmEngine.unload()
                settings.setLlmNpuEnabled(npu)
            }
        }
    }

    suspend fun select(
        context: Context, uri: Uri?,
        npu: Boolean = SettingsManager.getInstance(context).isLlmNpuEnabled(),
        optionId: String? = null,
    ) = withContext(Dispatchers.IO) {
        lock.withLock {
            val settings = SettingsManager.getInstance(context)
            val old = settings.getLlmModelPath(npu)
            val other = settings.getLlmModelPath(!npu)
            if (old.isNotBlank() && npu == settings.isLlmNpuEnabled()) {
                LocalLlmEngine.unload()
                LiteRtModelFileResolver.clearCopies(context)
                // The delegate's compiled programs and packed weights belong to this selection.
                File(context.cacheDir, "litertlm").listFiles()?.filter { it.isFile }?.forEach { it.delete() }
            }
            if (uri == null) settings.clearLlmModelPath(npu) else settings.setLlmModelPath(uri.toString(), npu, optionId)
            if (old.startsWith("content:") && old != uri?.toString() && old != other) {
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
