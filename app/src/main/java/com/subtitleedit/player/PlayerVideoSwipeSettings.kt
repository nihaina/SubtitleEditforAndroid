package com.subtitleedit.player

internal enum class PlayerSwipeAction { OFF, VOLUME, BRIGHTNESS, SPEED }

internal data class PlayerVideoSwipeSettings(
    val leftAction: PlayerSwipeAction = PlayerSwipeAction.BRIGHTNESS,
    val rightAction: PlayerSwipeAction = PlayerSwipeAction.VOLUME,
    val topAction: PlayerSwipeAction = PlayerSwipeAction.OFF,
    val seekEnabled: Boolean = true,
    val seekSensitivityPercent: Int = 100,
    val sideWidthPercent: Int = 37,
    val topHeightPercent: Int = 30,
    val brightnessSensitivityPercent: Int = 100,
    val rememberBrightness: Boolean = false,
    val autoBrightnessGestureEnabled: Boolean = false,
    val volumeSensitivityPercent: Int = 100,
    val speedSensitivityPercent: Int = 100,
    val speedStep: Float = DEFAULT_SPEED_STEP,
    val volumeSteps: Int = DEVICE_VOLUME_STEPS,
    val volumeBoostEnabled: Boolean = true,
) {
    fun normalized(): PlayerVideoSwipeSettings = copy(
        topAction = if (topAction == PlayerSwipeAction.SPEED) topAction else PlayerSwipeAction.OFF,
        seekSensitivityPercent = seekSensitivityPercent.coerceIn(SENSITIVITY_RANGE),
        sideWidthPercent = sideWidthPercent.coerceIn(SIDE_WIDTH_RANGE),
        topHeightPercent = topHeightPercent.coerceIn(TOP_HEIGHT_RANGE),
        brightnessSensitivityPercent = brightnessSensitivityPercent.coerceIn(SENSITIVITY_RANGE),
        volumeSensitivityPercent = volumeSensitivityPercent.coerceIn(SENSITIVITY_RANGE),
        speedSensitivityPercent = speedSensitivityPercent.coerceIn(SENSITIVITY_RANGE),
        speedStep = speedStep.takeIf { it.isFinite() }?.coerceIn(SPEED_STEP_RANGE) ?: DEFAULT_SPEED_STEP,
        volumeSteps = volumeSteps.takeIf { it in VOLUME_STEPS } ?: DEVICE_VOLUME_STEPS,
    )

    companion object {
        val SIDE_WIDTH_RANGE = 5..50
        val TOP_HEIGHT_RANGE = 5..75
        val SENSITIVITY_RANGE = 50..300
        val SPEED_STEP_RANGE = 0.05f..1f
        const val DEFAULT_SPEED_STEP = 0.25f
        const val DEVICE_VOLUME_STEPS = 0
        val VOLUME_STEPS = listOf(DEVICE_VOLUME_STEPS, 5, 10, 15, 20, 30, 50)
    }
}
