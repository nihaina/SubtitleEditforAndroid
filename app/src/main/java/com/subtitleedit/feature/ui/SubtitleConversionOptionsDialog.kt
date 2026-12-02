package com.subtitleedit.feature.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.util.SubtitleConversionOptions
import com.subtitleedit.util.SubtitleConversionOptions.Operation
import com.subtitleedit.util.SubtitleFormattingTagOps.Kind

@Composable
internal fun subtitleConversionOptionsSummary(options: SubtitleConversionOptions): String {
    val count = options.activeOperations.size
    return if (count == 0) stringResource(R.string.subtitle_conversion_options_off)
    else stringResource(R.string.subtitle_conversion_options_count, count)
}

@Composable
internal fun SubtitleConversionOptionsDialog(
    initialOptions: SubtitleConversionOptions,
    onApply: (SubtitleConversionOptions) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember(initialOptions) { mutableStateOf(initialOptions) }
    var expanded by remember { mutableStateOf<Operation?>(null) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.subtitle_conversion_options)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Operation.entries.forEach { operation ->
                    val title = stringResource(operation.title)
                    val enabled = operation in draft.enabled
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = enabled,
                            onCheckedChange = { checked ->
                                draft = draft.copy(
                                    enabled = if (checked) draft.enabled + operation else draft.enabled - operation
                                )
                                if (checked) expanded = operation
                            },
                            modifier = Modifier.semantics { contentDescription = title }
                        )
                        val selected = expanded == operation
                        Row(
                            Modifier.weight(1f)
                                .clickable(role = Role.Button) { expanded = if (selected) null else operation }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(title, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                            Icon(
                                painterResource(R.drawable.ic_arrow_right),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp).rotate(if (selected) 90f else 0f)
                            )
                        }
                    }
                    if (expanded == operation) {
                        Column(
                            Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OperationFields(operation, draft) { draft = it }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(draft) }) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun OperationFields(
    operation: Operation,
    options: SubtitleConversionOptions,
    onChange: (SubtitleConversionOptions) -> Unit
) {
    when (operation) {
        Operation.DELETE_LINES -> {
            NumberField(R.string.subtitle_conversion_delete_first, options.deleteFirst) {
                onChange(options.copy(deleteFirst = it))
            }
            NumberField(R.string.subtitle_conversion_delete_last, options.deleteLast) {
                onChange(options.copy(deleteLast = it))
            }
            OutlinedTextField(
                value = options.deleteContaining,
                onValueChange = { onChange(options.copy(deleteContaining = it)) },
                label = { Text(stringResource(R.string.subtitle_conversion_delete_containing)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
        Operation.REMOVE_FORMATTING -> {
            formattingChoices.forEach { (kind, label) ->
                val checked = kind in options.formattingToRemove
                OptionCheck(label, checked) { selected ->
                    val kinds = if (selected) options.formattingToRemove + kind else options.formattingToRemove - kind
                    onChange(options.copy(formattingToRemove = kinds))
                }
            }
        }
        Operation.UNBREAK_LINES -> OptionCheck(
            R.string.subtitle_conversion_unbreak_short,
            options.unbreakShortSentencesOnly
        ) {
            onChange(options.copy(unbreakShortSentencesOnly = it))
        }
        Operation.OFFSET -> {
            NumberField(R.string.subtitle_conversion_offset_ms, options.offsetMs.toInt()) {
                onChange(options.copy(offsetMs = it.toLong()))
            }
            Column(Modifier.selectableGroup()) {
                OffsetDirection(R.string.subtitle_conversion_offset_forward, options.offsetForward) {
                    onChange(options.copy(offsetForward = true))
                }
                OffsetDirection(R.string.subtitle_conversion_offset_backward, !options.offsetForward) {
                    onChange(options.copy(offsetForward = false))
                }
            }
        }
        Operation.MERGE_SAME_TEXT -> {
            NumberField(R.string.subtitle_conversion_merge_text_gap, options.sameTextMaxGapMs) {
                onChange(options.copy(sameTextMaxGapMs = it))
            }
            OptionCheck(R.string.subtitle_conversion_merge_text_incrementing, options.includeIncrementingLines) {
                onChange(options.copy(includeIncrementingLines = it))
            }
        }
        Operation.MERGE_SAME_TIMES -> {
            NumberField(R.string.subtitle_conversion_merge_time_difference, options.sameTimeMaxDifferenceMs) {
                onChange(options.copy(sameTimeMaxDifferenceMs = it))
            }
            OptionCheck(R.string.subtitle_conversion_merge_time_dialogue, options.makeDialogue) {
                onChange(options.copy(makeDialogue = it))
            }
            OptionCheck(R.string.subtitle_conversion_merge_time_auto_break, options.autoBreak) {
                onChange(options.copy(autoBreak = it))
            }
        }
    }
}

@Composable
private fun NumberField(@StringRes label: Int, value: Int, onChange: (Int) -> Unit) {
    var input by remember(label) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = input,
        onValueChange = { candidate ->
            val number = if (candidate.isEmpty()) 0 else candidate.toIntOrNull()
            if (number != null && candidate.all { it in '0'..'9' }) {
                input = candidate
                onChange(number)
            }
        },
        label = { Text(stringResource(label)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
    )
}

@Composable
private fun OptionCheck(@StringRes label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(stringResource(label), color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun OffsetDirection(@StringRes label: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected, role = Role.RadioButton, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(stringResource(label), color = MaterialTheme.colorScheme.onSurface)
    }
}

private val Operation.title: Int
    @StringRes get() = when (this) {
        Operation.DELETE_LINES -> R.string.subtitle_conversion_delete_lines
        Operation.REMOVE_FORMATTING -> R.string.subtitle_conversion_remove_formatting
        Operation.UNBREAK_LINES -> R.string.subtitle_conversion_unbreak_lines
        Operation.OFFSET -> R.string.subtitle_conversion_offset
        Operation.MERGE_SAME_TEXT -> R.string.subtitle_conversion_merge_text
        Operation.MERGE_SAME_TIMES -> R.string.subtitle_conversion_merge_time
    }

private val formattingChoices = listOf(
    Kind.ALL to R.string.subtitle_conversion_format_all,
    Kind.ITALIC to R.string.subtitle_conversion_format_italic,
    Kind.BOLD to R.string.subtitle_conversion_format_bold,
    Kind.UNDERLINE to R.string.subtitle_conversion_format_underline,
    Kind.FONT_NAME to R.string.subtitle_conversion_format_font,
    Kind.ALIGNMENT to R.string.subtitle_conversion_format_alignment,
    Kind.COLOR to R.string.subtitle_conversion_format_color
)
