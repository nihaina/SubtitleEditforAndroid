package com.subtitleedit.player

import android.provider.Settings
import android.view.Window
import kotlin.math.roundToInt

internal enum class PlayerSwipeRegion { LEFT, CENTER, RIGHT }

internal fun PlayerVideoSwipeSettings.regionAt(x: Float, width: Int): PlayerSwipeRegion {
    val halfRegionBoundary = width * (sideWidthPercent / 100f)
    return when {
        x < halfRegionBoundary -> PlayerSwipeRegion.LEFT
        x >= width - halfRegionBoundary -> PlayerSwipeRegion.RIGHT
        else -> PlayerSwipeRegion.CENTER
    }
}

internal class PlayerSwipeSteps {
    private var remaining = 0f

    fun reset() { remaining = 0f }

    fun take(delta: Float, distancePerStep: Float): Int {
        remaining += delta
        val steps = (remaining / distancePerStep).toInt()
        remaining -= steps * distancePerStep
        return steps
    }
}

/** Adjusts only the player window and restores the previous override when the video is hidden. */
internal class PlayerWindowBrightness(private val window: Window) {
    private var original: Float? = null
    private var target = 0f
    private var displayed = 0

    fun begin() {
        val override = window.attributes.screenBrightness
        if (original == null) original = override
        target = if (override >= 0f) override else {
            val systemBrightness = Settings.System.getInt(window.context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            systemBrightness / 255f
        }
        target = target.coerceIn(MIN_LEVEL, 1f)
        displayed = (target * 100f).roundToInt()
    }

    fun adjust(delta: Float): Int? {
        target = (target + delta).coerceIn(MIN_LEVEL, 1f)
        val percent = (target * 100f).roundToInt()
        if (displayed == percent) return null
        displayed = percent
        window.attributes = window.attributes.apply { screenBrightness = percent / 100f }
        return displayed
    }

    fun restore() {
        val saved = original ?: return
        original = null
        window.attributes = window.attributes.apply { screenBrightness = saved }
    }

    private companion object { const val MIN_LEVEL = 0.01f }
}
