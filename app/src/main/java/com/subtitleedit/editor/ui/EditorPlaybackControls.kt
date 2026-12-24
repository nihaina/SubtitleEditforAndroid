package com.subtitleedit.editor.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.R
import com.subtitleedit.editor.EditorPlaybackController
import com.subtitleedit.editor.EditorVideoFullscreenController
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.util.TimeUtils

private val AudioSeekHeight = 28.dp
private val ControlSize = 32.dp
internal val AudioControlsHeight = AudioSeekHeight + ControlSize

@Composable
internal fun EditorAudioControls(playback: EditorPlaybackController) {
    Column(Modifier.fillMaxWidth()) {
        PlaybackSeekBar(playback, Modifier.fillMaxWidth().height(AudioSeekHeight),
            MaterialTheme.colorScheme.primary)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PlayButton(playback, video = false)
            Text(
                playback.speedLabel,
                Modifier.padding(start = 4.dp, end = 6.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(4.dp))
                    .clickable(enabled = playback.controlsEnabled, role = Role.Button,
                        onClick = playback::showSpeedInputDialog)
                    .semantics { contentDescription = "播放速度" }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                color = MaterialTheme.colorScheme.primary, fontSize = 11.sp
            )
            PlaybackClock(playback, video = false, Modifier.weight(1f))
            Text(TimeUtils.formatForDisplay(playback.durationMs), fontFamily = FontFamily.Monospace,
                fontSize = 11.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun EditorVideoPanel(
    playback: EditorPlaybackController,
    controller: EditorVideoFullscreenController,
    fullscreen: Boolean,
    collapsed: Boolean,
    mixed: Boolean,
    picking: Boolean,
    modifier: Modifier
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        playback.videoStatus?.let {
            Text(it, Modifier.widthIn(max = 260.dp).padding(12.dp), color = Color(0xDDFFFFFF), fontSize = 13.sp)
        }
        if (!picking) {
            AnimatedVisibility(playback.videoControlsVisible,
                enter = fadeIn(tween(180)), exit = fadeOut(tween(180))) {
                val insets = if (fullscreen) Modifier.windowInsetsPadding(
                    WindowInsets.displayCutout.union(WindowInsets.systemGestures).only(WindowInsetsSides.Horizontal)
                ) else Modifier
                val bar = Modifier.fillMaxWidth().height(dimensionResource(R.dimen.editor_video_controls_height))
                    .background(Color(0x26000000))
                // Keep the dismiss target behind the controls. A clickable parent would merge
                // the seek bar into the entire video and give it the wrong accessibility bounds.
                Spacer(
                    Modifier.fillMaxSize().background(if (collapsed && !fullscreen) Color.Black else Color.Transparent)
                        .clickable(remember { MutableInteractionSource() }, indication = null,
                            onClickLabel = "隐藏播放控制", onClick = playback::hideVideoControls)
                )
                Column(
                    Modifier.fillMaxSize().then(insets),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(bar, verticalAlignment = Alignment.CenterVertically) {
                        PlaybackClock(playback, video = true, Modifier.weight(1f).padding(start = 8.dp, end = 4.dp))
                        VideoMenu(controller, collapsed, mixed, fullscreen)
                    }
                    Row(bar, verticalAlignment = Alignment.CenterVertically) {
                        PlayButton(playback, video = true)
                        PlaybackSeekBar(playback, Modifier.weight(1f).fillMaxHeight(), Color.White)
                        Box(Modifier.width(40.dp).fillMaxHeight()
                            .clickable(enabled = playback.controlsEnabled, role = Role.Button,
                                onClick = playback::showSpeedInputDialog)
                            .semantics { contentDescription = "播放速度" },
                            contentAlignment = Alignment.Center) {
                            Text(playback.speedLabel, color = Color.White, fontSize = 12.sp, maxLines = 1)
                        }
                        ControlIcon(
                            if (fullscreen) R.drawable.ic_video_fullscreen_exit else R.drawable.ic_video_fullscreen,
                            if (fullscreen) R.string.editor_video_exit_fullscreen else R.string.editor_video_fullscreen,
                            onClick = controller::toggle
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoMenu(
    controller: EditorVideoFullscreenController, collapsed: Boolean, mixed: Boolean, fullscreen: Boolean
) {
    Box {
        ControlIcon(R.drawable.ic_more, R.string.editor_video_more) { controller.showMenu(true) }
        DropdownMenu(controller.menuOpen, onDismissRequest = { controller.showMenu(false) }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (collapsed && !fullscreen) R.string.editor_video_expand else R.string.editor_video_collapse)) },
                onClick = controller::toggleCollapsed
            )
            if (!mixed || fullscreen) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_video_mixed_display)) },
                    onClick = controller::mixWithWaveform
                )
            }
        }
    }
}

@Composable
private fun PlayButton(playback: EditorPlaybackController, video: Boolean) {
    val playing = playback.isCurrentlyPlaying
    ControlIcon(
        icon = if (playing) R.drawable.ic_video_pause else R.drawable.ic_video_play,
        label = when {
            !video -> R.string.activity_editor_contentdescription_08
            playing -> R.string.editor_video_pause
            else -> R.string.editor_video_play
        },
        color = if (video) Color.White else MaterialTheme.colorScheme.primary,
        enabled = playback.controlsEnabled, onClick = playback::togglePlayPause
    )
}

@Composable
private fun ControlIcon(
    icon: Int, label: Int, color: Color = Color.White, enabled: Boolean = true, onClick: () -> Unit
) {
    Box(Modifier.size(ControlSize).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), stringResource(label), Modifier.size(22.dp),
            tint = if (enabled) color else color.copy(alpha = .38f))
    }
}

@Composable
private fun PlaybackClock(playback: EditorPlaybackController, video: Boolean, modifier: Modifier) {
    val total = remember(playback.durationMs) { TimeUtils.formatForDisplay(playback.durationMs) }
    val time = TimeUtils.formatForDisplay(playback.currentPositionMs)
    Text(
        if (video) "$time / $total" else time, modifier,
        fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = if (video) Color(0xCCFFFFFF) else MaterialTheme.colorScheme.onSurface
    )
}

/** The clock may advance every frame. Only drawing and accessibility need the latest fraction. */
@Composable
private fun PlaybackSeekBar(playback: EditorPlaybackController, modifier: Modifier, color: Color) {
    val enabled = playback.controlsEnabled
    fun fraction() = (playback.currentPositionMs.toFloat() / playback.durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
    fun seek(value: Float): Boolean {
        if (!enabled) return false
        playback.changeSeekPosition(value)
        playback.finishSeek()
        return true
    }
    val tint = if (enabled) color else color.copy(alpha = .38f)
    Canvas(modifier
        .semantics {
            contentDescription = "播放进度"
            progressBarRangeInfo = ProgressBarRangeInfo(fraction(), 0f..1f)
            if (enabled) setProgress { seek(it) } else disabled()
        }
        .onKeyEvent {
            if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                Key.DirectionRight -> seek(fraction() + .05f)
                Key.DirectionLeft -> seek(fraction() - .05f)
                else -> false
            }
        }
        .focusable(enabled)
        .pointerInput(playback, enabled) {
            if (!enabled) return@pointerInput
            try {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val inset = 8.dp.toPx()
                    fun update(x: Float) = playback.changeSeekPosition((x - inset) / (size.width - 2 * inset).coerceAtLeast(1f))
                    update(down.position.x)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        update(change.position.x)
                        if (!change.pressed) break
                    }
                    playback.finishSeek()
                }
            } finally {
                playback.finishSeek()
            }
        }
    ) {
        val start = Offset(8.dp.toPx(), center.y)
        val end = Offset(size.width - start.x, center.y)
        val thumb = Offset(start.x + (end.x - start.x) * fraction(), center.y)
        drawLine(tint.copy(alpha = .35f), start, end, 2.dp.toPx(), StrokeCap.Round)
        drawLine(tint, start, thumb, 2.dp.toPx(), StrokeCap.Round)
        drawCircle(tint, 6.dp.toPx(), thumb)
    }
}

@Composable
internal fun PlaybackSpeedDialog(controller: EditorPlaybackController) {
    val focus = remember { FocusRequester() }
    var value by remember {
        val initial = controller.speedInputValue()
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    }
    val confirm = { controller.confirmSpeedInput(value.text) }
    AppDialog(
        onDismissRequest = controller::dismissSpeedInputDialog,
        title = { Text("设置播放速率") },
        text = {
            Column {
                Text("请输入倍数（0.25 ~ 4.0）")
                OutlinedTextField(
                    value, { value = it }, Modifier.fillMaxWidth().focusRequester(focus),
                    placeholder = { Text("例如：0.5、1.0、1.5、2.0") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { confirm() })
                )
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        },
        confirmButton = { TextButton(confirm) { Text("确定") } },
        dismissButton = { TextButton(controller::dismissSpeedInputDialog) { Text("取消") } }
    )
}
