package com.subtitleedit.util.realtime

import android.content.Context
import android.util.Log
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.AsrModelFiles
import com.subtitleedit.util.asr.SenseVoiceBackend
import java.io.Closeable
import java.util.concurrent.CancellationException

internal val realtimeModel = AsrModelChoice.SENSEVOICE

/** One offline session per language, shared by the previews and completed windows. */
internal class RealtimeAsrRecognizer(
    context: Context,
    val language: String,
) : Closeable {
    private val settings = SettingsManager.getInstance(context)
    private val paths = realtimeModel.paths(settings)
    private val files = AsrModelFiles(
        context.applicationContext, context.contentResolver,
        paths.encoder, paths.decoder, paths.joiner, paths.tokens,
    )
    private val backend = SenseVoiceBackend(
        language = language,
        tokenTimestamps = true,
        provider = SettingsManager.SENSEVOICE_PROVIDER_CPU,
        npuDurationSeconds = null,
    )

    init {
        try {
            require(realtimeModel.isImported(context, paths)) { "请先导入 ${realtimeModel.label} 模型" }
            backend.open(files, onHotwordsPrepared = null, initializeVad = {})
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    fun recognize(window: RealtimeSpeechSegment, isCancelled: () -> Boolean): SenseVoiceText {
        if (window.samples.none { it != 0f }) return SenseVoiceText("")
        val raw = try {
            backend.decodeLiveTokens(window.samples, isCancelled)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("RealtimeASR", "SenseVoice 识别窗口失败", e)
            return SenseVoiceText("")
        }
        return SenseVoiceText.fromResult(window, raw.text, raw.tokens, raw.timestamps)
    }

    override fun close() {
        try {
            backend.close()
        } finally {
            files.close()
        }
    }
}
