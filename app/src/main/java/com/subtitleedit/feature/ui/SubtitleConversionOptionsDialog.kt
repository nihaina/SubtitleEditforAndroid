package com.subtitleedit.feature.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppDialog
import com.subtitleedit.ui.theme.AppMotion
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
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Operation.entries.forEach { operation ->
                    val title = stringResource(operation.title)
                    val enabled = operation in draft.enabled
                    val isExpanded = expanded == operation
                    val containerColor by animateColorAsState(
                        targetValue = when {
                            isExpanded -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f)
                            enabled -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                        },
                        animationSpec = AppMotion.state(),
                        label = "option-card-bg"
                    )
                    val borderColor by animateColorAsState(
                        targetValue = when {
                            isExpanded -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                            enabled -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                        },
                        animationSpec = AppMotion.state(),
                        label = "option-card-border"
                    )
                    val arrowRotation by animateFloatAsState(
                        targetValue = if (isExpanded) 90f else 0f,
                        animationSpec = AppMotion.state(),
                        label = "option-arrow-rotation"
                    )
                    val shape = RoundedCornerShape(14.dp)

                    Surface(
                        modifier = Modifier.fillMaxWidth().clip(shape),
                        shape = shape,
                        color = containerColor,
                        border = BorderStroke(1.dp, borderColor)
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 50.dp)
                                    .padding(horizontal = 4.dp),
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
                                Row(
                                    Modifier
                                        .weight(1f)
                                        .clickable(role = Role.Button) {
                                            expanded = if (isExpanded) null else operation
                                        }
                                        .padding(vertical = 12.dp, horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = title,
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (enabled || isExpanded) FontWeight.Medium else FontWeight.Normal
                                        ),
                                        color = if (isExpanded || enabled) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                    Icon(
                                        painter = painterResource(R.drawable.ic_arrow_right),
                                        contentDescription = null,
                                        tint = if (isExpanded) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(18.dp).rotate(arrowRotation)
                                    )
                                }
                            }
                            AnimatedVisibility(
                                visible = isExpanded,
                                enter = expandVertically(animationSpec = AppMotion.enter()) +
                                    fadeIn(animationSpec = AppMotion.enter()),
                                exit = shrinkVertically(animationSpec = AppMotion.exit()) +
                                    fadeOut(animationSpec = AppMotion.exit())
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                                    )
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OperationFields(operation, draft) { draft = it }
                                    }
                                }
                            }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OperationFields(
    operation: Operation,
    options: SubtitleConversionOptions,
    onChange: (SubtitleConversionOptions) -> Unit
) {
    when (operation) {
        Operation.DELETE_LINES -> {
            DeleteLineCountFields(options, onChange)
            OutlinedTextField(
                value = options.deleteContaining,
                onValueChange = { onChange(options.copy(deleteContaining = it)) },
                label = { Text(stringResource(R.string.subtitle_conversion_delete_containing)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
        Operation.REMOVE_FORMATTING -> {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                formattingChoices.forEach { (kind, label) ->
                    val checked = kind in options.formattingToRemove
                    FilterChip(
                        selected = checked,
                        onClick = {
                            val kinds = if (!checked) options.formattingToRemove + kind else options.formattingToRemove - kind
                            onChange(options.copy(formattingToRemove = kinds))
                        },
                        label = { Text(stringResource(label)) }
                    )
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OffsetDirectionPill(
                    label = R.string.subtitle_conversion_offset_forward,
                    selected = options.offsetForward,
                    modifier = Modifier.weight(1f)
                ) {
                    onChange(options.copy(offsetForward = true))
                }
                OffsetDirectionPill(
                    label = R.string.subtitle_conversion_offset_backward,
                    selected = !options.offsetForward,
                    modifier = Modifier.weight(1f)
                ) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeleteLineCountFields(
    options: SubtitleConversionOptions,
    onChange: (SubtitleConversionOptions) -> Unit
) {
    val measureText = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.bodyLarge
    val firstLabel = stringResource(R.string.subtitle_conversion_delete_first)
    val lastLabel = stringResource(R.string.subtitle_conversion_delete_last)
    val labelWidth = maxOf(
        measureText.measure(firstLabel, style = labelStyle, maxLines = 1).size.width,
        measureText.measure(lastLabel, style = labelStyle, maxLines = 1).size.width
    )
    val padding = OutlinedTextFieldDefaults.contentPadding()
    val direction = LocalLayoutDirection.current
    val horizontalPadding = padding.calculateLeftPadding(direction) + padding.calculateRightPadding(direction)
    val density = LocalDensity.current
    val minFieldWidth = with(density) { labelWidth.toDp() } + horizontalPadding
    val spacing = 8.dp

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val sideBySideWidth = with(density) { ((constraints.maxWidth - spacing.roundToPx()) / 2).toDp() }
        val sideBySide = sideBySideWidth >= minFieldWidth
        val fieldModifier = Modifier.width(if (sideBySide) sideBySideWidth else maxWidth)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
            maxItemsInEachRow = if (sideBySide) 2 else 1
        ) {
            NumberField(
                label = R.string.subtitle_conversion_delete_first,
                value = options.deleteFirst,
                modifier = fieldModifier,
                labelAbove = !sideBySide
            ) {
                onChange(options.copy(deleteFirst = it))
            }
            NumberField(
                label = R.string.subtitle_conversion_delete_last,
                value = options.deleteLast,
                modifier = fieldModifier,
                labelAbove = !sideBySide
            ) {
                onChange(options.copy(deleteLast = it))
            }
        }
    }
}

@Composable
private fun NumberField(
    @StringRes label: Int,
    value: Int,
    modifier: Modifier = Modifier.fillMaxWidth(),
    labelAbove: Boolean = false,
    onChange: (Int) -> Unit
) {
    val title = stringResource(label)
    var input by remember(label) { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if ((input.toIntOrNull() ?: 0) != value) {
            input = value.toString()
        }
    }
    val floatingLabel: (@Composable () -> Unit)? = if (labelAbove) null else ({ Text(title) })
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (labelAbove) {
            Text(
                text = title,
                modifier = Modifier.semantics { hideFromAccessibility() },
                style = MaterialTheme.typography.bodyMedium
            )
        }
        val inputModifier = Modifier.fillMaxWidth()
        OutlinedTextField(
            value = input,
            onValueChange = { candidate ->
                val number = if (candidate.isEmpty()) 0 else candidate.toIntOrNull()
                if (number != null && candidate.all { it in '0'..'9' }) {
                    input = candidate
                    onChange(number)
                }
            },
            label = floatingLabel,
            modifier = if (labelAbove) inputModifier.semantics { contentDescription = title } else inputModifier,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
    }
}

@Composable
private fun OffsetDirectionPill(
    @StringRes label: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(8.dp)
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
        },
        animationSpec = AppMotion.fast(),
        label = "offset-pill-bg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = AppMotion.fast(),
        label = "offset-pill-border"
    )
    Surface(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(label),
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@Composable
private fun OptionCheck(@StringRes label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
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
