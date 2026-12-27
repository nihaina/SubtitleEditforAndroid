package com.subtitleedit.feature.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.ui.settings.SettingsTileRow
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.AsrModelChoice

data class SpeechModelOptionsUi(
    val imported: List<AsrModelChoice>,
    val missing: List<AsrModelChoice>
)

@Composable
internal fun SpeechModelPicker(
    selected: AsrModelChoice,
    options: SpeechModelOptionsUi?,
    enabled: Boolean,
    onSelected: (AsrModelChoice) -> Unit
) {
    var open by rememberSaveable(enabled) { mutableStateOf(false) }
    var pendingSelectionName by rememberSaveable(enabled) { mutableStateOf(selected.name) }
    val pendingSelection = AsrModelChoice.entries.firstOrNull { it.name == pendingSelectionName } ?: selected
    SettingsTileRow(
        title = stringResource(R.string.speech_to_subtitle_recognition_model),
        iconRes = R.drawable.ic_model,
        value = selected.label,
        valueBelow = true,
        enabled = enabled && options != null,
        onClick = {
            pendingSelectionName = selected.name
            open = true
        }
    )
    if (!open || !enabled || options == null) return

    AppDialog(
        onDismissRequest = { open = false },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(0.94f).padding(vertical = 12.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                stringResource(R.string.speech_to_subtitle_choose_model),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            SpeechModelList(options, pendingSelection) { choice -> pendingSelectionName = choice.name }
        },
        confirmButton = {
            TextButton(onClick = {
                open = false
                onSelected(pendingSelection)
            }) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
internal fun SpeechModelList(
    options: SpeechModelOptionsUi,
    selected: AsrModelChoice,
    onSelected: (AsrModelChoice) -> Unit
) {
    Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
        SpeechModelGroup(options.imported, imported = true, selected, onSelected)
        SpeechModelGroup(options.missing, imported = false, selected, onSelected)
    }
}

@Composable
private fun SpeechModelGroup(
    choices: List<AsrModelChoice>,
    imported: Boolean,
    selected: AsrModelChoice,
    onSelected: (AsrModelChoice) -> Unit
) {
    if (choices.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val title = if (imported) R.string.speech_to_subtitle_models_imported else R.string.speech_to_subtitle_models_missing
    Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            stringResource(title, choices.size),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.labelLarge,
            color = if (imported) colors.tertiary else colors.onSurfaceVariant
        )
        HorizontalDivider(Modifier.weight(1f))
    }
    choices.forEach { choice ->
        SpeechModelRow(choice, choice == selected) { onSelected(choice) }
    }
}

@Composable
private fun SpeechModelRow(choice: AsrModelChoice, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val reveal = if (selected) {
        val requester = remember { BringIntoViewRequester() }
        LaunchedEffect(requester) { requester.bringIntoView() }
        Modifier.bringIntoViewRequester(requester)
    } else Modifier
    Row(
        modifier = reveal
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(if (selected) colors.primaryContainer else Color.Transparent)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                choice.label,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) colors.onPrimaryContainer else colors.onSurface
            )
            Text(
                languageSummary(choice),
                style = MaterialTheme.typography.bodySmall,
                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
            )
        }
        RadioButton(selected = selected, onClick = null)
    }
}

@Composable
private fun languageSummary(choice: AsrModelChoice): String {
    val languages = AsrLanguageCatalog.optionsFor(choice.type).filterNot { it == AsrLanguageCatalog.automatic }
    return when {
        choice == AsrModelChoice.PARAKEET_TDT -> stringResource(R.string.speech_to_subtitle_tdt_languages)
        languages.size == 1 -> stringResource(R.string.speech_to_subtitle_single_language, languages.single().label)
        languages.size <= 5 -> languages.joinToString("、") { it.label }
        else -> stringResource(R.string.speech_to_subtitle_model_languages, languages.size)
    }
}
