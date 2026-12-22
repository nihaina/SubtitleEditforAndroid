package com.subtitleedit.feature.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppInputDialog
import com.subtitleedit.util.AI_DEFAULT_RETRY_COUNT
import com.subtitleedit.util.AiApiKey

@Composable
internal fun AiApiKeysDialog(
    providerName: String,
    keys: List<AiApiKey>,
    visibleIndex: Int?,
    onChange: (List<AiApiKey>, Int?) -> Unit,
    onReveal: (Int) -> Unit,
    onCopy: (Int) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    var menuIndex by remember { mutableStateOf<Int?>(null) }
    var retryCountIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var focusIndex by remember { mutableStateOf<Int?>(null) }

    fun move(index: Int, destination: Int) {
        menuIndex = null
        onChange(keys.toMutableList().apply { add(destination, removeAt(index)) }, null)
    }

    AppInputDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_api_keys_title, providerName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ai_api_keys_hint))
                keys.forEachIndexed { index, entry ->
                    val visible = visibleIndex == index
                    val focus = remember { FocusRequester() }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        AiTextField(
                            value = entry.key,
                            onValueChange = { value ->
                                val lines = value.lines()
                                val updated = keys.toMutableList()
                                if (lines.size == 1) {
                                    updated[index] = entry.copy(key = value)
                                    onChange(updated, visibleIndex)
                                } else {
                                    updated.removeAt(index)
                                    updated.addAll(index, lines.filter(String::isNotBlank).mapIndexed { offset, key ->
                                        if (offset == 0) entry.copy(key = key) else AiApiKey(key)
                                    })
                                    onChange(updated, null)
                                }
                            },
                            modifier = Modifier.weight(1f).focusRequester(focus),
                            label = {
                                Text(
                                    if (entry.retryCount == AI_DEFAULT_RETRY_COUNT) stringResource(R.string.ai_api_key_number, index + 1)
                                    else stringResource(R.string.ai_api_key_retry_number, index + 1, entry.retryCount),
                                    maxLines = 1
                                )
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = {
                                    if (visible) onChange(keys, null) else onReveal(index)
                                }) {
                                    Icon(
                                        painterResource(if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                                        stringResource(if (visible) R.string.ai_api_key_hide else R.string.ai_api_key_show)
                                    )
                                }
                            }
                        )
                        IconButton(onClick = { onCopy(index) }, enabled = entry.key.isNotBlank()) {
                            Icon(painterResource(R.drawable.ic_content_copy), stringResource(R.string.ai_api_key_copy))
                        }
                        Box {
                            IconButton(onClick = { menuIndex = index }) {
                                Icon(
                                    painterResource(R.drawable.ic_more_vertical),
                                    stringResource(R.string.ai_api_key_actions, index + 1)
                                )
                            }
                            DropdownMenu(expanded = menuIndex == index, onDismissRequest = { menuIndex = null }) {
                                if (index > 0) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.ai_api_key_move_up)) },
                                        onClick = { move(index, index - 1) }
                                    )
                                }
                                if (index < keys.lastIndex) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.ai_api_key_move_down)) },
                                        onClick = { move(index, index + 1) }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ai_api_key_retry_count)) },
                                    trailingIcon = { Text(entry.retryCount.toString()) },
                                    onClick = {
                                        menuIndex = null
                                        retryCountIndex = index
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.delete)) },
                                    onClick = {
                                        menuIndex = null
                                        onChange(keys.toMutableList().apply { removeAt(index) }, null)
                                    }
                                )
                            }
                        }
                    }
                    if (focusIndex == index) {
                        LaunchedEffect(index) {
                            focus.requestFocus()
                            focusIndex = null
                        }
                    }
                }
                TextButton(onClick = {
                    focusIndex = keys.size
                    onChange(keys + AiApiKey(""), null)
                }) {
                    Icon(painterResource(R.drawable.ic_add), null)
                    Text(stringResource(R.string.ai_api_keys_add))
                }
            }
        },
        confirmButton = { TextButton(onClick = onSave) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )

    retryCountIndex?.let { index ->
        val entry = keys.getOrNull(index) ?: return@let
        ApiKeyRetryCountDialog(
            number = index + 1,
            initialRetryCount = entry.retryCount,
            onDismiss = { retryCountIndex = null },
            onConfirm = { retryCount ->
                onChange(keys.toMutableList().apply { set(index, entry.copy(retryCount = retryCount)) }, visibleIndex)
                retryCountIndex = null
            }
        )
    }
}

@Composable
private fun ApiKeyRetryCountDialog(
    number: Int,
    initialRetryCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var input by rememberSaveable { mutableStateOf(initialRetryCount.toString()) }
    val retryCount = input.toIntOrNull()?.takeIf { it > 0 }
    val focus = remember { FocusRequester() }
    AppInputDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_api_key_retry_count_title, number)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text(stringResource(R.string.ai_api_key_retry_count)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = retryCount == null,
                supportingText = {
                    Text(stringResource(
                        if (retryCount == null) R.string.ai_api_key_retry_count_invalid else R.string.ai_api_key_retry_count_hint
                    ))
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(enabled = retryCount != null, onClick = { retryCount?.let(onConfirm) }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
