package com.subtitleedit.editor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.R
import com.subtitleedit.editor.*
import com.subtitleedit.util.settings.EditorAppearanceSettings
import com.subtitleedit.view.WaveformTimelineView

private val VideoGap = 2.dp
private val WaveBarHeight = 32.dp
private val WaveCorner = 4.dp
private val TimelineShape = RoundedCornerShape(bottomStart = WaveCorner, bottomEnd = WaveCorner)

@Composable
internal fun EditorMediaPanel(
    surfaces: EditorMediaViews,
    playback: EditorPlaybackController,
    waveform: EditorWaveformController,
    video: EditorVideoFullscreenController,
    actions: EditorMediaActions,
    appearance: EditorAppearanceSettings,
    fullscreen: Boolean,
    collapsed: Boolean,
    mixed: Boolean,
    picking: Boolean
) {
    val isVideo = playback.mediaType == EditorMediaType.VIDEO
    // The 8dp gutter plus 4dp inset aligns the timeline with the subtitle cards.
    val panel = if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
        .padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 4.dp)
    Surface(
        modifier = panel,
        shape = RoundedCornerShape(if (fullscreen) 0.dp else 8.dp),
        color = if (fullscreen) Color.Black else MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = if (fullscreen) 0.dp else 2.dp
    ) {
        // Shrink the graphics first in landscape, split screen and while the IME is open.
        // Leave enough room for the two control rows and at least one editable cue.
        BoxWithConstraints(Modifier.padding(if (fullscreen) 0.dp else 4.dp)) {
            val controls = dimensionResource(R.dimen.editor_video_controls_height)
            val videoHeight = when {
                !isVideo -> 0.dp
                collapsed -> controls * 2
                else -> appearance.videoHeightDp.dp
            }
            val requestedTimeline = appearance.waveformHeightDp.dp
            val reserved = WaveBarHeight + if (isVideo) VideoGap else AudioControlsHeight
            val budget = (maxHeight - reserved - 84.dp).coerceAtLeast(0.dp)
            // Retain the editor's original split on short screens. A larger video may use
            // spare space only after the requested timeline fits.
            val splitCap = (budget * 0.5f).coerceAtLeast(controls * 2)
            val videoCap = if (waveform.expanded) maxOf(splitCap, budget - requestedTimeline)
                else budget.coerceAtLeast(controls * 2)
            val viewportHeight = videoHeight.coerceAtMost(videoCap)
            val availableTimeline = (budget - viewportHeight).coerceAtLeast(0.dp)
            val timelineHeight = requestedTimeline.coerceAtMost(availableTimeline)
            val showTimeline = waveform.expanded && timelineHeight > 0.dp
            val videoBounds = if (fullscreen) Modifier.fillMaxSize()
                else Modifier.fillMaxWidth().height(viewportHeight)
            if (isVideo) {
                // The same AndroidView stays attached through mixed, inline and fullscreen modes.
                // Only its bounds change. The waveform and its controls receive touches above it.
                val bounds = if (mixed && !fullscreen && showTimeline) {
                    Modifier.fillMaxWidth().offset(y = viewportHeight + VideoGap + WaveBarHeight)
                        .height(timelineHeight).clip(TimelineShape)
                } else videoBounds
                NativeMediaSurface(surfaces.viewport, bounds.background(Color.Black))
            }
            Column(Modifier.fillMaxWidth()) {
                if (isVideo) {
                    EditorVideoPanel(
                        playback, video, fullscreen, collapsed, mixed, picking, videoBounds
                    )
                    if (!fullscreen) Spacer(Modifier.height(VideoGap))
                }
                if (!fullscreen) {
                    WaveformBar(waveform, actions, showTimeline)
                    if (showTimeline) {
                        // Base the track and ruler on the uncustomized layout, even if changing
                        // the waveform also changes how much room is left for a tall video.
                        val standard = (budget - videoHeight.coerceAtMost(splitCap))
                            .coerceIn(0.dp, EditorAppearanceSettings.DEFAULT_WAVEFORM_HEIGHT.dp)
                        val referencePx = with(LocalDensity.current) { standard.roundToPx() }
                        SideEffect { surfaces.timeline.referenceHeightPx = referencePx }
                        Box(
                            Modifier.fillMaxWidth().height(timelineHeight).clip(TimelineShape),
                            contentAlignment = Alignment.Center
                        ) {
                            NativeMediaSurface(surfaces.timeline, Modifier.fillMaxSize())
                            waveform.cacheButton?.let { button ->
                                FilledTonalButton(onClick = waveform::generateCache, enabled = button.enabled) {
                                    Text(button.label, maxLines = 1)
                                }
                            }
                        }
                    }
                    if (!isVideo) EditorAudioControls(playback)
                }
            }
        }
    }
}

private val WaveColor = Color(0xFFCCCCCC)

@Composable
private fun WaveformBar(controller: EditorWaveformController, actions: EditorMediaActions, showTimeline: Boolean) {
    val shape = if (showTimeline) RoundedCornerShape(topStart = WaveCorner, topEnd = WaveCorner)
        else RoundedCornerShape(WaveCorner)
    val spectrogram = controller.currentDisplayMode == WaveformTimelineView.DisplayMode.SPECTROGRAM
    val canScale = controller.expanded && !spectrogram
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(WaveBarHeight).clip(shape).background(colorResource(R.color.waveform_toolbar_bg))
    ) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).widthIn(min = maxWidth)
                .fillMaxHeight().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            WaveButton(R.string.activity_editor_contentdescription_02, onClick = controller::toggleExpanded) {
                Text(if (controller.expanded) "▼" else "▶", color = WaveColor, fontSize = 11.sp)
            }
            TimestampButton(controller)
            WaveButton(R.string.activity_editor_contentdescription_04, Modifier.size(28.dp),
                onClick = actions.transcribe, onLongClick = actions.transcribeSettings) {
                WaveIcon(R.drawable.ic_quick_transcribe)
            }
            WaveButton(R.string.quick_tts_selected_subtitles, Modifier.size(28.dp),
                onClick = actions.speak, onLongClick = actions.speechSettings) {
                WaveIcon(R.drawable.ic_tts)
            }
            WaveButton(R.string.quick_split_subtitle, Modifier.size(28.dp), onClick = actions.split) {
                WaveIcon(R.drawable.ic_quick_split)
            }
            Spacer(Modifier.weight(1f))
            WaveButton(R.string.activity_editor_contentdescription_05, Modifier.height(24.dp),
                onClick = controller::toggleDisplayMode) {
                Text(if (spectrogram) "频谱" else "波形", Modifier.padding(horizontal = 8.dp),
                    color = WaveColor, fontSize = 11.sp, maxLines = 1)
            }
            val tint = if (canScale) WaveColor else Color(0xFF555555)
            WaveButton(R.string.activity_editor_contentdescription_06, enabled = canScale,
                onClick = controller::zoomOut) {
                Text("−", color = tint, fontSize = 15.sp)
            }
            WaveButton(R.string.activity_editor_contentdescription_07, enabled = canScale,
                onClick = controller::zoomIn, onLongClick = controller::resetAmplitude) {
                Text("+", color = tint, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun WaveIcon(icon: Int) {
    Image(painterResource(icon), null, Modifier.size(22.dp))
}

private fun Modifier.waveButton(label: String): Modifier {
    val shape = RoundedCornerShape(3.dp)
    return clip(shape).background(Color(0xFF2C2C2C)).border(1.dp, Color(0xFF444444), shape)
        .semantics { contentDescription = label }
}

@Composable
private fun WaveButton(
    description: Int,
    modifier: Modifier = Modifier.size(24.dp),
    enabled: Boolean = true,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Box(
        modifier.waveButton(stringResource(description)).combinedClickable(
            enabled = enabled, role = Role.Button, onClick = onClick, onLongClick = onLongClick
        ), contentAlignment = Alignment.Center
    ) { content() }
}

@Composable
private fun TimestampButton(controller: EditorWaveformController) {
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier.size(28.dp).waveButton(stringResource(R.string.activity_editor_contentdescription_03))
            .semantics {
                role = Role.Button
                onLongClick {
                    controller.beginTimestamp()
                    controller.endTimestamp()
                    true
                }
            }
            .pointerInput(controller) {
                detectTapGestures(
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        controller.beginTimestamp()
                    },
                    onPress = {
                        try {
                            tryAwaitRelease()
                        } finally {
                            controller.endTimestamp()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) { WaveIcon(R.drawable.ic_insert_subtitle) }
}
