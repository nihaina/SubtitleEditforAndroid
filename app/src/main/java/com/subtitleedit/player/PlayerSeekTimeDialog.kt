package com.subtitleedit.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppInputDialog

@Composable
internal fun PlayerSeekTimeDialog(
    initialMs: Long,
    durationMs: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    val initial = ((initialMs + 500) / 1000).coerceIn(0, durationMs / 1000)
    var hours by rememberSaveable { mutableStateOf((initial / 3600).takeIf { it > 0 }?.toString().orEmpty()) }
    var minutes by rememberSaveable { mutableStateOf((initial / 60 % 60).toString()) }
    var seconds by rememberSaveable { mutableStateOf((initial % 60).toString()) }
    val target = seekTimeMs(hours, minutes, seconds)
    val valid = target != null && target <= durationMs
    fun submit() {
        if (target != null && target <= durationMs) onConfirm(target)
    }
    AppInputDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_seek_go_to)) },
        text = {
            PlayerPanelImmersiveWindow()
            val focus = remember { FocusRequester() }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TimeField("hh", R.string.player_seek_hours, hours, { hours = it },
                        Modifier.weight(1f), maxDigits = maxOf(2, (durationMs / 3_600_000).toString().length))
                    Text(":")
                    TimeField("mm", R.string.player_seek_minutes, minutes, { minutes = it },
                        Modifier.weight(1f).focusRequester(focus))
                    Text(":")
                    TimeField("ss", R.string.player_seek_seconds, seconds, { seconds = it },
                        Modifier.weight(1f), onDone = ::submit)
                }
            }
            LaunchedEffect(focus) { focus.requestFocus() }
            if (!valid) {
                Text(
                    if (target == null) stringResource(R.string.player_seek_range_error)
                    else stringResource(R.string.player_seek_duration_error, formatPlaybackTime(durationMs)),
                    color = PlayerColors.Danger
                )
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = valid,
                modifier = Modifier.testTag("player-seek-confirm").semantics { testTagsAsResourceId = true }) {
                Text(stringResource(R.string.player_seek_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun TimeField(
    label: String,
    descriptionRes: Int,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier,
    maxDigits: Int = 2,
    onDone: (() -> Unit)? = null
) {
    val description = stringResource(descriptionRes)
    var selection by remember { mutableStateOf(TextRange(value.length)) }
    OutlinedTextField(
        value = TextFieldValue(value, selection),
        onValueChange = { next ->
            if (next.text.length <= maxDigits && next.text.all(Char::isDigit)) {
                selection = next.selection
                onChange(next.text)
            }
        },
        modifier = modifier.testTag("player-seek-$label")
            .semantics { contentDescription = description }
            .onFocusChanged {
                selection = if (it.isFocused) TextRange(0, value.length) else TextRange(value.length)
            },
        label = { Text(label) },
        textStyle = MaterialTheme.typography.titleMedium.copy(textAlign = TextAlign.Center),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() })
    )
}

internal fun seekTimeMs(hours: String, minutes: String, seconds: String): Long? {
    fun number(text: String): Long? = when {
        text.isEmpty() -> 0L
        text.all(Char::isDigit) -> text.toLongOrNull()
        else -> null
    }
    if (hours.isEmpty() && minutes.isEmpty() && seconds.isEmpty()) return null
    val h = number(hours) ?: return null
    val m = number(minutes) ?: return null
    val s = number(seconds) ?: return null
    if (m > 59 || s > 59 || h > (Long.MAX_VALUE / 1000 - m * 60 - s) / 3600) return null
    return (h * 3600 + m * 60 + s) * 1000
}
