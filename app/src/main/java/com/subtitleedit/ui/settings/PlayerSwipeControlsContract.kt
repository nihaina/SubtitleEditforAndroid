package com.subtitleedit.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.subtitleedit.player.AndroidPlayerSystemVolume
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerSwipeAction
import com.subtitleedit.player.PlayerVideoSwipeSettings

internal enum class VideoEdgeSwipeAction {
    OFF,
    VOLUME,
    BRIGHTNESS,
    SPEED
}

internal enum class VideoTopSwipeAction {
    OFF,
    SPEED
}

/**
 * UI state for the video-only "Swipe Controls" secondary settings page.
 *
 * Persistence and player runtime wiring can bind a real ViewModel/preferences-backed state
 * and [PlayerSwipeControlsCallbacks] implementation to [PlayerSwipeControlsSettingsPage].
 */
internal data class VideoSwipeControlsUiState(
    val leftSwipeAction: VideoEdgeSwipeAction = VideoEdgeSwipeAction.BRIGHTNESS,
    val rightSwipeAction: VideoEdgeSwipeAction = VideoEdgeSwipeAction.VOLUME,
    val topSwipeAction: VideoTopSwipeAction = VideoTopSwipeAction.OFF,
    val horizontalSeekEnabled: Boolean,
    val horizontalSeekSensitivityPercent: Int = DEFAULT_SENSITIVITY_PERCENT,
    val edgeZoneWidthPercent: Int = DEFAULT_EDGE_WIDTH_PERCENT,
    val topZoneHeightPercent: Int = DEFAULT_TOP_HEIGHT_PERCENT,
    val brightnessSensitivityPercent: Int = DEFAULT_SENSITIVITY_PERCENT,
    val rememberBrightness: Boolean,
    val autoBrightnessGestureEnabled: Boolean,
    val volumeSensitivityPercent: Int = DEFAULT_SENSITIVITY_PERCENT,
    val speedSensitivityPercent: Int = DEFAULT_SENSITIVITY_PERCENT,
    /** Null represents "device default". */
    val volumeStep: Int? = null,
    /** Device default step count supplied by the runtime layer (null if unknown). */
    val deviceDefaultVolumeSteps: Int? = null,
    val volumeBoostEnabled: Boolean
) {
    val hasBrightnessGesture: Boolean
        get() = leftSwipeAction == VideoEdgeSwipeAction.BRIGHTNESS ||
            rightSwipeAction == VideoEdgeSwipeAction.BRIGHTNESS

    val hasVolumeGesture: Boolean
        get() = leftSwipeAction == VideoEdgeSwipeAction.VOLUME ||
            rightSwipeAction == VideoEdgeSwipeAction.VOLUME

    val hasSpeedGesture: Boolean
        get() = leftSwipeAction == VideoEdgeSwipeAction.SPEED ||
            rightSwipeAction == VideoEdgeSwipeAction.SPEED ||
            topSwipeAction == VideoTopSwipeAction.SPEED

    val centerZoneWidthPercent: Int
        get() = (100 - edgeZoneWidthPercent * 2).coerceAtLeast(0)

    companion object {
        const val DEFAULT_EDGE_WIDTH_PERCENT = 37
        val EDGE_WIDTH_RANGE = PlayerVideoSwipeSettings.SIDE_WIDTH_RANGE

        const val DEFAULT_TOP_HEIGHT_PERCENT = 30
        val TOP_HEIGHT_RANGE = PlayerVideoSwipeSettings.TOP_HEIGHT_RANGE

        const val DEFAULT_SENSITIVITY_PERCENT = 100
        val SENSITIVITY_RANGE = PlayerVideoSwipeSettings.SENSITIVITY_RANGE

        /** Null represents "device default". */
        val VOLUME_STEP_CHOICES: List<Int?> = PlayerVideoSwipeSettings.VOLUME_STEPS.map { it.takeIf { count -> count > 0 } }
    }
}

internal interface PlayerSwipeControlsCallbacks {
    fun onLeftSwipeActionChange(action: VideoEdgeSwipeAction)
    fun onRightSwipeActionChange(action: VideoEdgeSwipeAction)
    fun onTopSwipeActionChange(action: VideoTopSwipeAction)
    fun onHorizontalSeekEnabledChange(enabled: Boolean)
    fun onHorizontalSeekSensitivityChange(percent: Int)
    fun onEdgeZoneWidthChange(percent: Int)
    fun onTopZoneHeightChange(percent: Int)
    fun onBrightnessSensitivityChange(percent: Int)
    fun onRememberBrightnessChange(enabled: Boolean)
    fun onAutoBrightnessGestureEnabledChange(enabled: Boolean)
    fun onVolumeSensitivityChange(percent: Int)
    fun onSpeedSensitivityChange(percent: Int)
    fun onVolumeStepChange(step: Int?)
    fun onVolumeBoostEnabledChange(enabled: Boolean)
}

@Composable
internal fun rememberPlayerSwipeControlsBinding(): Pair<VideoSwipeControlsUiState, PlayerSwipeControlsCallbacks> {
    val context = LocalContext.current
    val preferences = remember(context) { PlayerPreferences.getInstance(context) }
    val settings by preferences.videoSwipeSettingsChanges.collectAsStateWithLifecycle(preferences.videoSwipeSettings)
    val deviceVolumeSteps = remember(context) {
        val volume = AndroidPlayerSystemVolume(context).read()
        (volume.maxIndex - volume.minIndex).takeIf { it > 0 }
    }
    val callbacks = remember(preferences) {
        object : PlayerSwipeControlsCallbacks {
            private fun update(transform: PlayerVideoSwipeSettings.() -> PlayerVideoSwipeSettings) {
                preferences.videoSwipeSettings = preferences.videoSwipeSettings.transform()
            }

            override fun onLeftSwipeActionChange(action: VideoEdgeSwipeAction) = update {
                copy(leftAction = PlayerSwipeAction.valueOf(action.name))
            }

            override fun onRightSwipeActionChange(action: VideoEdgeSwipeAction) = update {
                copy(rightAction = PlayerSwipeAction.valueOf(action.name))
            }

            override fun onTopSwipeActionChange(action: VideoTopSwipeAction) = update {
                copy(topAction = PlayerSwipeAction.valueOf(action.name))
            }

            override fun onHorizontalSeekEnabledChange(enabled: Boolean) = update { copy(seekEnabled = enabled) }

            override fun onHorizontalSeekSensitivityChange(percent: Int) = update {
                copy(seekSensitivityPercent = percent)
            }

            override fun onEdgeZoneWidthChange(percent: Int) = update { copy(sideWidthPercent = percent) }

            override fun onTopZoneHeightChange(percent: Int) = update { copy(topHeightPercent = percent) }

            override fun onBrightnessSensitivityChange(percent: Int) = update {
                copy(brightnessSensitivityPercent = percent)
            }

            override fun onRememberBrightnessChange(enabled: Boolean) = update { copy(rememberBrightness = enabled) }

            override fun onAutoBrightnessGestureEnabledChange(enabled: Boolean) = update {
                copy(autoBrightnessGestureEnabled = enabled)
            }

            override fun onVolumeSensitivityChange(percent: Int) = update { copy(volumeSensitivityPercent = percent) }

            override fun onSpeedSensitivityChange(percent: Int) = update { copy(speedSensitivityPercent = percent) }

            override fun onVolumeStepChange(step: Int?) = update {
                copy(volumeSteps = step ?: PlayerVideoSwipeSettings.DEVICE_VOLUME_STEPS)
            }

            override fun onVolumeBoostEnabledChange(enabled: Boolean) = update { copy(volumeBoostEnabled = enabled) }
        }
    }
    val state = VideoSwipeControlsUiState(
        leftSwipeAction = VideoEdgeSwipeAction.valueOf(settings.leftAction.name),
        rightSwipeAction = VideoEdgeSwipeAction.valueOf(settings.rightAction.name),
        topSwipeAction = VideoTopSwipeAction.valueOf(settings.topAction.name),
        horizontalSeekEnabled = settings.seekEnabled,
        horizontalSeekSensitivityPercent = settings.seekSensitivityPercent,
        edgeZoneWidthPercent = settings.sideWidthPercent,
        topZoneHeightPercent = settings.topHeightPercent,
        brightnessSensitivityPercent = settings.brightnessSensitivityPercent,
        rememberBrightness = settings.rememberBrightness,
        autoBrightnessGestureEnabled = settings.autoBrightnessGestureEnabled,
        volumeSensitivityPercent = settings.volumeSensitivityPercent,
        speedSensitivityPercent = settings.speedSensitivityPercent,
        volumeStep = settings.volumeSteps.takeIf { it != PlayerVideoSwipeSettings.DEVICE_VOLUME_STEPS },
        deviceDefaultVolumeSteps = deviceVolumeSteps,
        volumeBoostEnabled = settings.volumeBoostEnabled,
    )
    return state to callbacks
}
