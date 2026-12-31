package com.subtitleedit.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.subtitleedit.R
import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.OnlinePageTranslation
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.util.realtime.GemmaCaptionTranslator
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import com.subtitleedit.util.realtime.RealtimeCaptionTranslation
import com.subtitleedit.util.realtime.RealtimeSpeechBuffer
import com.subtitleedit.util.realtime.RealtimeSpeechStream
import com.subtitleedit.util.realtime.RealtimeTranscript
import com.subtitleedit.util.realtime.captionTranslationScope
import com.subtitleedit.util.realtime.realtimeModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Captures a live audio source and previews SenseVoice recognition. */
class RealtimeSubtitleService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stopping = AtomicBoolean(false)
    private val preferences by lazy { RealtimeSubtitlePreferences(this) }
    @Volatile private lateinit var options: RealtimeSubtitleOptions
    private lateinit var overlay: RealtimeSubtitleFloatingWindow
    private var sessionJob: kotlinx.coroutines.Job? = null
    private var source = SOURCE_SYSTEM
    private var projection: MediaProjection? = null
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() = requestStop()
    }
    private var transcript = RealtimeTranscript()
    private var hasCaption = false
    private var warmup: kotlinx.coroutines.Job? = null
    private val gemma = GemmaCaptionTranslator(this)
    private val translationScope = scope.captionTranslationScope(
        selectedEngine = { if (::options.isInitialized) options.translation.engine else null },
        unloadGemma = gemma::unloadRealtime,
    )
    private val captions = RealtimeCaptionTranslation(
        scope = translationScope,
        translate = { text, selection, partial ->
            when (val engine = selection.engine) {
                is GemmaCaptionEngine -> gemma.translate(text, selection, partial)
                is PageTranslationEngine -> OnlinePageTranslation.translateCaption(
                    this, text, PageTranslationOptions(selection.source, selection.target, engine),
                )
            }
        },
        publish = { index, line ->
            transcript.onCaption(index, line)
            hasCaption = index > 0 || line.original.isNotEmpty()
            overlay.updateCaption(index, line, options)
            if (!hasCaption) renderStatus(getString(statusText(source)))
        },
        report = { issue ->
            val message = if (options.translation.engine is GemmaCaptionEngine) {
                getString(R.string.realtime_subtitle_gemma_unavailable)
            } else getString(R.string.realtime_subtitle_translation_issue, getString(issue.message))
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        },
    )

    override fun onCreate() {
        super.onCreate()
        overlay = RealtimeSubtitleFloatingWindow(
            context = this,
            initialPlacement = preferences.placement,
            onPlacementChanged = { preferences.placement = it },
            onStop = ::requestStop,
            onOptionsChanged = { updated ->
                if (updated.translation.enabled && updated.translation.engine == PageTranslationEngine.BAIDU &&
                    !OnlinePageTranslation.isBaiduConfigured(this)
                ) {
                    Toast.makeText(this, R.string.page_translation_baidu_credentials_required, Toast.LENGTH_LONG).show()
                    return@RealtimeSubtitleFloatingWindow
                }
                if (options.language != updated.language || options.translationOptions() != updated.translationOptions()) {
                    captions.reset()
                    overlay.startTranslationAt(captions.nextIndex)
                    if (options.translation.engine != updated.translation.engine ||
                        options.translation.enabled != updated.translation.enabled
                    ) warmUpTranslation(updated)
                }
                options = updated
                preferences.options = updated
                if (hasCaption) overlay.refresh(options) else renderStatus(currentText)
            },
        )
    }

    private fun warmUpTranslation(value: RealtimeSubtitleOptions) {
        warmup?.cancel()
        val engine = value.translationOptions()?.engine as? GemmaCaptionEngine ?: return
        warmup = translationScope.launch {
            try {
                gemma.prepare(engine)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The first real turn retries loading and reports failure without stopping ASR.
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            requestStop()
            return START_NOT_STICKY
        }
        if (stopping.get() || sessionJob?.isActive == true) return START_NOT_STICKY
        if (!transcript.isEmpty) {
            requestStop()
            return START_NOT_STICKY
        }

        source = intent?.getStringExtra(EXTRA_SOURCE)?.takeIf { it == SOURCE_MICROPHONE } ?: SOURCE_SYSTEM
        startAsForeground(source)
        options = preferences.options
        transcript = RealtimeTranscript()
        renderStatus(getString(R.string.realtime_subtitle_loading_model, realtimeModel.label))

        val resultCode = intent?.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, 0) ?: 0
        val projectionData = intent?.parcelableIntentExtra(EXTRA_PROJECTION_DATA)
        sessionJob = scope.launch {
            runCatching { runSession(source, resultCode, projectionData) }
                .onFailure { error ->
                    warmup?.cancel()
                    captions.reset()
                    if (!stopping.get()) renderStatus(getString(R.string.realtime_subtitle_error, error.message.orEmpty()))
                }
                .also { sessionJob = null }
        }
        return START_NOT_STICKY
    }

    private fun requestStop() {
        if (!stopping.compareAndSet(false, true)) return
        overlay.beginFinishing()
        scope.launch {
            // Let capture flush the last window and close its channel. Cancelling the job here
            // would lose both the last utterance and any queued final decodes.
            val job = sessionJob
            if (job != null) {
                renderStatus(getString(R.string.realtime_subtitle_finishing))
                job.join()
                captions.finish()
            }
            // Keep the service scope alive through the save decision and any retries.
            translationScope.cancel()
            if (transcript.isEmpty) {
                Toast.makeText(this@RealtimeSubtitleService, R.string.realtime_subtitle_empty, Toast.LENGTH_SHORT).show()
                stopSelf()
            } else {
                promptSave()
            }
        }
    }

    private fun promptSave(error: String? = null) {
        updateSavingNotification(R.string.realtime_subtitle_save_title)
        val shown = overlay.askToSave(
            error, transcript.hasTranslations, transcript.defaultFileName, ::stopSelf, ::saveTranscript,
        )
        if (!shown) {
            Toast.makeText(this, R.string.realtime_subtitle_overlay_permission_required, Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private fun saveTranscript(fileName: String, includeTimes: Boolean, includeTranslations: Boolean) {
        options = options.copy(includeTimes = includeTimes)
        preferences.options = options
        updateSavingNotification(R.string.realtime_subtitle_saving)
        scope.launch {
            val file = try {
                withContext(Dispatchers.IO) {
                    val directory = SettingsManager.getInstance(this@RealtimeSubtitleService).getSoftwareDirectory()
                    transcript.save(directory, includeTimes, includeTranslations, fileName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                promptSave(e.message.orEmpty())
                return@launch
            }
            val message = getString(R.string.realtime_subtitle_saved, file.name)
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private suspend fun runSession(source: String, resultCode: Int, projectionData: Intent?) {
        try {
            projection = createProjectionIfNeeded(source, resultCode, projectionData)
            projection?.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
            val recorder = createAudioRecord(source, projection)
            val stream = RealtimeSpeechStream()
            try {
                coroutineScope {
                    launch(Dispatchers.IO) { captureAudio(recorder, stream) }
                    launch(Dispatchers.Default) {
                        stream.recognize(
                            context = this@RealtimeSubtitleService,
                            language = { options.language.label },
                            stopping = stopping::get,
                            onReady = {
                                withContext(Dispatchers.Main.immediate) {
                                    if (!stopping.get()) {
                                        warmUpTranslation(options)
                                        if (!hasCaption) renderStatus(getString(statusText(source)))
                                    }
                                }
                            },
                        ) { text, final, language ->
                            withContext(Dispatchers.Main.immediate) {
                                val currentLanguage = language == options.language.label
                                if (final != null) {
                                    // accept() may synchronously reuse a translation from the last preview.
                                    transcript.append(final.start, final.sampleCount, text,
                                        captions.nextIndex.takeIf { currentLanguage })
                                }
                                if ((!stopping.get() || final != null) && currentLanguage) {
                                    captions.accept(text, final != null, options.translationOptions())
                                }
                            }
                        }
                    }
                }
            } finally {
                recorder.stopSafely()
                recorder.release()
            }
        } finally {
            projection?.unregisterCallback(projectionCallback)
            projection?.stop()
            projection = null
        }
    }

    private suspend fun captureAudio(recorder: AudioRecord, stream: RealtimeSpeechStream) {
        val pcm = ShortArray(RealtimeSpeechBuffer.WINDOW_SIZE)
        recorder.startRecording()
        try {
            while (currentCoroutineContext().isActive && !stopping.get()) {
                val count = recorder.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                if (count <= 0 && stopping.get()) break
                if (count < 0) error(getString(R.string.realtime_subtitle_audio_init_failed))
                if (count == 0) continue
                stream.accept(FloatArray(count) { index -> pcm[index] / 32768f })
            }
        } finally {
            recorder.stopSafely()
            if (currentCoroutineContext().isActive) stream.finish()
        }
    }

    private fun createProjectionIfNeeded(source: String, resultCode: Int, data: Intent?): MediaProjection? {
        if (source != SOURCE_SYSTEM) return null
        require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { getString(R.string.realtime_subtitle_system_audio_unsupported) }
        require(resultCode != 0 && data != null) { getString(R.string.realtime_subtitle_projection_required) }
        val manager = getSystemService(MediaProjectionManager::class.java)
        return manager.getMediaProjection(resultCode, data)
            ?: error(getString(R.string.realtime_subtitle_projection_required))
    }

    @Suppress("MissingPermission")
    private fun createAudioRecord(source: String, projection: MediaProjection?): AudioRecord {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).takeIf { it > 0 } ?: SAMPLE_RATE
        val builder = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes((minBuffer * 2).coerceAtLeast(SAMPLE_RATE))
        if (source == SOURCE_SYSTEM) {
            val capture = AudioPlaybackCaptureConfiguration.Builder(requireNotNull(projection))
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            builder.setAudioPlaybackCaptureConfig(capture)
        } else {
            builder.setAudioSource(MediaRecorder.AudioSource.MIC)
        }
        return builder.build().also {
            check(it.state == AudioRecord.STATE_INITIALIZED) { getString(R.string.realtime_subtitle_audio_init_failed) }
        }
    }

    private var currentText = ""

    private fun renderStatus(text: String) {
        hasCaption = false
        currentText = text
        overlay.render(text, options, listening = text == getString(statusText(source)))
    }

    private fun updateSavingNotification(message: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.areNotificationsEnabled()) {
            manager.notify(NOTIFICATION_ID, notification(message).build())
        }
    }

    private fun notification(message: Int) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_speech_to_subtitle)
        .setContentTitle(getString(R.string.realtime_subtitle_title))
        .setContentText(getString(message))
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)

    private fun startAsForeground(source: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.realtime_subtitle_title), NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RealtimeSubtitleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = notification(statusText(source))
            .addAction(R.drawable.ic_stop, getString(R.string.realtime_subtitle_stop), stopIntent)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            val type = if (source == SOURCE_SYSTEM) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun statusText(source: String): Int = if (source == SOURCE_SYSTEM) {
        R.string.realtime_subtitle_listening_system
    } else {
        R.string.realtime_subtitle_listening_microphone
    }

    override fun onDestroy() {
        stopping.set(true)
        sessionJob?.cancel()
        scope.cancel()
        projection?.stop()
        overlay.hide()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun AudioRecord.stopSafely() {
        runCatching {
            if (recordingState == AudioRecord.RECORDSTATE_RECORDING) stop()
        }
    }

    private fun Intent.parcelableIntentExtra(key: String): Intent? {
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(key, Intent::class.java) else getParcelableExtra(key)
    }

    companion object {
        const val ACTION_STOP = "com.subtitleedit.realtime.STOP"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_PROJECTION_RESULT_CODE = "projectionResultCode"
        const val EXTRA_PROJECTION_DATA = "projectionData"
        const val SOURCE_SYSTEM = "system"
        const val SOURCE_MICROPHONE = "microphone"
        private const val CHANNEL_ID = "realtime_subtitle"
        private const val NOTIFICATION_ID = 4301
        private const val SAMPLE_RATE = ASR_SAMPLE_RATE
    }
}
