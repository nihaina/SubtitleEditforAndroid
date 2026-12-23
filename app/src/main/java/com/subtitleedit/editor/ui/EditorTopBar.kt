package com.subtitleedit.editor.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.editor.EditorMenuController
import com.subtitleedit.editor.EditorMenuController.Action
import com.subtitleedit.editor.EditorMenuState.Translation

@Composable
internal fun EditorTopBar(menu: EditorMenuController, navigateUp: () -> Unit) {
    val state = menu.state
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EditorActionIcon(
                if (state.selecting) R.drawable.ic_close else R.drawable.ic_back,
                if (state.selecting) "取消选择" else "返回", onClick = navigateUp
            )
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                Text(state.title, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.subtitle.isNotEmpty()) {
                    Text(state.subtitle, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (state.selecting) {
                EditorActionIcon(R.drawable.ic_select_all, "全选") { menu.handle(Action.SELECT_ALL) }
                EditorActionIcon(R.drawable.ic_select_range, "区间选择") { menu.handle(Action.SELECT_RANGE) }
            } else {
                state.translation?.let { translation ->
                    TranslationButton(translation, !state.transitioning) { menu.handle(Action.TEXT_TRANSLATION) }
                }
                ActionMenu(R.drawable.ic_file, stringResource(R.string.menu_file), menu) { choose ->
                    Command(R.string.menu_new) { choose(Action.NEW) }
                    Command(R.string.menu_open) { choose(Action.OPEN) }
                    Command(R.string.menu_save) { choose(Action.SAVE) }
                    Command(R.string.menu_save_as) { choose(Action.SAVE_AS) }
                    Command(R.string.menu_encoding) { choose(Action.ENCODING) }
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
            R.drawable.ic_file, R.drawable.ic_page_translation_active -> Color.Unspecified
            else -> LocalContentColor.current
        }
        Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(24.dp), tint = tint)
    }
}
