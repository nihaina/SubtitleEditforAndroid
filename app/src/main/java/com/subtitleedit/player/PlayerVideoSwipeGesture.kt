package com.subtitleedit.player

import android.provider.Settings
import android.view.Window
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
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
    private var followsSystem = false
    private var changedLevel: Float? = null

    fun applySavedBrightness(level: Float) {
        setOverride(level)
        followsSystem = level == BRIGHTNESS_OVERRIDE_NONE
    }

    fun begin() {
        val override = window.attributes.screenBrightness
        target = if (override >= 0f) override.coerceIn(MIN_LEVEL, 1f) else systemLevel()
        displayed = (target * 100f).roundToInt()
    }

    fun adjust(delta: Float, autoBrightnessGestureEnabled: Boolean): Float? {
        if (autoBrightnessGestureEnabled && delta < 0f) {
            if (followsSystem) return null
            if (target + delta <= MIN_LEVEL) {
                followsSystem = true
                target = systemLevel()
                displayed = (target * 100f).roundToInt()
                return recordAdjustment(BRIGHTNESS_OVERRIDE_NONE)
            }
        }
        target = (target + delta).coerceIn(MIN_LEVEL, 1f)
        val percent = (target * 100f).roundToInt()
        if (displayed == percent && !(followsSystem && delta > 0f)) return null
        followsSystem = false
        displayed = percent
        return recordAdjustment(percent / 100f)
    }

    fun takeChangedLevel(): Float? = changedLevel.also { changedLevel = null }

    private fun recordAdjustment(level: Float): Float {
        setOverride(level)
        changedLevel = level
        return level
    }

    private fun setOverride(level: Float) {
        val params = window.attributes
        if (original == null) original = params.screenBrightness
        if (params.screenBrightness != level) {
            window.attributes = params.apply { screenBrightness = level }
        }
    }

    private fun systemLevel(): Float {
        val level = Settings.System.getInt(window.context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        return (level / 255f).coerceIn(MIN_LEVEL, 1f)
    }

    fun restore() {
        val saved = original ?: return
        setOverride(saved)
        original = null
        followsSystem = false
    }

    private companion object { const val MIN_LEVEL = 0.01f }
}
