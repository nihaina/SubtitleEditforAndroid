package com.subtitleedit.player

import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.subtitleedit.R
import com.subtitleedit.ui.components.pressScale
import kotlinx.coroutines.delay

@Composable
internal fun PlayerResumePrompt(
    offer: PlayerResumeOffer?,
    visible: Boolean,
    playing: Boolean,
    onAccept: (PlayerResumeOffer) -> Unit,
    onDismiss: (PlayerResumeOffer) -> Unit,
    onBoundsChanged: (Rect?) -> Unit,
    modifier: Modifier = Modifier
) {
    val show = visible && offer != null
    ResumePromptTimeout(offer, show && playing, onDismiss)
    val boundsChanged by rememberUpdatedState(onBoundsChanged)
    DisposableEffect(show) {
        onDispose { if (show) boundsChanged(null) }
    }
    var lastOffer by remember { mutableStateOf<PlayerResumeOffer?>(null) }
    SideEffect { if (offer != null) lastOffer = offer }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    AnimatedVisibility(
        visible = show,
        modifier = modifier,
        enter = slideInHorizontally(tween(240)) { direction * it / 3 } + fadeIn(tween(200)),
        exit = slideOutHorizontally(tween(180)) { direction * it / 3 } + fadeOut(tween(180))
    ) {
        val displayed = offer ?: lastOffer
        if (displayed != null) {
            ResumePromptBar(
                time = formatPlaybackTime(displayed.positionMs),
                enabled = show,
                onAccept = { onAccept(displayed) },
                onDismiss = { onDismiss(displayed) },
                modifier = Modifier.onGloballyPositioned { if (show) boundsChanged(it.boundsInRoot()) }
            )
        }
    }
}

@Composable
private fun ResumePromptBar(
    time: String,
    enabled: Boolean,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier
) {
    val shape = RoundedCornerShape(24.dp)
    val colors = MaterialTheme.colorScheme
    val outline = colors.outlineVariant
    val resumeLabel = stringResource(R.string.player_resume_offer_accessibility, time)
    val dismissLabel = stringResource(R.string.player_resume_offer_dismiss)
    val resumePress = remember { MutableInteractionSource() }
    val dismissPress = remember { MutableInteractionSource() }

    Box(modifier.widthIn(max = 320.dp).testTag("player-resume-offer")) {
        Box(
            Modifier.matchParentSize()
                .padding(vertical = 6.dp)
                .shadow(6.dp, shape)
                .background(colors.surfaceContainerHigh.copy(alpha = 0.80f), shape)
                .border(1.dp, outline, shape)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f, fill = false)
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .clickable(resumePress, indication = null, enabled = enabled, role = Role.Button, onClick = onAccept)
                    .semantics { contentDescription = resumeLabel }
                    .testTag("player-resume-accept")
                    .pressScale(resumePress)
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(R.drawable.ic_history), null, Modifier.size(16.dp), tint = colors.primary)
                Text(
                    stringResource(R.string.player_resume_offer, time),
                    modifier = Modifier.semantics { hideFromAccessibility() },
                    color = colors.onSurface,
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(Modifier.width(1.dp).height(18.dp).background(outline))
            Box(
                modifier = Modifier.size(48.dp)
                    .clip(shape)
                    .clickable(dismissPress, indication = null, enabled = enabled, role = Role.Button, onClick = onDismiss)
                    .semantics { contentDescription = dismissLabel }
                    .testTag("player-resume-dismiss")
                    .pressScale(dismissPress),
                contentAlignment = Alignment.Center
            ) {
                Icon(painterResource(R.drawable.ic_close), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ResumePromptTimeout(
    offer: PlayerResumeOffer?,
    playingWhileVisible: Boolean,
    onDismiss: (PlayerResumeOffer) -> Unit
) {
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    val context = LocalContext.current
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var touchExploration by remember(accessibility) { mutableStateOf(accessibility?.isTouchExplorationEnabled == true) }
    DisposableEffect(accessibility) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { touchExploration = it }
        accessibility?.addTouchExplorationStateChangeListener(listener)
        onDispose { accessibility?.removeTouchExplorationStateChangeListener(listener) }
    }
    val dismiss by rememberUpdatedState(onDismiss)
    val elapsed = remember(offer) { mutableLongStateOf(0L) }
    val counting = playingWhileVisible && resumed && !touchExploration
    LaunchedEffect(offer, counting) {
        if (offer == null || !counting) return@LaunchedEffect
        val started = SystemClock.elapsedRealtime()
        try {
            delay((10_000L - elapsed.longValue).coerceAtLeast(0L))
            dismiss(offer)
        } finally {
            elapsed.longValue += SystemClock.elapsedRealtime() - started
        }
    }
}
