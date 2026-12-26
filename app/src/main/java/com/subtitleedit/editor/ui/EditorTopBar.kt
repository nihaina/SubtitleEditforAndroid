package com.subtitleedit.editor.ui

import android.content.ClipData
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MarqueeDefaults
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import com.subtitleedit.R
import com.subtitleedit.editor.EditorMenuController
import com.subtitleedit.editor.EditorMenuController.Action
import com.subtitleedit.editor.EditorMenuState.Translation
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.util.OverwritingToast
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun EditorTopBar(menu: EditorMenuController, navigateUp: () -> Unit) {
    val state = menu.state
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column {
            EditorDocumentInfo(state.title, state.subtitle)
            EditorActions(menu, navigateUp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorDocumentInfo(title: String, info: String) {
    val view = LocalView.current
    val statusBars = WindowInsets.statusBarsIgnoringVisibility
    val cutout = WindowInsets.displayCutout
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            key(title) { EditorFileName(title) }
            Text(info, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                autoSize = TextAutoSize.StepBased(10.sp, 12.sp), overflow = TextOverflow.Ellipsis)
        }
    ) { children, constraints ->
        val width = constraints.maxWidth
        val top = cutout.getTop(this)
        val height = maxOf(statusBars.getTop(this), top, 24.dp.roundToPx())
        val gap = 6.dp.roundToPx()
        var left = 16.dp.roundToPx()
        var right = width - left
        var titleEnd = width / 2 - gap
        var infoStart = width / 2 + gap
        // Insets give the height, but only the cutout bounds tell us where the camera is.
        if (top > 0) {
            val bounds = ViewCompat.getRootWindowInsets(view)?.displayCutout?.boundingRects.orEmpty()
            for (hole in bounds) {
                if (hole.top >= top || hole.bottom <= 0) continue
                when {
                    hole.right <= width / 3 -> left = maxOf(left, hole.right + gap)
                    hole.left >= width * 2 / 3 -> right = minOf(right, hole.left - gap)
                    else -> {
                        titleEnd = minOf(titleEnd, hole.left - gap)
                        infoStart = maxOf(infoStart, hole.right + gap)
                    }
                }
            }
        }
        val name = children[0].measure(Constraints(minHeight = height, maxWidth = (titleEnd - left).coerceAtLeast(0)))
        val details = children[1].measure(Constraints(maxWidth = (right - infoStart).coerceAtLeast(0)))
        val rowHeight = constraints.constrainHeight(maxOf(height, name.height, details.height))
        layout(width, rowHeight) {
            name.place(left, (rowHeight - name.height) / 2)
            details.place(right - details.width, (rowHeight - details.height) / 2)
        }
    }
}

@Composable
private fun EditorFileName(title: String) {
    var showName by remember { mutableStateOf(false) }
    val label = stringResource(R.string.file_name)
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Box(
        Modifier.fillMaxWidth().combinedClickable(
            onClickLabel = "查看完整文件名",
            onClick = { showName = true },
            onLongClickLabel = "复制文件名",
            onLongClick = {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, title)))
                    OverwritingToast.makeText(context, "文件名已复制", Toast.LENGTH_SHORT).show()
                }
            }
        ),
        contentAlignment = Alignment.CenterStart
    ) {
        ScrollingFileName(title)
    }
    if (showName) {
        AppDialog(
            onDismissRequest = { showName = false },
            title = { Text(label) },
            text = { Text(title, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { showName = false }) { Text(stringResource(R.string.confirm)) }
            }
        )
    }
}

@Composable
private fun ScrollingFileName(title: String) {
    var viewport by remember { mutableIntStateOf(0) }
    var textWidth by remember { mutableIntStateOf(0) }
    val offset = remember { Animatable(0f) }
    val speed = with(LocalDensity.current) { MarqueeDefaults.Velocity.toPx() }
    val cycle = textWidth + with(LocalDensity.current) { 6.dp.roundToPx() }
    val end = textWidth - viewport
    LaunchedEffect(end, cycle, speed) {
        offset.snapTo(0f)
        if (viewport == 0 || end <= 0) return@LaunchedEffect
        suspend fun scrollTo(target: Int) {
            val duration = ((target - offset.value) * 1000 / speed).roundToInt().coerceAtLeast(1)
            offset.animateTo(target.toFloat(), tween(duration, easing = LinearEasing))
        }
        while (isActive) {
            delay(1200)
            scrollTo(end)
            delay(1200)
            scrollTo(cycle)
            // At this point the next copy is in exactly the same position as the first.
            offset.snapTo(0f)
        }
    }
    Text(
        title,
        modifier = Modifier.fillMaxWidth().onSizeChanged { viewport = it.width }
            .clipToBounds().drawWithContent {
                val x = offset.value
                translate(left = -x) { this@drawWithContent.drawContent() }
                if (end > 0 && cycle - x < size.width) {
                    translate(left = cycle - x) { this@drawWithContent.drawContent() }
                }
            }
            .wrapContentWidth(AbsoluteAlignment.Left, unbounded = true)
            .onSizeChanged { textWidth = it.width },
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1
    )
}

@Composable
private fun EditorActions(menu: EditorMenuController, navigateUp: () -> Unit) {
    val state = menu.state
    val actionHeight = with(LocalDensity.current) {
        MaterialTheme.typography.labelLarge.lineHeight.toDp().coerceAtLeast(24.dp)
    }
    Row(
        Modifier.fillMaxWidth().height(actionHeight).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (state.selecting) {
            EditorActionIcon(R.drawable.ic_close, "取消选择", onClick = navigateUp)
            Spacer(Modifier.weight(1f))
            EditorActionIcon(R.drawable.ic_select_all, "全选") { menu.handle(Action.SELECT_ALL) }
            EditorActionIcon(R.drawable.ic_select_range, "区间选择") { menu.handle(Action.SELECT_RANGE) }
        } else {
            ActionMenu(null, stringResource(R.string.menu_file), menu) { choose ->
                Command(R.string.menu_new) { choose(Action.NEW) }
                Command(R.string.menu_open) { choose(Action.OPEN) }
                Command(R.string.menu_save) { choose(Action.SAVE) }
                Command(R.string.menu_save_as) { choose(Action.SAVE_AS) }
                Command(R.string.menu_encoding) { choose(Action.ENCODING) }
                Command(R.string.menu_exit) { choose(Action.EXIT) }
            }
        }
        key(state.selecting) {
            ActionMenu(
                if (state.selecting) R.drawable.ic_more else null,
                stringResource(R.string.menu_edit), menu
            ) { choose ->
                Command(R.string.menu_undo, state.undo != null, state.undo) { choose(Action.UNDO) }
                Command(R.string.menu_redo, state.redo != null, state.redo) { choose(Action.REDO) }
                if (!state.selecting) {
                    Command(R.string.menu_search) { choose(Action.SEARCH) }
                    Command(R.string.menu_source_view, !state.transitioning) { choose(Action.SOURCE_VIEW) }
                    Command(R.string.menu_merge_subtitles) { choose(Action.MERGE) }
                    Command(R.string.menu_save_draft) { choose(Action.SAVE_DRAFT) }
                    Command(R.string.menu_drafts) { choose(Action.DRAFTS) }
                }
            }
        }
        if (!state.selecting) {
            state.translation?.let { translation ->
                Spacer(Modifier.weight(1f))
                TranslationButton(translation, !state.transitioning) { menu.handle(Action.TEXT_TRANSLATION) }
            }
        }
    }
}

@Composable
private fun Command(title: Int, enabled: Boolean = true, description: String? = null, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(title)) },
        onClick = onClick,
        enabled = enabled,
        modifier = if (description == null) Modifier else Modifier.semantics { contentDescription = description }
    )
}

@Composable
private fun ActionMenu(
    @DrawableRes icon: Int?,
    label: String,
    menu: EditorMenuController,
    items: @Composable ((Action) -> Unit) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        if (icon != null) {
            EditorActionIcon(icon, label) { expanded = true }
        } else {
            TextButton(onClick = { expanded = true }, modifier = Modifier.width(48.dp),
                contentPadding = PaddingValues(0.dp)) {
                Text(label, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            }
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            items {
                expanded = false
                menu.handle(it)
            }
        }
    }
}

@Composable
private fun TranslationButton(translation: Translation, enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(when (translation) {
        Translation.UNSUPPORTED -> R.string.page_translation_unsupported
        Translation.READY -> R.string.editor_text_translation_preview
        else -> R.string.editor_text_translation_show_original
    })
    if (translation == Translation.RUNNING) {
        val loading = stringResource(R.string.editor_text_translation_loading)
        IconButton(onClick, Modifier.semantics { contentDescription = label; stateDescription = loading }, enabled) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
    } else {
        EditorActionIcon(
            if (translation == Translation.ACTIVE) R.drawable.ic_page_translation_active else R.drawable.ic_page_translation,
            label, enabled && translation != Translation.UNSUPPORTED, onClick
        )
    }
}

@Composable
private fun EditorActionIcon(@DrawableRes icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        val tint = when (icon) {
            R.drawable.ic_page_translation_active -> Color.Unspecified
            else -> LocalContentColor.current
        }
        Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(24.dp), tint = tint)
    }
}
