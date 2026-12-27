package com.subtitleedit.player

import android.app.Notification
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
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeechSegment
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.subtitleedit.R
import com.subtitleedit.RealtimeSubtitleActivity
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.AsrModelFiles
import com.subtitleedit.util.realtime.RealtimeSenseVoiceRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Captures a live audio source, segments it with Silero VAD and renders SenseVoice text. */
class RealtimeSubtitleService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stopping = AtomicBoolean(false)
    private val preferences by lazy { PlayerPreferences.getInstance(this) }
    private lateinit var overlay: RealtimeSubtitleFloatingWindow
    private var sessionJob: kotlinx.coroutines.Job? = null
    private var source = SOURCE_SYSTEM
    private var projection: MediaProjection? = null

    override fun onCreate() {
        super.onCreate()
        overlay = RealtimeSubtitleFloatingWindow(
            context = this,
            initialPosition = preferences.floatingSubtitlePosition,
            onPositionChanged = { preferences.floatingSubtitlePosition = it },
            onStop = ::stopSelf,
            onFontSizeDelta = { delta ->
                val style = preferences.floatingSubtitleStyle
                preferences.floatingSubtitleStyle = style.copy(fontSize = style.fontSize + delta)
                renderStatus(currentText)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (sessionJob?.isActive == true) return START_NOT_STICKY

        source = intent?.getStringExtra(EXTRA_SOURCE)?.takeIf { it == SOURCE_MICROPHONE } ?: SOURCE_SYSTEM
        startAsForeground(source)
        stopping.set(false)
        renderStatus(getString(statusText(source)))

        val resultCode = intent?.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, 0) ?: 0
        val projectionData = intent?.parcelableIntentExtra(EXTRA_PROJECTION_DATA)
        sessionJob = scope.launch {
            runCatching { runSession(source, resultCode, projectionData) }
                .onFailure { error ->
                    if (!stopping.get()) renderStatus(getString(R.string.realtime_subtitle_error, error.message.orEmpty()))
                }
                .also { sessionJob = null }
        }
        return START_NOT_STICKY
    }

    private suspend fun runSession(source: String, resultCode: Int, projectionData: Intent?) {
        val settings = SettingsManager.getInstance(this)
        val provider = settings.getSenseVoiceProvider()
        val modelPath = settings.getSenseVoiceModelPath(provider)
        val tokensPath = settings.getSenseVoiceTokensPath(provider)
        val engine = RealtimeSenseVoiceRecognizer(
            context = this,
            contentResolver = contentResolver,
            modelPath = modelPath,
            tokensPath = tokensPath,
            provider = provider,
            npuDurationSeconds = settings.getSenseVoiceNpuDurationSeconds(),
        )
        var vadFiles: AsrModelFiles? = null
        val vad = try {
            createVad(settings).also { vadFiles = it.second }
        } catch (error: Exception) {
            engine.close()
            throw error
        }
        val detector = vad.first
        val projection = createProjectionIfNeeded(source, resultCode, projectionData)
        this.projection = projection
        val recorder = try {
            createAudioRecord(source, projection)
        } catch (error: Exception) {
            projection?.stop()
            detector.release()
            vadFiles?.close()
            engine.close()
            throw error
        }
        val segments = Channel<SpeechSegment>(capacity = 8)
        val partialSpeech = PartialSpeechBuffer()
        try {
            coroutineScope {
                val captureJob = launch(Dispatchers.IO) {
                    try {
                        captureAudio(recorder, detector, segments, partialSpeech)
                    } finally {
                        segments.close()
                    }
                }
                val recognitionJob = launch(Dispatchers.Default) {
                    var closed = false
                    var lastPreviewVersion = 0L
                    while (!closed) {
                        val segment = try {
                            withTimeoutOrNull(PREVIEW_INTERVAL_MS) {
                                segments.receive()
                            }
                        } catch (_: ClosedReceiveChannelException) {
                            closed = true
                            null
                        }
                        if (closed) continue
                        if (segment == null) {
                            val snapshot = partialSpeech.snapshot()
                            if (snapshot != null && snapshot.version != lastPreviewVersion &&
                                snapshot.samples.size >= MIN_PREVIEW_SAMPLES
                            ) {
                                lastPreviewVersion = snapshot.version
                                recognizeAndRender(engine, snapshot.samples)
                            }
                            continue
                        }
                        ensureActive()
                        recognizeAndRender(engine, segment.samples)
                    }
                }
                joinAll(captureJob, recognitionJob)
            }
        } finally {
            recorder.stopSafely()
            recorder.release()
            detector.release()
            vadFiles?.close()
            engine.close()
            projection?.stop()
            this.projection = null
        }
    }

    private suspend fun recognizeAndRender(
        engine: RealtimeSenseVoiceRecognizer,
        samples: FloatArray,
    ) {
        val text = engine.recognize(samples)
            .asSequence()
            .map { it.text }
            .joinToString("")
            .trim()
        if (text.isNotEmpty()) withContext(Dispatchers.Main.immediate) {
            if (!stopping.get()) renderStatus(text)
        }
    }

    private suspend fun captureAudio(
        recorder: AudioRecord,
        vad: Vad,
        output: Channel<SpeechSegment>,
        partialSpeech: PartialSpeechBuffer,
    ) {
        val pcm = ShortArray(2048)
        recorder.startRecording()
        try {
            while (currentCoroutineContext().isActive && !stopping.get()) {
                val count = recorder.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                if (count < 0) error(getString(R.string.realtime_subtitle_audio_init_failed))
                if (count == 0) continue
                val samples = FloatArray(count) { index -> pcm[index] / 32768f }
                vad.acceptWaveform(samples)
                if (vad.isSpeechDetected()) {
                    partialSpeech.append(samples)
                }
                drainVad(vad, output, partialSpeech)
            }
            vad.flush()
            drainVad(vad, output, partialSpeech)
        } finally {
            recorder.stopSafely()
        }
    }

    private suspend fun drainVad(
        vad: Vad,
        output: Channel<SpeechSegment>,
        partialSpeech: PartialSpeechBuffer,
    ) {
        var count = 0
        while (!vad.empty()) {
            val segment = vad.front()
            vad.pop()
            count++
            output.send(segment)
        }
        if (count > 0) partialSpeech.clear()
    }

    private class PartialSpeechBuffer {
        private var samples = FloatArray(INITIAL_PARTIAL_CAPACITY)
        private var size = 0
        private var version = 0L

        @Synchronized
        fun append(chunk: FloatArray) {
            if (chunk.isEmpty()) return
            val required = size + chunk.size
            if (required > samples.size) {
                var capacity = samples.size
                while (capacity < required) capacity *= 2
                samples = samples.copyOf(capacity)
            }
            chunk.copyInto(samples, destinationOffset = size)
            size = required
            version++
        }

        @Synchronized
        fun snapshot(): Snapshot? {
            if (size == 0) return null
            return Snapshot(samples.copyOf(size), version)
        }

        @Synchronized
        fun clear() {
            size = 0
            version++
        }

        data class Snapshot(val samples: FloatArray, val version: Long)

        private companion object {
            const val INITIAL_PARTIAL_CAPACITY = SAMPLE_RATE
        }
    }

    private fun createVad(settings: SettingsManager): Pair<Vad, AsrModelFiles?> {
        val externalFiles = if (settings.isVadUseBuiltInModel()) {
            null
        } else {
            val path = settings.getVadModelPath().takeIf { it.isNotBlank() }
                ?: error(getString(R.string.realtime_subtitle_vad_model_missing))
            AsrModelFiles(this, contentResolver, path, "", "", "").also {
                if (it.resolveModelPath(path, "vad.onnx") == null) {
                    it.close()
                    error(getString(R.string.realtime_subtitle_vad_model_missing))
                }
            }
        }
        val model = externalFiles?.let { files ->
            files.resolveModelPath(settings.getVadModelPath(), "vad.onnx")
                ?: error(getString(R.string.realtime_subtitle_vad_model_missing))
        } ?: "silero_vad.onnx"
        val config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = model,
                threshold = settings.getVadThreshold(),
                minSilenceDuration = settings.getVadMinSilenceDuration(),
                minSpeechDuration = settings.getVadMinSpeechDuration(),
                windowSize = 512,
                maxSpeechDuration = settings.getVadMaxSpeechDuration(),
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 2,
            provider = "cpu",
            debug = true,
        )
        return try {
            Vad(
                assetManager = if (externalFiles == null) assets else null,
                config = config,
            ) to externalFiles
        } catch (error: Throwable) {
            externalFiles?.close()
            throw error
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
        currentText = text
        if (!Settings.canDrawOverlays(this)) return
        overlay.render(text = text, style = preferences.floatingSubtitleStyle)
    }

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
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_speech_to_subtitle)
            .setContentTitle(getString(R.string.realtime_subtitle_title))
            .setContentText(getString(statusText(source)))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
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
        private const val SAMPLE_RATE = 16_000
        private const val PREVIEW_INTERVAL_MS = 200L
        private const val MIN_PREVIEW_SAMPLES = SAMPLE_RATE / 4
    }
}
