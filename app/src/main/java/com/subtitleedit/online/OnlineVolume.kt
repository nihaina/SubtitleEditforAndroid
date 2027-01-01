package com.subtitleedit.online

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.player.AndroidPlayerSystemVolume
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerSystemVolume
import com.subtitleedit.player.PlayerUsbVolumeMode
import com.subtitleedit.player.PlayerVolumeController
import com.subtitleedit.player.PlayerVolumePolicy
import com.subtitleedit.player.PlayerVolumeSnapshot

internal data class OnlineGain(
    val volume: PlayerVolumeSnapshot,
    val mode: PlayerUsbVolumeMode,
    val muted: Boolean,
) {
    fun mpv(route: OnlineRoute, hardware: Int?): Double {
        if (muted) return 0.0
        val gain = if (route == OnlineRoute.USB) {
            PlayerVolumePolicy.usbOutputVolume(mode, volume.percent, hardware)
        } else volume.softwarePercent
        return PlayerVolumePolicy.mpvVolume(gain)
    }
}

/** Same system stream, gain curve and direct-USB policy as the audio player. */
internal class OnlineVolume(
    context: Context,
    private val browser: OnlineBrowser,
    system: PlayerSystemVolume = AndroidPlayerSystemVolume(context),
) {
    private val preferences = PlayerPreferences.getInstance(context)
    private val controller = PlayerVolumeController(system)
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private var routeIds: Set<Int>? = null
    private val monitor = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (routeIds != null) checkRoute()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (routeIds != null) checkRoute()
        }
    }
    private val main = Handler(Looper.getMainLooper())
    var gain by mutableStateOf(OnlineGain(controller.snapshot, preferences.usbVolumeMode, false))
        private set
    private val usb get() = browser.route == OnlineRoute.USB
    val hardware get() = if (usb && gain.mode == PlayerUsbVolumeMode.HARDWARE)
        browser.signal.hardwarePercent else null
    val fixed get() = usb && gain.mode == PlayerUsbVolumeMode.FIXED
    val limit get() = if (browser.route == OnlineRoute.MPV) 200 else 100
    val percent get() = when {
        fixed -> 100
        else -> hardware ?: gain.volume.percent.coerceAtMost(limit)
    }
    val label get() = when {
        fixed -> "USB 固定输出"
        hardware != null -> "DAC 硬件音量"
        usb -> "USB 软件音量 · 跟随媒体音量"
        percent > 100 -> "软件增益"
        else -> "手机媒体音量"
    }
    var showingBar by mutableStateOf(false)
        private set
    private val hide = Runnable { showingBar = false }
    private val poll = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, 250L)
        }
    }

    fun observe() {
        if (routeIds == null) {
            checkRoute()
            audio.registerAudioDeviceCallback(monitor, main)
        }
        main.removeCallbacks(poll)
        poll.run()
    }

    private fun checkRoute() {
        val previous = routeIds
        val routes = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapTo(mutableSetOf()) { it.id }
        routeIds = routes
        if (previous != null && previous != routes) refresh(reset = true)
    }

    fun release() {
        if (routeIds != null) audio.unregisterAudioDeviceCallback(monitor)
        routeIds = null
        main.removeCallbacksAndMessages(null)
        showingBar = false
        gain = gain.copy(volume = controller.resetBoost())
    }

    fun refresh(reset: Boolean = false) {
        val actual = if (reset) controller.resetBoost() else controller.refresh()
        apply(gain.copy(volume = actual, mode = preferences.usbVolumeMode))
    }

    /** For silent instrumentation, independent of all physical volume controls. */
    fun setMuted(value: Boolean) = apply(gain.copy(muted = value))

    private fun apply(next: OnlineGain) {
        val previous = gain
        if (previous != next) {
            gain = next
            if (preferences.pauseAtZeroVolume && previous.volume.percent > 0 &&
                next.volume.percent == 0 && hardware == null && !fixed) browser.pause()
        }
        browser.updateGain(next)
    }

    fun set(percent: Int) {
        if (fixed) return
        if (hardware != null) {
            browser.adjustDac { percent.coerceIn(0, 100) }
            showBar()
        } else {
            apply(gain.copy(volume = controller.setVolume(percent.coerceIn(0, limit)), muted = false))
        }
    }

    fun showBar() {
        main.removeCallbacks(hide)
        showingBar = true
        main.postDelayed(hide, 2500L)
    }

    fun handle(event: KeyEvent): Boolean {
        if (hardware == null) return false
        val adjustment: (Int) -> Int = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> { level -> level + 5 }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { level -> level - 5 }
            KeyEvent.KEYCODE_VOLUME_MUTE -> { level -> if (level == 0) 5 else 0 }
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            browser.adjustDac(adjustment)
            showBar()
        }
        return true
    }
}
