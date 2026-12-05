package com.subtitleedit.ui.settings

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.subtitleedit.AppComposeActivity
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.ui.components.AppSlider
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import kotlin.math.roundToInt

class PlayerSwipeControlsSettingsActivity : AppComposeActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SubtitleEditComposeTheme {
                val (state, callbacks) = rememberPlayerSwipeControlsBinding()
                PlayerSwipeControlsSettingsPage(
                    state = state,
                    callbacks = callbacks,
                    onBack = ::navigateBack
                )
            }
        }
    }
}

private enum class ActiveSwipeDialog {
    LEFT_ACTION,
    RIGHT_ACTION,
    TOP_ACTION,
    SEEK_SENSITIVITY,
    EDGE_WIDTH,
    TOP_HEIGHT,
    BRIGHTNESS_SENSITIVITY,
    VOLUME_SENSITIVITY,
    VOLUME_STEP,
    SPEED_SENSITIVITY
}

@Composable
internal fun PlayerSwipeControlsSettingsPage(
    state: VideoSwipeControlsUiState,
    callbacks: PlayerSwipeControlsCallbacks,
    onBack: () -> Unit
) {
    var activeDialog by rememberSaveable { mutableStateOf<ActiveSwipeDialog?>(null) }

    val edgeOptions = listOf(
        AppOption(VideoEdgeSwipeAction.OFF, stringResource(R.string.player_swipe_action_off)),
        AppOption(VideoEdgeSwipeAction.VOLUME, stringResource(R.string.player_swipe_action_volume)),
        AppOption(VideoEdgeSwipeAction.BRIGHTNESS, stringResource(R.string.player_swipe_action_brightness)),
        AppOption(VideoEdgeSwipeAction.SPEED, stringResource(R.string.player_swipe_action_speed))
    )
    val topOptions = listOf(
        AppOption(VideoTopSwipeAction.OFF, stringResource(R.string.player_swipe_action_off)),
        AppOption(VideoTopSwipeAction.SPEED, stringResource(R.string.player_swipe_action_speed))
    )
    val volumeStepOptions = VideoSwipeControlsUiState.VOLUME_STEP_CHOICES.map { step ->
        val label = if (step == null) {
            state.deviceDefaultVolumeSteps?.let { count ->
                stringResource(R.string.player_swipe_volume_step_default_count, count)
            } ?: stringResource(R.string.player_swipe_volume_step_default)
        } else {
            step.toString()
        }
        AppOption(step, label)
    }

    ModelSettingsScaffold(
        title = stringResource(R.string.player_swipe_controls_title),
        onBack = onBack
    ) {
        ModelSettingsGroup(
            title = stringResource(R.string.player_swipe_group_zones),
            description = stringResource(R.string.player_swipe_video_only_hint)
        ) {
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_left_title),
                value = edgeActionLabel(state.leftSwipeAction),
                valueBelow = true,
                onClick = { activeDialog = ActiveSwipeDialog.LEFT_ACTION }
            )
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_right_title),
                value = edgeActionLabel(state.rightSwipeAction),
                valueBelow = true,
                onClick = { activeDialog = ActiveSwipeDialog.RIGHT_ACTION }
            )
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_top_title),
                value = topActionLabel(state.topSwipeAction),
                valueBelow = true,
                onClick = { activeDialog = ActiveSwipeDialog.TOP_ACTION }
            )
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_edge_width_title),
                value = stringResource(
                    R.string.player_swipe_edge_width_value,
                    state.edgeZoneWidthPercent
                ),
                valueBelow = true,
                onClick = { activeDialog = ActiveSwipeDialog.EDGE_WIDTH }
            )
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_top_height_title),
                value = stringResource(
                    R.string.player_swipe_top_height_value,
                    state.topZoneHeightPercent
                ),
                valueBelow = true,
                enabled = state.topSwipeAction == VideoTopSwipeAction.SPEED,
                onClick = { activeDialog = ActiveSwipeDialog.TOP_HEIGHT }
            )
            SettingsTileCard(grouped = true) {
                SwipeZonePreviewDiagram(
                    state = state,
                    onLeftClick = { activeDialog = ActiveSwipeDialog.LEFT_ACTION },
                    onRightClick = { activeDialog = ActiveSwipeDialog.RIGHT_ACTION },
                    onTopClick = { activeDialog = ActiveSwipeDialog.TOP_ACTION },
                    onCenterClick = { activeDialog = ActiveSwipeDialog.EDGE_WIDTH }
                )
            }
        }

        ModelSettingsGroup(title = stringResource(R.string.player_swipe_group_seek)) {
            SettingsTileSwitchRow(
                title = stringResource(R.string.player_swipe_seek_title),
                description = stringResource(R.string.player_swipe_seek_desc),
                checked = state.horizontalSeekEnabled,
                onCheckedChange = callbacks::onHorizontalSeekEnabledChange
            )
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_seek_sensitivity_title),
                value = stringResource(
                    R.string.player_swipe_seek_sensitivity_value,
                    state.horizontalSeekSensitivityPercent
                ),
                valueBelow = true,
                enabled = state.horizontalSeekEnabled,
                onClick = { activeDialog = ActiveSwipeDialog.SEEK_SENSITIVITY }
            )
        }

        ModelSettingsGroup(title = stringResource(R.string.player_swipe_group_sensitivity)) {
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_brightness_sensitivity_title),
                value = stringResource(
                    R.string.player_swipe_brightness_sensitivity_value,
                    state.brightnessSensitivityPercent
                ),
                valueBelow = true,
                enabled = state.hasBrightnessGesture,
                onClick = { activeDialog = ActiveSwipeDialog.BRIGHTNESS_SENSITIVITY }
            )
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_speed_sensitivity_title),
                value = stringResource(
                    R.string.player_swipe_speed_sensitivity_value,
                    state.speedSensitivityPercent
                ),
                valueBelow = true,
                enabled = state.hasSpeedGesture,
                onClick = { activeDialog = ActiveSwipeDialog.SPEED_SENSITIVITY }
            )
            SettingsTileSwitchRow(
                title = stringResource(R.string.player_swipe_remember_brightness_title),
                description = stringResource(R.string.player_swipe_remember_brightness_desc),
                checked = state.rememberBrightness,
                onCheckedChange = callbacks::onRememberBrightnessChange
            )
            SettingsTileSwitchRow(
                title = stringResource(R.string.player_swipe_auto_brightness_title),
                description = stringResource(R.string.player_swipe_auto_brightness_desc),
                checked = state.autoBrightnessGestureEnabled,
                enabled = state.hasBrightnessGesture,
                onCheckedChange = callbacks::onAutoBrightnessGestureEnabledChange
            )
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_volume_sensitivity_title),
                value = stringResource(
                    R.string.player_swipe_volume_sensitivity_value,
                    state.volumeSensitivityPercent
                ),
                valueBelow = true,
                enabled = state.hasVolumeGesture,
                onClick = { activeDialog = ActiveSwipeDialog.VOLUME_SENSITIVITY }
            )
            SettingsTileRow(
                title = stringResource(R.string.player_swipe_volume_step_title),
                value = volumeStepOptions.first { it.id == state.volumeStep }.label,
                valueBelow = true,
                enabled = state.hasVolumeGesture,
                onClick = { activeDialog = ActiveSwipeDialog.VOLUME_STEP }
            )
            SettingsTileSwitchRow(
                title = stringResource(R.string.player_swipe_volume_boost_title),
                description = stringResource(R.string.player_swipe_volume_boost_desc),
                checked = state.volumeBoostEnabled,
                enabled = state.hasVolumeGesture,
                onCheckedChange = callbacks::onVolumeBoostEnabledChange
            )
        }
    }

    when (activeDialog) {
        ActiveSwipeDialog.LEFT_ACTION -> SwipeChoiceDialog(
            title = stringResource(R.string.player_swipe_left_title),
            options = edgeOptions,
            selected = state.leftSwipeAction,
            onSelect = {
                callbacks.onLeftSwipeActionChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.RIGHT_ACTION -> SwipeChoiceDialog(
            title = stringResource(R.string.player_swipe_right_title),
            options = edgeOptions,
            selected = state.rightSwipeAction,
            onSelect = {
                callbacks.onRightSwipeActionChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.TOP_ACTION -> SwipeChoiceDialog(
            title = stringResource(R.string.player_swipe_top_title),
            options = topOptions,
            selected = state.topSwipeAction,
            onSelect = {
                callbacks.onTopSwipeActionChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.VOLUME_STEP -> SwipeChoiceDialog(
            title = stringResource(R.string.player_swipe_volume_step_title),
            options = volumeStepOptions,
            selected = state.volumeStep,
            onSelect = {
                callbacks.onVolumeStepChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.SEEK_SENSITIVITY -> SwipePercentSliderDialog(
            title = stringResource(R.string.player_swipe_seek_sensitivity_title),
            initialValue = state.horizontalSeekSensitivityPercent,
            defaultValue = VideoSwipeControlsUiState.DEFAULT_SENSITIVITY_PERCENT,
            range = VideoSwipeControlsUiState.SENSITIVITY_RANGE,
            onConfirm = {
                callbacks.onHorizontalSeekSensitivityChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.EDGE_WIDTH -> SwipePercentSliderDialog(
            title = stringResource(R.string.player_swipe_edge_width_title),
            initialValue = state.edgeZoneWidthPercent,
            defaultValue = VideoSwipeControlsUiState.DEFAULT_EDGE_WIDTH_PERCENT,
            range = VideoSwipeControlsUiState.EDGE_WIDTH_RANGE,
            onConfirm = {
                callbacks.onEdgeZoneWidthChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.TOP_HEIGHT -> SwipePercentSliderDialog(
            title = stringResource(R.string.player_swipe_top_height_title),
            initialValue = state.topZoneHeightPercent,
            defaultValue = VideoSwipeControlsUiState.DEFAULT_TOP_HEIGHT_PERCENT,
            range = VideoSwipeControlsUiState.TOP_HEIGHT_RANGE,
            onConfirm = {
                callbacks.onTopZoneHeightChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.BRIGHTNESS_SENSITIVITY -> SwipePercentSliderDialog(
            title = stringResource(R.string.player_swipe_brightness_sensitivity_title),
            initialValue = state.brightnessSensitivityPercent,
            defaultValue = VideoSwipeControlsUiState.DEFAULT_SENSITIVITY_PERCENT,
            range = VideoSwipeControlsUiState.SENSITIVITY_RANGE,
            onConfirm = {
                callbacks.onBrightnessSensitivityChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.VOLUME_SENSITIVITY -> SwipePercentSliderDialog(
            title = stringResource(R.string.player_swipe_volume_sensitivity_title),
            initialValue = state.volumeSensitivityPercent,
            defaultValue = VideoSwipeControlsUiState.DEFAULT_SENSITIVITY_PERCENT,
            range = VideoSwipeControlsUiState.SENSITIVITY_RANGE,
            onConfirm = {
                callbacks.onVolumeSensitivityChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        ActiveSwipeDialog.SPEED_SENSITIVITY -> SwipePercentSliderDialog(
            title = stringResource(R.string.player_swipe_speed_sensitivity_title),
            initialValue = state.speedSensitivityPercent,
            defaultValue = VideoSwipeControlsUiState.DEFAULT_SENSITIVITY_PERCENT,
            range = VideoSwipeControlsUiState.SENSITIVITY_RANGE,
            onConfirm = {
                callbacks.onSpeedSensitivityChange(it)
                activeDialog = null
            },
            onDismiss = { activeDialog = null }
        )

        null -> Unit
    }
}

@Composable
private fun SwipeZonePreviewDiagram(
    state: VideoSwipeControlsUiState,
    onLeftClick: () -> Unit,
    onRightClick: () -> Unit,
    onTopClick: () -> Unit,
    onCenterClick: () -> Unit
) {
    val light = settingsLightPalette()
    val colors = MaterialTheme.colorScheme
    val leftLabel = edgeActionLabel(state.leftSwipeAction)
    val rightLabel = edgeActionLabel(state.rightSwipeAction)
    val topLabel = topActionLabel(state.topSwipeAction)
    val nativeLabel = stringResource(R.string.player_swipe_preview_native)
    val centerPercent = state.centerZoneWidthPercent

    val leftA11y = stringResource(R.string.player_swipe_zone_left_a11y, leftLabel, state.edgeZoneWidthPercent)
    val rightA11y = stringResource(R.string.player_swipe_zone_right_a11y, rightLabel, state.edgeZoneWidthPercent)
    val topA11y = stringResource(R.string.player_swipe_zone_top_a11y, topLabel, state.topZoneHeightPercent)
    val centerA11y = stringResource(R.string.player_swipe_zone_center_a11y, nativeLabel, centerPercent)

    val frameShape = RoundedCornerShape(12.dp)
    val marginColor = if (light) Color(0xFFE7E7EA) else colors.surfaceContainerHighest
    val dividerColor = colors.outlineVariant.copy(alpha = 0.85f)
    val dashColor = colors.outline.copy(alpha = 0.35f)
    val topPercent = state.topZoneHeightPercent / 100f
    val bottomPercent = (1f - topPercent).coerceAtLeast(0.05f)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 148.dp)
            .height(152.dp),
        shape = frameShape,
        color = colors.surface,
        border = BorderStroke(1.dp, dividerColor)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxSize()) {
                    // Narrow non-gesture screen edge safety strips
                    Box(
                        Modifier
                            .width(12.dp)
                            .fillMaxHeight()
                            .background(marginColor)
                    )
                    // Usable area: base layer (full-height left/center/right) + overlapping full-width top band
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        Row(Modifier.fillMaxSize()) {
                            val leftStyle = edgeZoneColors(state.leftSwipeAction, light)
                            SwipeZoneCell(
                                title = leftLabel,
                                percent = state.edgeZoneWidthPercent,
                                background = leftStyle.first,
                                textColor = leftStyle.second,
                                accessibilityLabel = leftA11y,
                                onClick = onLeftClick,
                                topReservedWeight = topPercent,
                                bottomContentWeight = bottomPercent,
                                modifier = Modifier
                                    .weight(state.edgeZoneWidthPercent.toFloat())
                                    .fillMaxHeight()
                                    .testTag("player-swipe-zone-left")
                            )

                            if (centerPercent > 0) {
                                SwipeZoneCell(
                                    title = nativeLabel,
                                    percent = centerPercent,
                                    background = colors.surface,
                                    textColor = colors.onSurface,
                                    accessibilityLabel = centerA11y,
                                    onClick = onCenterClick,
                                    topReservedWeight = topPercent,
                                    bottomContentWeight = bottomPercent,
                                    modifier = Modifier
                                        .weight(centerPercent.toFloat())
                                        .fillMaxHeight()
                                        .testTag("player-swipe-zone-center")
                                )
                            }

                            val rightStyle = edgeZoneColors(state.rightSwipeAction, light)
                            SwipeZoneCell(
                                title = rightLabel,
                                percent = state.edgeZoneWidthPercent,
                                background = rightStyle.first,
                                textColor = rightStyle.second,
                                accessibilityLabel = rightA11y,
                                onClick = onRightClick,
                                topReservedWeight = topPercent,
                                bottomContentWeight = bottomPercent,
                                modifier = Modifier
                                    .weight(state.edgeZoneWidthPercent.toFloat())
                                    .fillMaxHeight()
                                    .testTag("player-swipe-zone-right")
                            )
                        }

                        // Full-width overlapping top band (covers left/center/right horizontally)
                        val topEnabled = state.topSwipeAction == VideoTopSwipeAction.SPEED
                        val topBackground = if (topEnabled) {
                            colors.tertiaryContainer.copy(alpha = 0.68f)
                        } else {
                            colors.surface.copy(alpha = 0.42f)
                        }
                        val topTextColor = if (topEnabled) {
                            colors.onTertiaryContainer
                        } else {
                            colors.onSurfaceVariant
                        }
                        Column(Modifier.fillMaxSize()) {
                            SwipeZoneCell(
                                title = topLabel,
                                percent = state.topZoneHeightPercent,
                                background = topBackground,
                                textColor = topTextColor,
                                accessibilityLabel = topA11y,
                                onClick = onTopClick,
                                compact = true,
                                horizontalLabel = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(topPercent)
                                    .testTag("player-swipe-zone-top")
                            )
                            Spacer(Modifier.fillMaxWidth().weight(bottomPercent))
                        }
                    }
                    Box(
                        Modifier
                            .width(12.dp)
                            .fillMaxHeight()
                            .background(marginColor)
                    )
                }

                // Vertical dividers (full height, visible through translucent top band) & horizontal top-band guideline
                Canvas(Modifier.fillMaxSize()) {
                    val edgeStripPx = 12.dp.toPx()
                    val usableWidth = (size.width - edgeStripPx * 2f).coerceAtLeast(0f)
                    val leftBoundary = edgeStripPx + usableWidth * (state.edgeZoneWidthPercent / 100f)
                    val rightBoundary = size.width - edgeStripPx - usableWidth * (state.edgeZoneWidthPercent / 100f)
                    val topLineY = size.height * topPercent
                    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    val topEnabled = state.topSwipeAction == VideoTopSwipeAction.SPEED

                    drawLine(
                        color = dividerColor,
                        start = Offset(edgeStripPx, 0f),
                        end = Offset(edgeStripPx, size.height),
                        strokeWidth = 1.dp.toPx()
                    )
                    drawLine(
                        color = dividerColor,
                        start = Offset(size.width - edgeStripPx, 0f),
                        end = Offset(size.width - edgeStripPx, size.height),
                        strokeWidth = 1.dp.toPx()
                    )
                    if (centerPercent > 0) {
                        drawLine(
                            color = dividerColor,
                            start = Offset(leftBoundary, 0f),
                            end = Offset(leftBoundary, size.height),
                            strokeWidth = 1.dp.toPx()
                        )
                        drawLine(
                            color = dividerColor,
                            start = Offset(rightBoundary, 0f),
                            end = Offset(rightBoundary, size.height),
                            strokeWidth = 1.dp.toPx()
                        )
                    }
                    drawLine(
                        color = if (topEnabled) colors.tertiary.copy(alpha = 0.65f) else dashColor,
                        start = Offset(edgeStripPx, topLineY),
                        end = Offset(size.width - edgeStripPx, topLineY),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dashEffect
                    )
                }
            }
        }
    }
}

@Composable
private fun SwipeZoneCell(
    title: String,
    percent: Int,
    background: Color,
    textColor: Color,
    accessibilityLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    horizontalLabel: Boolean = false,
    topReservedWeight: Float = 0f,
    bottomContentWeight: Float = 1f
) {
    val source = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .background(background)
            .clickable(
                interactionSource = source,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = accessibilityLabel }
            .padding(horizontal = 2.dp, vertical = 1.dp)
    ) {
        if (topReservedWeight > 0f) {
            Spacer(Modifier.fillMaxWidth().weight(topReservedWeight))
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(bottomContentWeight),
            contentAlignment = Alignment.Center
        ) {
            if (horizontalLabel) {
                Text(
                    text = "$title  $percent%",
                    modifier = Modifier.clearAndSetSemantics {},
                    style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                    color = textColor,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Column(
                    modifier = Modifier.clearAndSetSemantics {},
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = title,
                        style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                        color = textColor,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$percent%",
                        style = MaterialTheme.typography.labelSmall,
                        color = textColor.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun edgeZoneColors(action: VideoEdgeSwipeAction, light: Boolean): Pair<Color, Color> {
    val colors = MaterialTheme.colorScheme
    return when (action) {
        VideoEdgeSwipeAction.BRIGHTNESS -> if (light) {
            Color(0xFFFFF0C2) to Color(0xFF3E3210)
        } else {
            Color(0xFF4B3E17) to Color(0xFFFFE599)
        }

        VideoEdgeSwipeAction.VOLUME -> if (light) {
            Color(0xFFCDEBFB) to Color(0xFF123647)
        } else {
            Color(0xFF183D4F) to Color(0xFFBBE7FC)
        }

        VideoEdgeSwipeAction.SPEED -> colors.tertiaryContainer to colors.onTertiaryContainer
        VideoEdgeSwipeAction.OFF -> colors.surface to colors.onSurfaceVariant
    }
}

@Composable
private fun <T> SwipeChoiceDialog(
    title: String,
    options: List<AppOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                options.forEach { option ->
                    val isSelected = option.id == selected
                    val source = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(
                                selected = isSelected,
                                interactionSource = source,
                                indication = LocalIndication.current,
                                role = Role.RadioButton,
                                onClick = { onSelect(option.id) }
                            )
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun SwipePercentSliderDialog(
    title: String,
    initialValue: Int,
    defaultValue: Int,
    range: IntRange,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var sliderValue by remember(initialValue) { mutableFloatStateOf(initialValue.toFloat()) }
    val roundedValue = sliderValue.roundToInt().coerceIn(range)

    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "$roundedValue%",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${range.first}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    AppSlider(
                        value = sliderValue,
                        onValueChange = { sliderValue = it },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${range.last}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = { sliderValue = defaultValue.toFloat() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = stringResource(R.string.player_swipe_reset),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = stringResource(R.string.cancel),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = { onConfirm(roundedValue) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = stringResource(R.string.confirm),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {}
    )
}

@Composable
private fun edgeActionLabel(action: VideoEdgeSwipeAction): String = when (action) {
    VideoEdgeSwipeAction.OFF -> stringResource(R.string.player_swipe_action_off)
    VideoEdgeSwipeAction.VOLUME -> stringResource(R.string.player_swipe_action_volume)
    VideoEdgeSwipeAction.BRIGHTNESS -> stringResource(R.string.player_swipe_action_brightness)
    VideoEdgeSwipeAction.SPEED -> stringResource(R.string.player_swipe_action_speed)
}

@Composable
private fun topActionLabel(action: VideoTopSwipeAction): String = when (action) {
    VideoTopSwipeAction.OFF -> stringResource(R.string.player_swipe_action_off)
    VideoTopSwipeAction.SPEED -> stringResource(R.string.player_swipe_action_speed)
}
