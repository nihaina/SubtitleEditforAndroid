package com.subtitleedit.online

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import kotlin.math.roundToInt

@Composable
internal fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, Modifier.padding(start = 16.dp, top = 18.dp, bottom = 10.dp), color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)), verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content)
}

@Composable
internal fun SettingsNote(text: String) {
    Text(text, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Modifier.settingRow() = fillMaxWidth().heightIn(min = 58.dp).clip(RoundedCornerShape(5.dp))
    .background(MaterialTheme.colorScheme.surfaceContainerLowest)

@Composable
internal fun Setting(title: String, subtitle: String, icon: Int? = null, onClick: (() -> Unit)? = null) {
    Row(Modifier.settingRow().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = 17.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            BrowserGlyph(icon, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (onClick != null) BrowserGlyph(R.drawable.ic_browser_chevron, Modifier.size(18.dp),
            MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SwitchSetting(
    title: String, checked: Boolean, description: String = "", enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    Row(Modifier.settingRow().toggleable(checked, enabled, Role.Switch, onValueChange = onChange)
        .padding(horizontal = 17.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description.isNotEmpty()) Text(description, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun PercentSetting(title: String, value: Int, range: ClosedFloatingPointRange<Float>, steps: Int, save: (Int) -> Unit) {
    var amount by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.settingRow().padding(horizontal = 17.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text("${amount.roundToInt()}%", color = MaterialTheme.colorScheme.primary)
        }
        Slider(amount, { amount = it }, valueRange = range, steps = steps, onValueChangeFinished = { save(amount.roundToInt()) })
    }
}

@Composable
internal fun <T> OptionsRow(
    title: String, chosen: T, values: List<T>, label: (T) -> String, icon: Int? = null, select: (T) -> Unit,
) {
    var showing by remember { mutableStateOf(false) }
    Setting(title, label(chosen), icon) { showing = true }
    if (showing) OptionsDialog(title, chosen, values, label, { showing = false }, select)
}

@Composable
internal fun <T> OptionsDialog(
    title: String, chosen: T, values: List<T>, label: (T) -> String, onDismiss: () -> Unit, select: (T) -> Unit,
) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
            values.forEach { value ->
                OptionLine(label(value), chosen == value) { select(value); onDismiss() }
            }
        }
    }, confirmButton = { TextButton(onDismiss) { Text("取消") } })
}

@Composable
internal fun OptionLine(title: String, selected: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Text(title, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
