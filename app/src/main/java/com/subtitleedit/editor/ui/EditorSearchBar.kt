package com.subtitleedit.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.R
import com.subtitleedit.editor.EditorSearchController

@Composable
internal fun EditorSearchBar(controller: EditorSearchController) {
    val state = controller.state
    if (!state.visible) return
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(controller.focusRequest) {
        if (controller.focusRequest > 0) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    Surface(shadowElevation = 1.dp) {
        Column {
            Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(state.resultText, Modifier.weight(1f), fontSize = 16.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                SearchOption(R.string.search_match_case_short, R.string.search_match_case,
                    state.matchCase, controller::toggleMatchCase)
                Spacer(Modifier.width(4.dp))
                SearchOption(R.string.search_whole_word_short, R.string.search_whole_word,
                    state.wholeWord, controller::toggleWholeWord)
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                SearchInput(R.string.search_find_label, state.query, controller::updateQuery,
                    Modifier.weight(1.15f).focusRequester(focus), onSearch = controller::search)
                Spacer(Modifier.width(12.dp))
                SearchInput(R.string.search_replace_label, state.replacement, controller::updateReplacement,
                    Modifier.weight(.85f))
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Action(R.string.search_previous, controller::moveToPrevious)
                Action(R.string.search_next, controller::moveToNext)
                Action(R.string.activity_editor_text_01, controller::replaceOne)
                Action(R.string.search_replace_all_short, controller::replaceAll, R.string.activity_editor_text_02)
                IconButton(onClick = {
                    keyboard?.hide()
                    controller.hide()
                }) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_close))
                }
            }
        }
    }
}

@Composable
private fun RowScope.Action(label: Int, onClick: () -> Unit, description: Int? = null) {
    val name = description?.let { stringResource(it) }
    TextButton(
        onClick, Modifier.weight(1f).then(
            if (name == null) Modifier else Modifier.semantics { contentDescription = name }
        ), contentPadding = PaddingValues(0.dp)
    ) { Text(stringResource(label), maxLines = 1) }
}

@Composable
private fun SearchOption(label: Int, description: Int, checked: Boolean, onToggle: () -> Unit) {
    val name = stringResource(description)
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(48.dp, 40.dp)
            .background(if (checked) colors.primaryContainer else colors.surface, RoundedCornerShape(6.dp))
            .toggleable(checked, role = Role.Checkbox) { onToggle() }
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center
    ) {
        Text(stringResource(label), fontSize = 16.sp,
            color = if (checked) colors.onPrimaryContainer else colors.primary)
    }
}

@Composable
private fun SearchInput(
    label: Int, value: String, onChange: (String) -> Unit, modifier: Modifier,
    onSearch: (() -> Unit)? = null
) {
    val title = stringResource(label)
    val colors = MaterialTheme.colorScheme
    Text(title, style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.width(8.dp))
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.height(44.dp).semantics { contentDescription = title },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, color = colors.onSurface),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = if (onSearch == null) ImeAction.Done else ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
        cursorBrush = SolidColor(colors.primary),
        decorationBox = { inner ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                inner()
                HorizontalDivider(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp), color = colors.primary)
            }
        }
    )
}
