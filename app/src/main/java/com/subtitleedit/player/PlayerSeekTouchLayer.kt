package com.subtitleedit.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import kotlin.math.abs
import kotlin.math.roundToLong

internal val SeekThumbSize = 20.dp
private val TargetWidth = 92.dp
private val TargetHeight = 48.dp
private val TargetOffset = 54.dp

internal enum class SeekTarget { JUMP, CANCEL }

@Composable
internal fun rememberPlayerSeekActions(): PlayerSeekActions {
    val density = LocalDensity.current
    val jumpFrom = rememberSaveable { mutableStateOf<Long?>(null) }
    return remember(density, jumpFrom) { PlayerSeekActions(density, jumpFrom) }
}

/** Positions are local to the gesture owner (the slider or the whole video surface). */
internal class PlayerSeekActions(density: Density, jumpFrom: MutableState<Long?>) {
    private val halfWidth = with(density) { TargetWidth.toPx() / 2 }
    private val halfHeight = with(density) { TargetHeight.toPx() / 2 }
    private val offset = with(density) { TargetOffset.toPx() }
    var center by mutableStateOf<Offset?>(null)
        private set
    var hovered by mutableStateOf<SeekTarget?>(null)
        private set
    var jumpFromMs by jumpFrom
        private set

    fun begin(anchor: Offset) {
        center = anchor
        hovered = null
    }

    fun move(point: Offset) {
        val relative = point - (center ?: return)
        hovered = when {
            abs(relative.y) > halfHeight -> null
            abs(relative.x + offset) <= halfWidth -> SeekTarget.JUMP
            abs(relative.x - offset) <= halfWidth -> SeekTarget.CANCEL
            else -> null
        }
    }

    fun reset() {
        center = null
        hovered = null
    }

    fun release(point: Offset, targetMs: Long, onCommit: (Long) -> Unit, onCancel: () -> Unit) {
        move(point)
        val action = hovered
        reset()
        if (action == null) {
            onCommit(targetMs)
        } else {
            onCancel()
            if (action == SeekTarget.JUMP) jumpFromMs = targetMs
        }
    }

    fun dismissDialog() { jumpFromMs = null }
}

@Composable
internal fun BoxScope.PlayerSeekActionsOverlay(
    actions: PlayerSeekActions,
    video: Boolean,
    durationMs: Long,
    onCommit: (Long) -> Unit
) {
    actions.center?.let { center ->
        val top = with(LocalDensity.current) { center.y.toDp() } - TargetHeight / 2
        val colors = MaterialTheme.colorScheme
        SeekTarget.entries.forEach { action ->
            val jump = action == SeekTarget.JUMP
            val active = actions.hovered == action
            val background = when {
                active -> if (jump) colors.primary else colors.error
                video -> Color.Black
                else -> colors.surfaceContainerHigh
            }
            Surface(
                modifier = Modifier.align(Alignment.TopCenter)
                    .absoluteOffset(x = if (jump) -TargetOffset else TargetOffset, y = top)
                    .requiredSize(TargetWidth, TargetHeight)
                    .testTag(if (jump) "player-seek-jump" else "player-seek-cancel")
                    .semantics { role = Role.Button; selected = active },
                shape = CircleShape,
                color = background.copy(alpha = if (active) 0.80f else 0.60f),
                contentColor = when {
                    active -> if (jump) colors.onPrimary else colors.onError
                    video -> Color.White
                    else -> colors.onSurface
                },
                shadowElevation = if (active) 4.dp else 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(stringResource(if (jump) R.string.player_seek_jump else R.string.cancel),
                        style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    actions.jumpFromMs?.let { initial ->
        PlayerSeekTimeDialog(initial, durationMs, onDismiss = actions::dismissDialog) {
            actions.dismissDialog()
            onCommit(it)
        }
    }
}

@Composable
internal fun PlayerSeekTouchLayer(
    durationMs: Long,
    video: Boolean,
    hasActionRow: Boolean,
    onPreview: (Long) -> Unit,
    onCommit: (Long) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val targetTop = if (hasActionRow) (-112).dp else (-64).dp
    val preview by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onCommit)
    val cancel by rememberUpdatedState(onCancel)
    val actions = rememberPlayerSeekActions()

    Box(modifier.pointerInput(durationMs, rtl, targetTop, actions) {
        val radius = SeekThumbSize.toPx() / 2
        val centerY = targetTop.toPx() + TargetHeight.toPx() / 2
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            down.consume()
            val width = size.width.toFloat()
            val track = (width - 2 * radius).coerceAtLeast(1f)
            fun timeAt(x: Float): Long {
                val fraction = ((x - radius) / track).coerceIn(0f, 1f)
                return (durationMs.toDouble() * if (rtl) 1f - fraction else fraction).roundToLong()
            }

            var released = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    change.consume()
                    val point = change.position
                    if (actions.center == null && (point - down.position).getDistance() > viewConfiguration.touchSlop) {
                        actions.begin(Offset(width / 2, centerY))
                    }
                    // Hover only highlights an action. Keep tracking x until release at any height.
                    val target = timeAt(point.x)
                    if (change.pressed) {
                        if (actions.center != null) {
                            actions.move(point)
                            preview(target)
                        }
                        continue
                    }
                    actions.release(point, target, commit, cancel)
                    released = true
                    break
                }
            } finally {
                if (!released) {
                    actions.reset()
                    cancel()
                }
            }
        }
    }) {
        PlayerSeekActionsOverlay(actions, video, durationMs, onCommit)
    }
}
