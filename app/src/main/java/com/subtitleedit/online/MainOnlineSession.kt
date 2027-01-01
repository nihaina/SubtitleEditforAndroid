package com.subtitleedit.online

import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import com.subtitleedit.player.OnlineMediaControls
import com.subtitleedit.player.PlayerAudioFocus
import com.subtitleedit.player.PlayerMediaNotificationState
import com.subtitleedit.player.PlayerMediaNotifications
import com.subtitleedit.player.PlayerOutputHandoff
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerTrack
import com.subtitleedit.player.PlayerUiState
import com.subtitleedit.player.PlayerViewModel

/**
 * MainActivity owns the browsing session. Hiding the browser only changes its
 * presentation. The active document is still the source of truth for transport.
 */
internal class MainOnlineSession(
    private val host: ComponentActivity,
    private val local: () -> PlayerViewModel?,
) : OnlineMediaControls {
    private val preferences = PlayerPreferences.getInstance(host)
    private val file = host.registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        browser?.completePicker(listOfNotNull(it))
    }
    private val files = host.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        browser?.completePicker(it)
    }
    var browser by mutableStateOf<OnlineBrowser?>(null)
        private set
    var visible by mutableStateOf(false)
        private set
    var expanded by mutableStateOf(false)
        private set
    var state by mutableStateOf<PlayerUiState?>(null)
        private set
    var videoBounds by mutableStateOf<Rect?>(null)
    var source by mutableStateOf("")
        private set
    private var active = false
    private var token = 0L
    private var element = 0L
    private var originalStream: Int? = null
    private val releaseForLocal: () -> Unit = { relinquish() }
    private val focus = PlayerAudioFocus(host, { browser?.pause() }) { browser?.route == OnlineRoute.USB }
    private var wake: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private val ended = Runnable {
        // Allow a queue on the page to start its next element before releasing mpv.
        if (active && browser?.media?.ended == true) {
            if (visible) stop() else relinquish()
        }
    }

    fun show() {
        if (visible) return
        if (!PlayerOutputHandoff.acquireOnline(releaseForLocal)) return
        active = true
        local()?.takeIf { it.expanded.value }?.collapse()
        originalStream = originalStream ?: host.volumeControlStream
        host.volumeControlStream = AudioManager.STREAM_MUSIC
        collapse()
        visible = true
        val b = browser ?: OnlineBrowser(host).also { created ->
            browser = created
            created.pickFiles = { multiple, types ->
                try {
                    if (multiple) files.launch(types) else file.launch(types)
                } catch (_: android.content.ActivityNotFoundException) {
                    created.completePicker(emptyList())
                }
            }
            created.onMediaChanged = ::onMedia
            created.start()
        }
        b.resumePlayback()
    }

    fun hide() {
        val b = browser ?: return
        b.exitFullScreen()
        b.view?.clearFocus()
        visible = false
        if (b.options.clearOnExit) {
            b.data.clearHistory()
            b.tabs.forgetNavigation()
        }
        if (state == null || b.media?.playing != true) relinquish()
    }

    fun expand() {
        if (state == null) return
        visible = false
        expanded = true
        browser?.exitFullScreen()
        if (state?.isVideo == true) browser?.stage(true)
    }

    fun collapse() {
        expanded = false
        videoBounds = null
        browser?.stage(false)
    }

    fun resume() {
        if (active) {
            host.volumeControlStream = AudioManager.STREAM_MUSIC
            browser?.volume?.refresh()
            focus.updatePolicy(preferences.allowConcurrentPlayback)
        }
    }

    fun handleKey(event: KeyEvent): Boolean =
        active && browser?.volume?.handle(event) == true

    fun stop() {
        if (!active) return
        browser?.pause()
        if (!visible) relinquish()
        else {
            browser?.suspendPlayback()
            browser?.resumePlayback()
        }
    }

    private fun relinquish() {
        if (!active) return
        active = false
        visible = false
        collapse()
        browser?.suspendPlayback()
        clearPlayer()
        originalStream?.let {
            host.volumeControlStream = if (preferences.playerModeEnabled) AudioManager.STREAM_MUSIC else it
        }
        originalStream = null
        PlayerOutputHandoff.releaseOnline(releaseForLocal)
    }

    private fun clearPlayer() {
        main.removeCallbacks(ended)
        focus.abandon()
        releaseWake()
        state = null
        source = ""
        token = 0L
        collapse()
        PlayerMediaNotifications.removeOnline(this)
    }

    private fun onMedia(media: OnlineMedia?) {
        val b = browser ?: return
        if (!active) return
        if (media == null) {
            clearPlayer()
            if (!visible) relinquish()
            return
        }
        if (state == null && !media.playing) return
        main.removeCallbacks(ended)
        if (media.ended) main.postDelayed(ended, 1500L)
        if (media.playing && state?.playing != true) {
            if (b.route != OnlineRoute.WEB && !focus.request(preferences.allowConcurrentPlayback)) {
                b.pause()
                return
            }
            // Keep an old queue available but never auto-resume it under web audio.
            if (state == null) local()?.takeIf { it.state.value.currentTrack != null }?.pause()
        }
        if (!media.playing) focus.abandon()
        if (token == 0L || media.id != element) {
            token = PlayerMediaNotifications.newSessionId()
            element = media.id
        }
        val site = OnlineNavigation.display(b.url)
        val title = if (b.isPrivate) "无痕媒体" else media.title.ifBlank { b.page.name }.ifBlank { "在线播放" }
        source = if (b.isPrivate) "在线模式" else listOf(media.artist, site).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        val track = PlayerTrack("online:$token", title, media.video, "online:$token")
        val seeking = media.durationMs > 0
        state = (state ?: PlayerUiState()).copy(
            playlist = listOf(track), currentIndex = 0, playing = media.playing, ready = true,
            positionMs = media.positionMs, durationMs = media.durationMs, speed = media.speed,
            isVideo = media.video, volumePercent = b.volume.percent, usbHardwareVolume = b.volume.hardware != null,
            error = b.signal.message.takeIf { b.signal.failed },
        )
        if (expanded) b.stage(media.video)
        val direct = b.signal.output == "android-usb"
        if (media.playing && direct) {
            if (wake == null) {
                val power = host.getSystemService(Context.POWER_SERVICE) as PowerManager
                wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TsumugiSub:OnlineUsb").apply {
                    setReferenceCounted(false)
                }
            }
            if (wake?.isHeld != true) wake?.acquire(30 * 60 * 1000L)
        } else releaseWake()
        PlayerMediaNotifications.publishOnline(host, this, PlayerMediaNotificationState(
            sessionId = token, track = track, positionMs = media.positionMs, durationMs = media.durationMs,
            playing = media.playing, ready = true, error = state?.error, speed = media.speed,
            hasPrevious = seeking, hasNext = seeking, usbDirect = direct, onlineSource = source,
            dacPercent = b.volume.hardware,
        ))
    }

    private fun releaseWake() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    fun skip(ms: Long) {
        val current = state ?: return
        browser?.seek(current.positionMs + ms)
    }

    override fun dispatch(action: String, seekMs: Long?) {
        val b = browser ?: return
        if (!active) return
        when (action) {
            PlayerMediaNotifications.ACTION_PLAY -> b.play()
            PlayerMediaNotifications.ACTION_PAUSE -> b.pause()
            PlayerMediaNotifications.ACTION_PREVIOUS -> skip(-15000)
            PlayerMediaNotifications.ACTION_NEXT -> skip(15000)
            PlayerMediaNotifications.ACTION_STOP -> stop()
            else -> if (seekMs != null) b.seek(seekMs)
        }
    }

    override fun adjustVolume(delta: Int?, level: Int?) {
        if (!active || browser?.volume?.hardware == null) return
        browser?.adjustDac { current -> level ?: (current + (delta ?: 0)) }
    }

    fun dispose() {
        main.removeCallbacksAndMessages(null)
        relinquish()
        browser?.let {
            it.onMediaChanged = null
            it.dispose()
        }
        browser = null
    }
}
