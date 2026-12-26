package com.subtitleedit.editor.ui

import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.subtitleedit.EditorViewModel
import com.subtitleedit.editor.*
import com.subtitleedit.util.settings.EditorAppearanceSettings
import kotlinx.coroutines.delay

internal data class EditorMediaActions(
    val transcribe: () -> Unit,
    val transcribeSettings: () -> Unit,
    val speak: () -> Unit,
    val speechSettings: () -> Unit,
    val split: () -> Unit
)

/** This route observes only session UI. The document and frame clock have their own consumers. */
@Composable
internal fun EditorScreen(
    model: EditorViewModel,
    appearance: EditorAppearanceSettings,
    menu: EditorMenuController,
    search: EditorSearchController,
    document: EditorDocumentViews,
    surfaces: EditorMediaViews,
    playback: EditorPlaybackController,
    waveform: EditorWaveformController,
    video: EditorVideoFullscreenController,
    coordinatePicker: EditorCoordinatePickerController,
    actions: EditorMediaActions,
    loading: Boolean,
    navigateUp: () -> Unit
) {
    val session by model.uiState.collectAsStateWithLifecycle()
    val hasMedia = playback.mediaType.hasPlayableMedia
    val fullscreen = session.isVideoFullscreen && playback.mediaType == EditorMediaType.VIDEO
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // The document header occupies the top inset. Keep the editor clear of the IME and side cutouts.
        val editorInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
            .union(WindowInsets.captionBar)
        Box(if (fullscreen) Modifier else Modifier.windowInsetsPadding(editorInsets)) {
            Column(Modifier.fillMaxSize()) {
                if (!fullscreen) {
                    EditorTopBar(menu, navigateUp)
                    EditorSearchBar(search)
                }
                if (hasMedia) {
                    EditorMediaPanel(
                        surfaces, playback, waveform, video, actions, appearance,
                        fullscreen, session.isVideoCollapsed, session.isVideoMixed, coordinatePicker.active
                    )
                }
                // Keep the same native document in composition even when video takes all the space.
                AndroidView(
                    factory = { document },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    update = {
                        it.updateListInset(hasMedia, appearance.compactList)
                        it.importantForAccessibility = if (fullscreen) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    }
                )
            }
            if (coordinatePicker.active) {
                CoordinateBar(coordinatePicker, Modifier.align(Alignment.BottomCenter))
            }
            if (loading && !fullscreen) EditorLoadingPopup()
        }
    }
    if (playback.speedDialogVisible) PlaybackSpeedDialog(playback)
}

/** The activity owns persistent media surfaces, the composition owns the disposable wrapper. */
@Composable
internal fun NativeMediaSurface(view: View, modifier: Modifier) {
    AndroidView(
        factory = { context -> FrameLayout(context).apply { addView(view) } },
        modifier = modifier,
        onRelease = { it.removeView(view) }
    )
}

@Composable
private fun CoordinateBar(picker: EditorCoordinatePickerController, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().background(Color(0xE6141414)).padding(horizontal = 16.dp)
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("拖动绿色十字调整字幕位置", Modifier.weight(1f), color = Color.White,
            style = MaterialTheme.typography.bodyMedium)
        TextButton({ picker.finishCoordinatePicker(false) }) { Text("取消", color = Color.White) }
        Button({ picker.finishCoordinatePicker(true) }) { Text("确定") }
    }
}

@Composable
private fun BoxScope.EditorLoadingPopup() {
    // Block duplicate edits immediately. Leaving composition cancels the pending popup.
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(200)
        visible = true
    }
    Box(
        Modifier.matchParentSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        },
        contentAlignment = Alignment.Center
    ) {
        if (visible) {
            Surface(
                modifier = Modifier.padding(16.dp).testTag("editorLoading"),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 6.dp
            ) {
                Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text("正在更新字幕…", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
