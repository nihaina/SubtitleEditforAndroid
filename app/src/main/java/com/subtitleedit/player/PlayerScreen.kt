package com.subtitleedit.player

import android.content.Intent
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.subtitleedit.R
import com.subtitleedit.ui.MediaCategoryRevealRequest
import com.subtitleedit.ui.settings.PlayerSwipeControlsSettingsActivity
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun PlayerScreen(
    viewModel: PlayerViewModel,
    onEditTags: () -> Unit = {},
    onPickSubtitle: () -> Unit = {},
    embedded: Boolean = false,
    interactionsEnabled: Boolean = true,
    onCollapse: (() -> Unit)? = null,
    onNavigateToCategory: ((MediaCategoryRevealRequest) -> Unit)? = null,
    embeddedArtworkBounds: Rect? = null,
    onLocate: ((String) -> Unit)? = null,
    onEnterPictureInPicture: (() -> Unit)? = null,
    inPictureInPicture: Boolean = false
) {
    if (embedded && inPictureInPicture) return
    val state by viewModel.state.collectAsState()
    val videoAudioMode = state.isVideo && state.audioMode
    val acceptsInput = interactionsEnabled && !inPictureInPicture
    if (embedded && acceptsInput && !state.showsVideo && state.lyricsVisible) {
        LifecycleResumeEffect(viewModel) {
            viewModel.setDetailedLyricsInForeground(true)
            onPauseOrDispose { viewModel.setDetailedLyricsInForeground(false) }
        }
    }
    val pageGradient = PlayerColors.pageGradient
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val density = LocalDensity.current
    val view = LocalView.current
    val volumeHaptics = remember(view) { PlayerVolumeHaptics(view) }
    val window = LocalActivity.current?.window
    val brightness = remember(window) { window?.let(::PlayerWindowBrightness) }
    val context = LocalContext.current
    val videoSwipe by viewModel.videoSwipeSettingsChanges.collectAsState(initial = viewModel.videoSwipeSettings)
    fun savePlayerBrightness() {
        val level = brightness?.takeChangedLevel() ?: return
        if (viewModel.videoSwipeSettings.rememberBrightness) viewModel.videoSwipeBrightness = level
    }
    LifecycleResumeEffect(brightness, state.showsVideo, acceptsInput) {
        if (state.showsVideo && acceptsInput && viewModel.videoSwipeSettings.rememberBrightness) {
            viewModel.videoSwipeBrightness?.let { brightness?.applySavedBrightness(it) }
        }
        onPauseOrDispose {
            savePlayerBrightness()
            brightness?.restore()
        }
    }
    LaunchedEffect(acceptsInput, state.showsVideo, videoSwipe.volumeBoostEnabled) {
        if (acceptsInput && state.showsVideo && !videoSwipe.volumeBoostEnabled) viewModel.clearVideoSwipeBoost()
    }
    var playerHeightPx by remember { mutableStateOf(0) }
    var topOverlayBounds by remember { mutableStateOf<Rect?>(null) }
    var bottomOverlayBounds by remember { mutableStateOf<Rect?>(null) }
    var resumePromptBounds by remember { mutableStateOf<Rect?>(null) }
    var audioEdgeBounds by remember { mutableStateOf<Rect?>(null) }
    var videoEdgeBounds by remember { mutableStateOf<Rect?>(null) }
    var expandedAudioTopInset by remember(configuration.screenWidthDp, configuration.screenHeightDp,
        landscape, configuration.fontScale, density.density, state.isVideo) {
        mutableStateOf<Float?>(null)
    }
    var expandedAudioBottomInset by remember(configuration.screenWidthDp, configuration.screenHeightDp,
        landscape, configuration.fontScale, density.density, state.isVideo) {
        mutableStateOf<Float?>(null)
    }
    var gestureOrigin by remember { mutableStateOf(Offset.Zero) }
    val currentTopOverlay by rememberUpdatedState(topOverlayBounds)
    val currentBottomOverlay by rememberUpdatedState(bottomOverlayBounds)
    val currentResumePrompt by rememberUpdatedState(resumePromptBounds)
    val currentAudioEdge by rememberUpdatedState(audioEdgeBounds)
    val currentVideoEdge by rememberUpdatedState(videoEdgeBounds)
    val currentGestureOrigin by rememberUpdatedState(gestureOrigin)
    val entryId = state.currentTrack?.queueEntryId
    val swipeSeek = if (acceptsInput && state.isVideo && state.ready && state.durationMs > 0 && !state.controlsLocked) {
        key(entryId) { rememberPlayerSeekActions() }
    } else null
    val collapseGestureHeightPx = with(density) { if (embedded) 112.dp.toPx() else 0f }
    var videoLockActivity by remember(state.currentTrack?.path) { mutableStateOf(0L) }
    var audioRestoreActivity by remember(state.currentTrack?.path) { mutableStateOf(0L) }
    LaunchedEffect(state.controlsVisible) {
        if (state.controlsVisible) audioRestoreActivity = 0L
    }
    val audioButtonTopPadding = expandedAudioTopInset?.let {
        with(density) { it.coerceAtLeast(0f).toDp() }
    } ?: 64.dp
    val audioButtonBottomPadding = expandedAudioBottomInset?.let {
        with(density) { it.coerceAtLeast(0f).toDp() }
    } ?: if (landscape) 132.dp else 204.dp
    // A video keeps its audio content in the same viewport while the controls fade.
    val reserveControlsSpace = state.controlsVisible || videoAudioMode
    val audioContentTopPadding = if (reserveControlsSpace) audioButtonTopPadding else 0.dp
    val audioContentBottomPadding = if (reserveControlsSpace) audioButtonBottomPadding else 0.dp
    BackHandler(enabled = embedded && acceptsInput && onCollapse != null && !state.controlsLocked &&
        state.panel == PlayerPanel.NONE && !state.showTrackInfoDialog && !state.showPlaylistPickerDialog && !state.showEndBehaviorDialog) {
        onCollapse?.invoke()
    }
    BackHandler(enabled = !embedded && acceptsInput && state.lyricsVisible && !state.showsVideo && state.panel == PlayerPanel.NONE &&
        !state.showTrackInfoDialog && !state.showPlaylistPickerDialog && !state.showEndBehaviorDialog) {
        viewModel.setLyricsVisible(false)
    }
    BackHandler(enabled = acceptsInput && state.isVideo && state.controlsLocked) {
        viewModel.setVideoControlsLocked(false)
    }
    MaterialTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("player-screen")
                .semantics { testTagsAsResourceId = true }
                .onGloballyPositioned { gestureOrigin = it.positionInRoot(); playerHeightPx = it.size.height }
                .then(when {
                    embedded -> Modifier
                    inPictureInPicture || state.showsVideo -> Modifier.background(Color.Black)
                    else -> Modifier.background(pageGradient)
                })
                .then(if (acceptsInput) Modifier else Modifier
                    .clearAndSetSemantics {}
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    })
                .pointerInput(state.currentTrack?.path, state.showsVideo, state.durationMs, state.controlsLocked,
                    acceptsInput, collapseGestureHeightPx, brightness, videoSwipe, swipeSeek) {
                    if (!acceptsInput) return@pointerInput
                    var action = PlayerDragAction.NONE
                    var lastVolumeHapticAt = 0L
                    val steps = PlayerSwipeSteps()
                    fun cancelSwipeSeek() {
                        swipeSeek?.reset()
                        viewModel.clearSeekPreview()
                    }
                    fun outsideOverlays(position: Offset): Boolean {
                        val point = position + currentGestureOrigin
                        return currentTopOverlay?.contains(point) != true &&
                            currentBottomOverlay?.contains(point) != true &&
                            (viewModel.state.value.resumeOffer == null || currentResumePrompt?.contains(point) != true)
                    }
                    try {
                        detectDragGestures(
                            orientationLock = null,
                            onDragStart = start@{ down, slopTrigger, _ ->
                                action = PlayerDragAction.NONE
                                val current = viewModel.state.value
                                lastVolumeHapticAt = 0L
                                steps.reset()
                                // Only the initial press is excluded by the controls; an accepted
                                // video drag keeps ownership as it crosses into either overlay.
                                val point = down.position + currentGestureOrigin
                                if (current.controlsLocked || current.panel != PlayerPanel.NONE || !outsideOverlays(down.position) ||
                                    current.showTrackInfoDialog || current.showPlaylistPickerDialog || current.showEndBehaviorDialog ||
                                    currentAudioEdge?.contains(point) == true || currentVideoEdge?.contains(point) == true) return@start
                                val motion = slopTrigger.position - down.position
                                val horizontal = abs(motion.x) >= abs(motion.y)
                                val outsideCollapse = down.position.y >= collapseGestureHeightPx
                                val region = videoSwipe.regionAt(down.position.x, size.width)
                                action = when {
                                    horizontal && current.showsVideo && current.ready &&
                                        videoSwipe.topAction == PlayerSwipeAction.SPEED &&
                                        down.position.y < size.height * videoSwipe.topHeightPercent / 100f -> PlayerDragAction.SPEED_HORIZONTAL
                                    !outsideCollapse -> PlayerDragAction.NONE
                                    horizontal && swipeSeek != null && (!current.showsVideo || videoSwipe.seekEnabled) -> PlayerDragAction.SEEK
                                    horizontal -> PlayerDragAction.NONE
                                    current.showsVideo -> {
                                        when (region) {
                                            PlayerSwipeRegion.LEFT -> videoSwipe.leftAction
                                            PlayerSwipeRegion.RIGHT -> videoSwipe.rightAction
                                            PlayerSwipeRegion.CENTER -> PlayerSwipeAction.OFF
                                        }.toDragAction()
                                    }
                                    // Vertical swipes in the audio lyric list belong to the list.
                                    !current.lyricsVisible -> PlayerDragAction.VOLUME
                                    else -> PlayerDragAction.NONE
                                }
                                when (action) {
                                    PlayerDragAction.SEEK -> {
                                        val controlsTop = currentBottomOverlay?.top?.minus(currentGestureOrigin.y)
                                        val bottom = controlsTop ?: (size.height - 32.dp.toPx())
                                        val defaultY = bottom - 40.dp.toPx()
                                        // Keep an ordinary horizontal swipe clear of the buttons.
                                        val y = if (abs(down.position.y - defaultY) < 40.dp.toPx()) {
                                            defaultY - 72.dp.toPx()
                                        } else defaultY
                                        swipeSeek?.begin(Offset(size.width / 2f, y.coerceAtLeast(24.dp.toPx())))
                                    }
                                    PlayerDragAction.BRIGHTNESS -> brightness?.begin()
                                    PlayerDragAction.VOLUME -> viewModel.beginVolumeGesture()
                                    else -> Unit
                                }
                            },
                            onDragEnd = { up ->
                                if (action == PlayerDragAction.BRIGHTNESS) savePlayerBrightness()
                                if (action == PlayerDragAction.VOLUME) viewModel.endVolumeGesture(completed = true)
                                if (action == PlayerDragAction.SEEK) {
                                    val current = viewModel.state.value
                                    val target = current.seekPreviewMs
                                    if (swipeSeek != null && target != null && current.currentTrack?.queueEntryId == entryId &&
                                        current.ready && !current.controlsLocked) {
                                        swipeSeek.release(up.position, target, { viewModel.seekTo(it) }, viewModel::clearSeekPreview)
                                    } else cancelSwipeSeek()
                                }
                                action = PlayerDragAction.NONE
                            },
                            onDragCancel = {
                                if (action == PlayerDragAction.BRIGHTNESS) savePlayerBrightness()
                                if (action == PlayerDragAction.VOLUME) viewModel.endVolumeGesture()
                                if (action == PlayerDragAction.SEEK) cancelSwipeSeek()
                                action = PlayerDragAction.NONE
                            }
                        ) { change, amount ->
                            val current = viewModel.state.value
                            if (current.controlsLocked) {
                                change.consume()
                                return@detectDragGestures
                            }
                            when (action) {
                                PlayerDragAction.SEEK -> if (current.durationMs > 0 && size.width > 0) {
                                    swipeSeek?.move(change.position)
                                    val sensitivity = if (current.showsVideo) videoSwipe.seekSensitivityPercent / 100f else 1f
                                    val delta = (amount.x / size.width * current.durationMs * 1.6f * sensitivity).toLong()
                                    val base = current.seekPreviewMs ?: current.positionMs
                                    viewModel.seekTo((base + delta).coerceIn(0, current.durationMs), fromGesture = true)
                                }
                                PlayerDragAction.BRIGHTNESS -> if (size.height > 0) {
                                    val delta = -amount.y / size.height * (100f / videoSwipe.brightnessSensitivityPercent)
                                    brightness?.adjust(delta, videoSwipe.autoBrightnessGestureEnabled)?.let { level ->
                                        if (level == BRIGHTNESS_OVERRIDE_NONE) {
                                            viewModel.hint(R.string.player_swipe_brightness_system)
                                        } else {
                                            viewModel.hint(context.getString(
                                                R.string.player_swipe_brightness_value, (level * 100f).roundToInt()
                                            ))
                                        }
                                    }
                                }
                                PlayerDragAction.SPEED_HORIZONTAL, PlayerDragAction.SPEED_VERTICAL -> {
                                    val distance = if (action == PlayerDragAction.SPEED_HORIZONTAL) amount.x else -amount.y
                                    val speedSteps = steps.take(distance, 32.dp.toPx() * videoSwipe.speedSensitivityPercent / 100f)
                                    if (speedSteps != 0) viewModel.adjustVideoSwipeSpeed(speedSteps * videoSwipe.speedStep)
                                }
                                PlayerDragAction.VOLUME -> {
                                    val sensitivity = if (current.showsVideo) videoSwipe.volumeSensitivityPercent / 100f else 1f
                                    val delta = if (current.showsVideo && videoSwipe.volumeSteps > 0) {
                                        val volumeSteps = steps.take(-amount.y, 16.dp.toPx() * sensitivity)
                                        volumeSteps * 100f / videoSwipe.volumeSteps
                                    } else -amount.y / 14f / sensitivity
                                    if (delta == 0f) return@detectDragGestures
                                    val result = viewModel.adjustVolumeGesture(delta, videoSwipe.volumeBoostEnabled.takeIf { current.showsVideo })
                                    val now = SystemClock.uptimeMillis()
                                    if (result.feedback == PlayerVolumeFeedback.BOUNDARY ||
                                        result.feedback == PlayerVolumeFeedback.LIGHT &&
                                        (lastVolumeHapticAt == 0L || now - lastVolumeHapticAt >= 90L)) {
                                        volumeHaptics.perform(result.feedback)
                                        lastVolumeHapticAt = now
                                    }
                                }
                                PlayerDragAction.NONE -> Unit
                            }
                        }
                    } finally {
                        if (action == PlayerDragAction.BRIGHTNESS) savePlayerBrightness()
                        if (action == PlayerDragAction.VOLUME) viewModel.endVolumeGesture()
                        if (action == PlayerDragAction.SEEK) cancelSwipeSeek()
                    }
                }
                .pointerInput(state.currentTrack?.path, acceptsInput) {
                    if (!acceptsInput) return@pointerInput
                    detectTapGestures(
                        onTap = {
                            val current = viewModel.state.value
                            if (current.controlsLocked) videoLockActivity++
                            else if (current.isVideo) viewModel.setControlsVisible(!current.controlsVisible)
                            else if (!current.controlsVisible) audioRestoreActivity++
                        },
                        onDoubleTap = { offset ->
                            if (viewModel.state.value.controlsLocked) videoLockActivity++
                            else {
                                val left = offset.x < size.width / 2f
                                viewModel.skipBy(if (left) -15_000L else 15_000L)
                            }
                        }
                    )
                }
        ) {
            if (!embedded) {
                AndroidView(
                    factory = { context -> PlayerMpvView(context).also { viewModel.attach(it) } },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { viewModel.detach(it) }
                )
            }
            if (inPictureInPicture) return@Box
            if (!state.showsVideo) {
                PlayerAudioContent(
                    modifier = Modifier.fillMaxSize().then(when {
                        videoAudioMode -> Modifier.background(PlayerColors.VideoAudioBackground)
                        !embedded || state.lyricsVisible -> Modifier.background(pageGradient)
                        else -> Modifier
                    }),
                    videoAudioMode = videoAudioMode
                ) {
                    key(state.currentTrack?.path) {
                        if (state.lyricsVisible) {
                            key(state.selectedSubtitleId) {
                                PlayerLyricsView(
                                    lines = state.lyricLines,
                                    positionMs = state.seekPreviewMs ?: state.positionMs,
                                    subtitleText = state.subtitleText,
                                    loading = state.lyricsLoading,
                                    fontSize = state.subtitleFontSize,
                                    lineSpacing = state.audioSubtitleLineSpacing,
                                    paragraphSpacing = state.audioSubtitleParagraphSpacing,
                                    alignment = state.audioSubtitleAlignment,
                                    onSeek = { viewModel.seekTo(it) },
                                    onOpenSubtitles = { viewModel.openPanel(PlayerPanel.SUBTITLE) },
                                    onRetry = if (state.lyricsLoadFailed) viewModel::retryLyrics else null,
                                    onUserScroll = {
                                        if (!viewModel.state.value.controlsVisible) audioRestoreActivity++
                                    },
                                    modifier = Modifier.fillMaxSize().padding(
                                        top = audioContentTopPadding, bottom = audioContentBottomPadding
                                    )
                                )
                            }
                        } else {
                            if (state.isVideo) {
                                PlayerVideoAudioMode(
                                    subtitleText = state.subtitleText,
                                    fontSize = state.subtitleFontSize,
                                    lineSpacing = state.audioSubtitleLineSpacing,
                                    alignment = state.audioSubtitleAlignment,
                                    onShowLyrics = viewModel::toggleLyrics,
                                    modifier = Modifier.fillMaxSize().padding(
                                        top = audioContentTopPadding, bottom = audioContentBottomPadding
                                    )
                                )
                            } else if (embedded) {
                                PlayerAudioArtworkHitTarget(embeddedArtworkBounds, gestureOrigin,
                                    acceptsInput, viewModel::toggleLyrics,
                                    Modifier.align(Alignment.TopStart))
                            } else {
                                PlayerAudioVisual(state.playing, state.loudness, state.loudnessSampleId, state.showLoudnessWaveform,
                                    Modifier.padding(bottom = if (landscape) 24.dp else 120.dp),
                                    trackPath = state.currentTrack?.path,
                                    onArtworkClick = viewModel::toggleLyrics)
                            }
                        }
                    }
                }
            }

            PlayerHintOverlay(
                hint = state.gestureHint,
                onDismiss = viewModel::clearHint,
                autoDismiss = !state.volumeGestureActive,
                modifier = Modifier.align(Alignment.Center)
            )

            val showAudioControlsToggle = !state.isVideo && state.panel == PlayerPanel.NONE &&
                !state.showTrackInfoDialog && !state.showPlaylistPickerDialog && !state.showEndBehaviorDialog
            if ((videoAudioMode || showAudioControlsToggle) && !state.controlsVisible && playerHeightPx > 0 &&
                (expandedAudioTopInset == null || expandedAudioBottomInset == null)) {
                MeasurePlayerAudioControls(state, viewModel, landscape) { topHeight, bottomHeight ->
                    expandedAudioTopInset = topHeight.toFloat()
                    expandedAudioBottomInset = bottomHeight.toFloat()
                }
            }
            if (showAudioControlsToggle) {
                Box(Modifier.fillMaxSize().padding(top = audioButtonTopPadding, bottom = audioButtonBottomPadding)) {
                    PlayerAudioControlsToggle(
                        controlsVisible = state.controlsVisible,
                        revealActivity = audioRestoreActivity,
                        onToggleControls = {
                            val visible = viewModel.state.value.controlsVisible
                            viewModel.setControlsVisible(!visible)
                            if (visible) audioRestoreActivity++
                        },
                        modifier = Modifier.align(Alignment.CenterEnd),
                        onBoundsChanged = { audioEdgeBounds = it }
                    )
                }
            }

            state.error?.let { error ->
                Text(
                    text = error,
                    color = PlayerColors.Danger,
                    fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.Center).padding(28.dp)
                        .clip(CircleShape).background(PlayerColors.Surface)
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                )
            }

            AnimatedVisibility(
                visible = state.controlsVisible,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(220))
            ) {
                PlayerControlOverlay(state.isVideo, top = true, onBoundsChanged = {
                    topOverlayBounds = it
                    if (it != null) expandedAudioTopInset = it.bottom - gestureOrigin.y
                }) {
                    PlayerTopControls(state, viewModel, landscape, onCollapse, onEnterPictureInPicture)
                }
            }

            AnimatedVisibility(
                visible = state.controlsVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(220))
            ) {
                PlayerControlOverlay(state.isVideo, top = false, onBoundsChanged = {
                    bottomOverlayBounds = it
                    if (it != null) expandedAudioBottomInset = playerHeightPx - it.top + gestureOrigin.y
                }) {
                    PlayerControls(state, viewModel, landscape, acceptsInput)
                }
            }

            if (swipeSeek != null) {
                PlayerSeekActionsOverlay(swipeSeek, video = true, durationMs = state.durationMs) { target ->
                    val current = viewModel.state.value
                    if (current.ready && current.currentTrack?.queueEntryId == entryId) viewModel.seekTo(target)
                }
            }

            val topControls = topOverlayBounds
            val safeDrawing = WindowInsets.safeDrawing
            val promptTop = with(density) {
                maxOf(safeDrawing.getTop(this).toFloat(), (topControls?.bottom ?: gestureOrigin.y) - gestureOrigin.y)
                    .toDp()
            } + 8.dp
            val animatedPromptTop by animateDpAsState(promptTop, tween(220), label = "resume-prompt-position")
            val promptBottom = with(density) {
                ((bottomOverlayBounds?.top ?: (gestureOrigin.y + playerHeightPx)) - gestureOrigin.y)
                    .coerceAtLeast(0f).toDp()
            }
            val promptVisible = acceptsInput && state.ready && !state.controlsLocked &&
                state.error == null && state.panel == PlayerPanel.NONE && !state.showTrackInfoDialog &&
                !state.showPlaylistPickerDialog && !state.showEndBehaviorDialog &&
                (!state.controlsVisible || topControls != null) &&
                promptBottom - maxOf(promptTop, animatedPromptTop) >= 48.dp
            PlayerResumePrompt(
                offer = state.resumeOffer,
                visible = promptVisible,
                playing = state.playing,
                onAccept = viewModel::acceptResumeOffer,
                onDismiss = viewModel::dismissResumeOffer,
                onBoundsChanged = { resumePromptBounds = it },
                modifier = Modifier.align(Alignment.TopEnd)
                    .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(top = maxOf(promptTop, animatedPromptTop), start = 16.dp, end = if (landscape) 16.dp else 12.dp)
            )

            if (acceptsInput) {
                if (state.showEndBehaviorDialog) {
                    PlayerEndBehaviorDialog(
                        mode = state.mode,
                        behavior = state.endBehavior,
                        onDismiss = viewModel::closeEndBehaviorDialog,
                        onConfirm = viewModel::applyEndBehavior
                    )
                }
                PlayerPanelSheet(
                    state = state,
                    viewModel = viewModel,
                    onPickSubtitle = onPickSubtitle,
                    onOpenSwipeControls = {
                        context.startActivity(Intent(context, PlayerSwipeControlsSettingsActivity::class.java))
                    }
                )

                PlayerTrackInfoDialog(
                    state = state,
                    onDismiss = viewModel::closeTrackInfoDialog,
                    onEditTags = onEditTags,
                    onNavigateToCategory = onNavigateToCategory,
                    onLocate = onLocate
                )

                PlayerPlaylistPickerDialog(
                    state = state,
                    onDismiss = viewModel::closePlaylistPickerDialog,
                    onCreatePlaylist = viewModel::createUserPlaylist,
                    onConfirmAdd = viewModel::addCurrentTrackToPlaylists
                )
            }

            if (state.isVideo && state.controlsLocked) {
                // Shield exiting controls too; only the edge unlock button remains interactive.
                Box(Modifier.fillMaxSize().testTag("player-video-lock-shield").pointerInput(state.currentTrack?.path) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false).consume()
                        videoLockActivity++
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                            videoLockActivity++
                        } while (event.changes.any { it.pressed })
                    }
                })
            }
            if (state.isVideo && state.panel == PlayerPanel.NONE &&
                !state.showTrackInfoDialog && !state.showPlaylistPickerDialog && !state.showEndBehaviorDialog) {
                PlayerVideoLockControl(
                    locked = state.controlsLocked,
                    controlsVisible = state.controlsVisible,
                    revealActivity = videoLockActivity,
                    onToggleLock = { viewModel.setVideoControlsLocked(!viewModel.state.value.controlsLocked) },
                    modifier = Modifier.align(Alignment.CenterEnd),
                    onBoundsChanged = { videoEdgeBounds = it }
                )
            }
        }
    }
}

private val LocalVideoControls = staticCompositionLocalOf { false }

/** A hidden rotation/recreation needs current bar sizes without drawing or placing their controls. */
@Composable
private fun MeasurePlayerAudioControls(
    state: PlayerUiState,
    viewModel: PlayerViewModel,
    landscape: Boolean,
    onMeasured: (Int, Int) -> Unit
) {
    SubcomposeLayout { constraints ->
        val barConstraints = constraints.copy(minHeight = 0)
        val top = subcompose("top") { PlayerTopControls(state, viewModel, landscape) }
            .single().measure(barConstraints)
        val bottom = subcompose("bottom") { PlayerControls(state, viewModel, landscape) }
            .single().measure(barConstraints)
        onMeasured(top.height, bottom.height)
        layout(0, 0) {}
    }
}

/** The scrim lives inside AnimatedVisibility so it fades with the controls. */
@Composable
private fun PlayerControlOverlay(
    video: Boolean,
    top: Boolean,
    onBoundsChanged: (Rect?) -> Unit,
    content: @Composable () -> Unit
) {
    val boundsChanged by rememberUpdatedState(onBoundsChanged)
    DisposableEffect(Unit) {
        onDispose { boundsChanged(null) }
    }
    val scrim = Color.Black.copy(alpha = 0.26f)
    val modifier = Modifier.fillMaxWidth()
        .testTag(if (top) "player-top-overlay" else "player-bottom-overlay")
        .onGloballyPositioned { boundsChanged(it.boundsInRoot()) }
        .then(if (video) Modifier.background(Brush.verticalGradient(
            if (top) listOf(scrim, Color.Transparent) else listOf(Color.Transparent, scrim)
        )) else Modifier)
    CompositionLocalProvider(LocalVideoControls provides video) {
        Box(modifier) { content() }
    }
}

private object PlayerControlColors {
    val Foreground: Color @Composable get() = if (LocalVideoControls.current) Color.White else PlayerColors.OnDark
    val Secondary: Color @Composable get() = if (LocalVideoControls.current) Color.White.copy(alpha = 0.85f) else PlayerColors.OnDarkVariant
    val Accent: Color @Composable get() = if (LocalVideoControls.current) Color.White else PlayerColors.Accent
    val Surface: Color @Composable get() = if (LocalVideoControls.current) Color.Black.copy(alpha = 0.18f) else PlayerColors.SurfaceHigh
    val PlayBackground: Brush @Composable get() = if (LocalVideoControls.current)
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0.9f)))
        else PlayerColors.accentBrush
    val PlayForeground: Color @Composable get() = if (LocalVideoControls.current) Color.Black else PlayerColors.Background
}

private enum class PlayerDragAction { NONE, SEEK, VOLUME, BRIGHTNESS, SPEED_HORIZONTAL, SPEED_VERTICAL }

private fun PlayerSwipeAction.toDragAction(): PlayerDragAction = when (this) {
    PlayerSwipeAction.OFF -> PlayerDragAction.NONE
    PlayerSwipeAction.VOLUME -> PlayerDragAction.VOLUME
    PlayerSwipeAction.BRIGHTNESS -> PlayerDragAction.BRIGHTNESS
    PlayerSwipeAction.SPEED -> PlayerDragAction.SPEED_VERTICAL
}

@Composable
private fun playerTopCutoutInsets(landscape: Boolean): WindowInsets =
    if (landscape) WindowInsets(0, 0, 0, 0)
    else WindowInsets.displayCutout.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

@Composable
private fun PlayerTopControls(
    state: PlayerUiState,
    viewModel: PlayerViewModel,
    landscape: Boolean,
    onCollapse: (() -> Unit)? = null,
    onEnterPictureInPicture: (() -> Unit)? = null
) {
    if (!state.isVideo) {
        PlayerTopBar(state, viewModel, landscape, onCollapse)
        return
    }
    Column(Modifier.windowInsetsPadding(playerTopCutoutInsets(landscape))) {
        PlayerTopBar(state, viewModel, landscape, onCollapse)
        PlayerVideoQuickControls(
            pictureInPictureEnabled = onEnterPictureInPicture != null && state.showsVideo && state.ready,
            muted = state.muted,
            mirrored = state.mirrored,
            audioMode = state.audioMode,
            onPictureInPicture = { onEnterPictureInPicture?.invoke() },
            onToggleMute = viewModel::toggleMute,
            onToggleMirror = viewModel::toggleMirror,
            onToggleAudioMode = viewModel::toggleAudioMode,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

@Composable
private fun PlayerTopBar(
    state: PlayerUiState,
    viewModel: PlayerViewModel,
    landscape: Boolean,
    onCollapse: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("player-top-bar")
            .windowInsetsPadding(playerTopCutoutInsets(landscape))
            .padding(horizontal = 8.dp, vertical = if (landscape) 2.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onCollapse ?: viewModel::requestFinish,
            modifier = Modifier.size(if (landscape) 42.dp else 48.dp).testTag("player-back")) {
            Icon(
                painterResource(if (onCollapse == null) R.drawable.ic_back else R.drawable.ic_arrow_right),
                contentDescription = stringResource(if (onCollapse == null) R.string.tools_navigate_back else R.string.player_collapse),
                modifier = if (onCollapse == null) Modifier else Modifier.rotate(90f),
                tint = PlayerControlColors.Foreground
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                text = state.currentTrack?.name.orEmpty(),
                color = PlayerControlColors.Foreground,
                fontSize = if (landscape) 14.sp else 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = when {
                state.sleepTimer.active ->
                    stringResource(R.string.player_timer_remaining, PlayerSleepTimerPolicy.formatRemaining(state.sleepRemainingMs))
                state.scheduledStartRemainingMs != null ->
                    stringResource(R.string.player_timer_remaining, PlayerSleepTimerPolicy.formatRemaining(state.scheduledStartRemainingMs))
                else -> stringResource(R.string.player_queue_position, state.currentIndex + 1, state.playlist.size)
            }
            Text(
                text = subtitle,
                color = PlayerControlColors.Secondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (landscape) {
            PlayerQuickActionsRow(state, viewModel, compact = true)
            PlayerToolsRow(state, viewModel, compact = true)
        }
        IconButton(onClick = { viewModel.openPanel(PlayerPanel.TIMER) },
            modifier = Modifier.size(if (landscape) 42.dp else 48.dp).testTag("player-timer")) {
            Icon(
                painterResource(R.drawable.ic_player_alarm),
                contentDescription = stringResource(R.string.player_panel_timer),
                tint = if (state.sleepTimer.active || state.scheduledStartRemainingMs != null)
                    PlayerControlColors.Accent else PlayerControlColors.Secondary
            )
        }
        IconButton(onClick = { viewModel.openPanel(PlayerPanel.SETTINGS) },
            modifier = Modifier.size(if (landscape) 42.dp else 48.dp)) {
            Icon(
                painterResource(R.drawable.ic_settings),
                contentDescription = stringResource(R.string.player_panel_settings),
                tint = PlayerControlColors.Secondary
            )
        }
    }
}

@Composable
private fun PlayerControls(
    state: PlayerUiState,
    viewModel: PlayerViewModel,
    landscape: Boolean,
    acceptsInput: Boolean = false
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("player-controls")
            .windowInsetsPadding(if (landscape) WindowInsets(0, 0, 0, 0)
                else WindowInsets.displayCutout.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(horizontal = 8.dp)
            .padding(bottom = if (landscape) 6.dp else 8.dp)
    ) {
        if (!landscape) {
            if (state.currentTrack != null && !state.isVideo && !state.lyricsVisible &&
                state.showAudioQualityInfo && state.audioQualitySummary.isNotBlank()
            ) {
                Text(
                    text = state.audioQualitySummary,
                    color = Color(0xFFCBB892),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 2.dp)
                        .testTag("player-audio-quality-info")
                )
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).offset(y = 8.dp).zIndex(1f),
                verticalAlignment = Alignment.CenterVertically) {
                PlayerQuickActionsRow(state, viewModel)
                if (!state.showsVideo && state.lyricsVisible) {
                    PlayerLyricsSource(state, viewModel, Modifier.weight(1f))
                }
            }
        } else if (!state.showsVideo && state.lyricsVisible) {
            Row(Modifier.fillMaxWidth().offset(y = 8.dp).zIndex(1f), horizontalArrangement = Arrangement.End) {
                PlayerLyricsSource(state, viewModel, Modifier.fillMaxWidth(0.55f))
            }
        }
        val entryId = state.currentTrack?.queueEntryId
        PlayerSeekBar(
            state = state,
            onSeekPreview = { viewModel.seekTo(it, fromGesture = true) },
            onSeekFinished = { target ->
                val current = viewModel.state.value
                if (current.ready && current.currentTrack?.queueEntryId == entryId) viewModel.seekTo(target)
            },
            onSeekCancelled = viewModel::clearSeekPreview,
            acceptsInput = acceptsInput,
            modifier = Modifier.padding(horizontal = 12.dp).zIndex(2f)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("player-transport-row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            PlayerTransportIcon(R.drawable.ic_skip_previous, R.string.player_previous, state.hasPrevious,
                tag = "player-previous", onClick = viewModel::previous)
            PlayerTransportIcon(R.drawable.ic_history, R.string.player_seek_back, state.ready, onClick = { viewModel.skipBy(-15_000L) })
            PlayerPlayButton(state.playing, video = state.isVideo, tag = "player-play", onClick = viewModel::togglePlay)
            PlayerTransportIcon(R.drawable.ic_seek_back, R.string.player_seek_forward, state.ready, onClick = { viewModel.skipBy(15_000L) })
            PlayerTransportIcon(R.drawable.ic_skip_next, R.string.player_next, state.hasNext,
                tag = "player-next", onClick = viewModel::next)
        }
        if (!landscape) {
            Spacer(Modifier.height(6.dp))
            Box(Modifier.padding(horizontal = 12.dp)) {
                PlayerToolsRow(state, viewModel, compact = false)
            }
        }
    }
}

@Composable
private fun PlayerQuickActionsRow(
    state: PlayerUiState,
    viewModel: PlayerViewModel,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val enabled = state.currentTrack != null
    val iconButtonSize = if (compact) 38.dp else 40.dp
    Row(
        modifier = modifier.testTag("player-quick-actions-row"),
        horizontalArrangement = if (compact) Arrangement.spacedBy(0.dp) else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = viewModel::toggleFavorite,
            enabled = enabled,
            modifier = Modifier.size(iconButtonSize).testTag("player-quick-favorite")
        ) {
            Icon(
                painter = painterResource(
                    if (state.isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border
                ),
                contentDescription = stringResource(
                    if (state.isFavorite) R.string.player_action_unfavorite else R.string.player_action_favorite
                ),
                modifier = Modifier.size(20.dp),
                tint = if (state.isFavorite) PlayerControlColors.Accent else PlayerControlColors.Secondary
            )
        }
        IconButton(
            onClick = viewModel::openTrackInfoDialog,
            enabled = enabled,
            modifier = Modifier.size(iconButtonSize).testTag("player-quick-info")
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_info),
                contentDescription = stringResource(if (state.currentTrack?.isVideo == true) R.string.media_details_video_title
                    else R.string.player_info_title),
                modifier = Modifier.size(20.dp),
                tint = PlayerControlColors.Secondary
            )
        }
        IconButton(
            onClick = viewModel::openPlaylistPickerDialog,
            enabled = enabled,
            modifier = Modifier.size(iconButtonSize).testTag("player-quick-add-playlist")
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_playlist_add),
                contentDescription = stringResource(R.string.player_action_add_to_playlist),
                modifier = Modifier.size(21.dp),
                tint = PlayerControlColors.Secondary
            )
        }
        if (state.endBehavior.enabled) {
            val endBehaviorLabel = stringResource(R.string.player_end_settings)
            val endBehaviorActions = playerEndBehaviorActionDescription(state.mode, state.endBehavior)
            IconButton(
                onClick = viewModel::openEndBehaviorDialog,
                enabled = enabled,
                modifier = Modifier.size(if (compact) 48.dp else 52.dp, iconButtonSize)
                    .testTag("player-quick-end-behavior")
                    .semantics {
                        contentDescription = endBehaviorLabel
                        stateDescription = endBehaviorActions
                    }
            ) {
                PlayerEndBehaviorIcon(mode = state.mode, behavior = state.endBehavior,
                    tint = PlayerControlColors.Accent)
            }
        }
    }
}

/** The lyric source shares the action area, leaving the whole center for the document. */
@Composable
private fun PlayerLyricsSource(state: PlayerUiState, viewModel: PlayerViewModel, modifier: Modifier = Modifier) {
    val label = state.subtitleOptions.firstOrNull {
        it.id == state.selectedSubtitleId && it.kind != PlayerSubtitleKind.NONE
    }?.label ?: stringResource(R.string.player_lyrics_title)
    Row(modifier.heightIn(min = 48.dp).testTag("player-lyrics-source"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
        Text(label, modifier = Modifier.weight(1f).testTag("player-lyrics-source-label"),
            color = PlayerControlColors.Secondary, fontSize = 12.sp, maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, overflow = TextOverflow.Ellipsis)
        IconButton(onClick = { viewModel.setLyricsVisible(false) }, modifier = Modifier.size(40.dp).testTag("player-lyrics-close")) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.player_lyrics_close),
                modifier = Modifier.size(20.dp), tint = PlayerControlColors.Secondary)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerSeekBar(
    state: PlayerUiState,
    onSeekPreview: (Long) -> Unit,
    onSeekFinished: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onSeekCancelled: () -> Unit = {},
    acceptsInput: Boolean = true
) {
    val enabled = acceptsInput && state.controlsVisible && !state.controlsLocked && state.ready && state.durationMs > 0
    val color = PlayerControlColors.Accent
    val colors = SliderDefaults.colors(
        thumbColor = color,
        activeTrackColor = color,
        inactiveTrackColor = color.copy(alpha = 0.24f),
        disabledThumbColor = color.copy(alpha = 0.38f),
        disabledActiveTrackColor = color.copy(alpha = 0.38f),
        disabledInactiveTrackColor = color.copy(alpha = 0.12f)
    )
    val durationText = remember(state.durationMs) { formatPlaybackTime(state.durationMs) }
    val timeStyle = LocalTextStyle.current.copy(
        fontSize = 12.sp, fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr
    )
    val textMeasurer = rememberTextMeasurer()
    val timeTemplate = durationText.map { if (it.isDigit()) '0' else it }.joinToString("")
    val timeWidthPx = remember(timeTemplate, timeStyle, textMeasurer) {
        val widestDigit = ('0'..'9').maxBy {
            val layout = textMeasurer.measure(it.toString(), timeStyle)
            layout.getLineRight(0) - layout.getLineLeft(0)
        }
        val widestTime = timeTemplate.map { if (it.isDigit()) widestDigit else it }.joinToString("")
        textMeasurer.measure(widestTime, timeStyle, softWrap = false, maxLines = 1).size.width
    }
    val timeWidth = with(LocalDensity.current) { timeWidthPx.toDp() }
    // The slider is measured independently of either label's changing glyphs.
    Box(modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(
            formatPlaybackTime(state.seekPreviewMs ?: state.positionMs),
            modifier = Modifier.width(timeWidth).align(AbsoluteAlignment.CenterLeft).testTag("player-current-time"),
            color = PlayerControlColors.Secondary,
            style = timeStyle,
            textAlign = TextAlign.Left,
            softWrap = false,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
        Box(Modifier.fillMaxWidth().padding(horizontal = timeWidth + 8.dp).align(Alignment.Center)) {
            // The slider keeps its keyboard and accessibility actions. The overlay owns touch
            // from down to release, including movement above the bounds of the track.
            Slider(
                value = (state.seekPreviewMs ?: state.positionMs).toFloat(),
                onValueChange = { onSeekFinished(it.toLong()) },
                valueRange = 0f..state.durationMs.coerceAtLeast(1L).toFloat(),
                enabled = enabled,
                colors = colors,
                thumb = {
                    Box(Modifier.size(SeekThumbSize)
                        .shadow(1.dp, CircleShape)
                        .background(if (enabled) color else color.copy(alpha = 0.38f), CircleShape))
                },
                track = { sliderState ->
                    SliderDefaults.Track(
                        sliderState = sliderState,
                        modifier = Modifier.height(4.dp),
                        enabled = enabled,
                        colors = colors,
                        thumbTrackGapSize = 0.dp,
                        drawStopIndicator = null
                    )
                },
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("player-seek")
            )
            if (enabled) key(state.currentTrack?.queueEntryId) {
                PlayerSeekTouchLayer(
                    durationMs = state.durationMs,
                    video = state.isVideo,
                    hasActionRow = LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE ||
                        (!state.showsVideo && state.lyricsVisible),
                    onPreview = onSeekPreview,
                    onCommit = onSeekFinished,
                    onCancel = onSeekCancelled,
                    modifier = Modifier.matchParentSize()
                )
            }
        }
        Text(
            durationText,
            modifier = Modifier.width(timeWidth).align(AbsoluteAlignment.CenterRight).testTag("player-duration-time"),
            color = PlayerControlColors.Secondary,
            style = timeStyle,
            textAlign = TextAlign.Right,
            softWrap = false,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
    }
}

@Composable
private fun PlayerToolsRow(state: PlayerUiState, viewModel: PlayerViewModel, compact: Boolean) {
    Row(
        modifier = (if (compact) Modifier else Modifier.fillMaxWidth()).testTag("player-tools-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (compact) Arrangement.spacedBy(2.dp) else Arrangement.SpaceBetween
    ) {
        val modeDescription = stringResource(modeLabel(state.mode))
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .testTag("player-mode-chip")
                .semantics { contentDescription = modeDescription }
                .clickable(role = Role.Button) { viewModel.cycleMode() },
            contentAlignment = Alignment.Center
        ) {
            Icon(painterResource(modeIcon(state.mode)), contentDescription = null,
                modifier = Modifier.size(24.dp), tint = PlayerControlColors.Accent)
        }
        Box(
            modifier = Modifier
                .size(width = 46.dp, height = 42.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button) { viewModel.openPanel(PlayerPanel.SPEED) }
                .padding(horizontal = 4.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("${state.speed}x", color = PlayerControlColors.Foreground, fontSize = 11.sp)
        }
        PlayerControlIcon(R.drawable.ic_player_equalizer, R.string.player_panel_equalizer,
            state.equalizer.enabled, { viewModel.openPanel(PlayerPanel.EQUALIZER) })
        PlayerControlIcon(R.drawable.ic_subtitle_format, R.string.player_panel_subtitle,
            state.selectedSubtitleId.isNotBlank() && state.selectedSubtitleId != "none", { viewModel.openPanel(PlayerPanel.SUBTITLE) })
        PlayerControlIcon(R.drawable.ic_player_bookmarks, R.string.player_panel_bookmark,
            state.bookmarks.isNotEmpty(), { viewModel.openPanel(PlayerPanel.BOOKMARK) })
        PlayerControlIcon(R.drawable.ic_player_playlist, R.string.player_panel_playlist,
            false, { viewModel.openPanel(PlayerPanel.PLAYLIST) })
    }
}

@Composable
internal fun PlayerTransportIcon(icon: Int, description: Int, enabled: Boolean, rotate: Float = 0f,
    tag: String? = null, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.size(46.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier)) {
        Icon(
            painterResource(icon),
            contentDescription = stringResource(description),
            modifier = Modifier.size(24.dp).scale(scaleX = if (rotate == 180f) -1f else 1f, scaleY = 1f),
            tint = if (enabled) PlayerControlColors.Foreground else PlayerControlColors.Secondary.copy(alpha = 0.4f)
        )
    }
}

@Composable
internal fun PlayerPlayButton(playing: Boolean, video: Boolean, tag: String? = null, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "play-button-scale"
    )
    val description = stringResource(if (playing) R.string.player_pause else R.string.player_play)
    Box(
        modifier = Modifier
            .size(if (video) 36.dp else 48.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .scale(scale)
            .clip(CircleShape)
            .background(PlayerControlColors.PlayBackground, CircleShape)
            .semantics { contentDescription = description }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painterResource(if (playing) R.drawable.ic_video_pause else R.drawable.ic_video_play),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = PlayerControlColors.PlayForeground
        )
    }
}

@Composable
private fun PlayerControlIcon(icon: Int, description: Int, active: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(42.dp)) {
        Icon(
            painterResource(icon),
            contentDescription = stringResource(description),
            modifier = Modifier.size(20.dp),
            tint = if (active) PlayerControlColors.Accent else PlayerControlColors.Secondary
        )
    }
}
