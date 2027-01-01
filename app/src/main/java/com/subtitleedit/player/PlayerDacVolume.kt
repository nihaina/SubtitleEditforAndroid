package com.subtitleedit.player

import android.os.SystemClock
import com.subtitleedit.mpv.MPVLib
import kotlin.math.roundToInt

/** Accessed only under the owning mpv output's lock, on its audio thread. */
internal class PlayerDacVolume {
    private val hardware = PlayerUsbHardwareVolume()
    private var ceiling: Int? = null
    private var deadline = 0L
    val confirmedPercent get() = hardware.confirmedPercent

    fun clearRequest() = hardware.clearRequest()

    fun reset() {
        hardware.reset()
        ceiling = null
        deadline = 0L
    }

    fun adjust(mode: PlayerUsbVolumeMode, adjust: (Int) -> Int) {
        if (mode != PlayerUsbVolumeMode.HARDWARE || confirmedPercent == null ||
            MPVLib.getPropertyString("current-ao") != "android-usb") return
        val target = hardware.request(SystemClock.elapsedRealtime(), adjust) ?: return
        MPVLib.setPropertyDouble("ao-volume", target.toDouble())
    }

    /** Keep software attenuation until the initial readback is below the system ceiling. */
    fun poll(mode: PlayerUsbVolumeMode, systemPercent: Int, changed: (Int?, Int?) -> Unit) {
        if (MPVLib.getPropertyString("current-ao") != "android-usb") return
        val raw = MPVLib.getPropertyDouble("ao-volume")?.takeIf { it.isFinite() }
        if (mode != PlayerUsbVolumeMode.HARDWARE) {
            PlayerUsbDiagnostics.setHardwareVolumeSupported(raw != null)
            return
        }
        val previous = confirmedPercent
        if (raw == null) {
            PlayerUsbDiagnostics.setHardwareVolumeSupported(false)
            if (previous != null) {
                reset()
                changed(previous, null)
                PlayerUsbDiagnostics.record("DAC hardware volume unavailable; using software volume")
            }
            return
        }
        val percent = raw.roundToInt().coerceIn(0, 100)
        val now = SystemClock.elapsedRealtime()
        if (previous == null) {
            val limit = ceiling ?: systemPercent.coerceIn(0, 100).also {
                ceiling = it
                deadline = now + 1_500L
                if (percent > it) MPVLib.setPropertyDouble("ao-volume", it.toDouble())
            }
            if (percent > limit + 1) {
                val timedOut = now >= deadline
                if (timedOut && PlayerUsbDiagnostics.hardwareVolumeSupported.value != false)
                    PlayerUsbDiagnostics.record("DAC hardware volume handoff timed out; using software volume")
                PlayerUsbDiagnostics.setHardwareVolumeSupported(if (timedOut) false else null)
                return
            }
        }
        PlayerUsbDiagnostics.setHardwareVolumeSupported(true)
        val settled = hardware.readBack(percent, now)
        if (previous != percent) changed(previous, percent)
        if (previous == null || settled != null) {
            val requested = settled?.let { ", requested $it%" }.orEmpty()
            PlayerUsbDiagnostics.record("DAC volume: readback $raw%, displayed $percent%$requested")
        }
    }
}
