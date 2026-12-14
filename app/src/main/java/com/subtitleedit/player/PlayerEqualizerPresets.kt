package com.subtitleedit.player

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.subtitleedit.R
import com.subtitleedit.player.PlayerEqualizer.Preset
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.ui.components.AppInputDialog

private enum class PresetPicker { BUILT_IN, SAVED }

@Composable
internal fun PlayerEqualizerPresetControls(
    gains: List<Float>,
    savedPresets: List<Preset>,
    onApply: (Preset) -> Unit,
    onSave: (String) -> Boolean,
    onDelete: (Preset) -> Unit
) {
    var picker by rememberSaveable { mutableStateOf<PresetPicker?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlayerChip(stringResource(R.string.player_eq_builtin), selected = false,
            onClick = { picker = PresetPicker.BUILT_IN }, modifier = Modifier.weight(1f))
        PlayerChip(stringResource(R.string.player_eq_presets), selected = false,
            onClick = { picker = PresetPicker.SAVED }, modifier = Modifier.weight(1f))
    }
    if (picker == null) return
    val custom = picker == PresetPicker.SAVED
    val presets = if (custom) savedPresets else PlayerEqualizer.PRESETS
    var adding by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Preset?>(null) }
    AppDialog(
        onDismissRequest = { picker = null },
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (custom) R.string.player_eq_saved_title else R.string.player_eq_builtin_title),
                    modifier = Modifier.weight(1f))
                if (custom) {
                    IconButton(onClick = { adding = true }) {
                        Icon(painterResource(R.drawable.ic_add), stringResource(R.string.player_eq_add),
                            tint = PlayerColors.Accent)
                    }
                }
            }
        },
        text = {
            PlayerPanelImmersiveWindow()
            if (presets.isEmpty()) {
                Text(stringResource(R.string.player_eq_empty), color = PlayerColors.OnDarkVariant)
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(presets, key = { it.id }) { preset ->
                        val matches = gains == preset.gains
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .semantics { selected = matches }
                                .combinedClickable(
                                    role = Role.Button,
                                    onLongClickLabel = if (custom) stringResource(R.string.player_eq_delete) else null,
                                    onLongClick = if (custom) ({ deleting = preset }) else null,
                                    onClick = {
                                        onApply(preset)
                                        picker = null
                                    }
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (custom) preset.id else stringResource(presetLabel(preset.id)),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (matches) PlayerColors.Accent else PlayerColors.OnDark,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (matches) Icon(painterResource(R.drawable.ic_check), contentDescription = null,
                                modifier = Modifier.size(20.dp), tint = PlayerColors.Accent)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { picker = null }) { Text(stringResource(R.string.cancel)) }
        }
    )
    if (adding) NewPresetDialog(savedPresets, onSave, onDismiss = { adding = false })
    deleting?.let { preset ->
        AppDialog(
            onDismissRequest = { deleting = null },
            properties = DialogProperties(decorFitsSystemWindows = false),
            title = { Text(stringResource(R.string.player_eq_delete)) },
            text = {
                PlayerPanelImmersiveWindow()
                Text(stringResource(R.string.player_eq_delete_confirm, preset.id),
                    maxLines = 4, overflow = TextOverflow.Ellipsis)
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(preset)
                    deleting = null
                }) { Text(stringResource(R.string.delete), color = PlayerColors.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@Composable
private fun NewPresetDialog(presets: List<Preset>, onSave: (String) -> Boolean, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val trimmed = name.trim()
    val duplicate = presets.any { it.id == trimmed }
    val canSave = trimmed.isNotEmpty() && !duplicate
    fun save() {
        if (canSave && onSave(trimmed)) onDismiss()
    }
    AppInputDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_eq_add)) },
        text = {
            PlayerPanelImmersiveWindow()
            val focus = remember { FocusRequester() }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(stringResource(R.string.player_eq_name)) },
                singleLine = true,
                isError = duplicate,
                supportingText = if (duplicate) ({ Text(stringResource(R.string.player_eq_name_taken)) }) else null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() })
            )
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(enabled = canSave, onClick = ::save) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

private fun presetLabel(id: String): Int = when (id) {
    "flat" -> R.string.player_preset_flat
    "bass" -> R.string.player_preset_bass
    "vocal" -> R.string.player_preset_vocal
    "treble" -> R.string.player_preset_treble
    "asmr" -> R.string.player_preset_asmr
    else -> R.string.player_preset_night
}
