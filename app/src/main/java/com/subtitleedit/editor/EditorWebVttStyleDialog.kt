package com.subtitleedit.editor

import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.subtitleedit.editor.ui.documentDialog
import com.subtitleedit.R
import com.subtitleedit.editor.ui.EditorWindow
import com.subtitleedit.editor.ui.EditorWindowButtons
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.subtitle.WebVttStyleDefinition
import com.subtitleedit.util.subtitle.WebVttStyleSettings
import java.math.BigDecimal

/** Preserve imported precision and declarations not represented by a control until explicitly edited. */
internal class EditorWebVttStyleDialog(private val activity: AppCompatActivity) {
    fun show(
        existing: WebVttStyleDefinition?,
        initialName: String,
        onSave: (String, Map<String, String>) -> Boolean,
        onChooseFont: (String, (String) -> Unit) -> Unit
    ) = activity.documentDialog { dialog ->
        val initial = remember { WebVttStyleSettings.fromDefinition(existing) }
        var name by remember { mutableStateOf(initialName) }
        var form by remember { mutableStateOf(initial) }
        var size by remember { mutableStateOf(format(initial.fontSize ?: 0.0)) }
        var width by remember { mutableStateOf(format(initial.shadowWidth)) }
        var sizeEdited by remember { mutableStateOf(false) }
        var widthEdited by remember { mutableStateOf(false) }
        val validName = namePattern.matches(name.trim())
        val validSize = valid(size, 500, !sizeEdited && initial.fontSize != null)
        val validWidth = !form.useShadow || valid(width, 100, !widthEdited)
        val enabled = validName && validSize && validWidth
        val style = form.copy(
            fontName = form.fontName.trim(),
            fontSize = number(size)?.takeIf { it > 0 },
            shadowWidth = number(width) ?: initial.shadowWidth
        )
        val declarations = remember(style) { style.toDeclarations(existing, initial) }
        val title = stringResource(if (existing == null) R.string.vtt_style_new else R.string.vtt_style_edit)
        fun save(close: Boolean) {
            if (enabled && onSave(name.trim(), declarations) && close) dialog.dismiss()
        }
        EditorWindow(title, dialog::dismiss, 600.dp, actions = {
            TextButton({ save(false) }, enabled = enabled) { Text(stringResource(R.string.vtt_style_apply)) }
            Spacer(Modifier.weight(1f))
            EditorWindowButtons(dialog::dismiss, { save(true) }, enabled)
        }) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.vtt_style_name)) }, singleLine = true, isError = !validName,
                    supportingText = if (!validName) { { Text(stringResource(R.string.vtt_style_invalid_name)) } } else null)
                val choose = stringResource(R.string.vtt_style_choose_font)
                OutlinedTextField(form.fontName, { form = form.copy(fontName = it) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.vtt_style_font_name)) }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.vtt_style_font_hint)) },
                    trailingIcon = {
                        IconButton({
                            onChooseFont(form.fontName.trim()) { form = form.copy(fontName = it) }
                        }, Modifier.semantics { contentDescription = choose }) { Text("+") }
                    })
                NumberInput(R.string.vtt_style_font_size, size, 500, validSize) {
                    sizeEdited = true
                    size = it
                }
                Row {
                    StyleToggle(R.string.vtt_style_bold, form.bold) { form = form.copy(bold = it) }
                    StyleToggle(R.string.vtt_style_italic, form.italic) { form = form.copy(italic = it) }
                }
                Row {
                    StyleToggle(R.string.vtt_style_underline, form.underline) { form = form.copy(underline = it) }
                    StyleToggle(R.string.vtt_style_strikeout, form.strikeout) { form = form.copy(strikeout = it) }
                }
                Row {
                    ColorOption(R.string.vtt_style_color, form.useColor, form.color,
                        { form = form.copy(useColor = it) }, { form = form.copy(color = it) })
                    ColorOption(R.string.vtt_style_background, form.useBackgroundColor, form.backgroundColor,
                        { form = form.copy(useBackgroundColor = it) }, { form = form.copy(backgroundColor = it) })
                }
                Row {
                    ColorOption(R.string.vtt_style_shadow, form.useShadow, form.shadowColor,
                        { form = form.copy(useShadow = it) }, { form = form.copy(shadowColor = it) })
                }
                NumberInput(R.string.vtt_style_shadow_width, width, 100, validWidth) {
                    widthEdited = true
                    width = it
                }
                Text(stringResource(R.string.vtt_style_preview), style = MaterialTheme.typography.titleSmall)
                AndroidView(factory = { EditorWebVttStylePreviewView(it) },
                    modifier = Modifier.fillMaxWidth().height(116.dp).clipToBounds(), update = { it.settings = style })
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Css(R.string.vtt_style_before, existing?.rawDeclarations.orEmpty())
                    Css(R.string.vtt_style_after, declarations.entries.joinToString("\n") { "${it.key}:${it.value};" })
                }
            }
        }
    }

    @Composable
    private fun RowScope.Css(label: Int, text: String) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
            SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall) }
        }
    }

    @Composable
    private fun RowScope.StyleToggle(label: Int, enabled: Boolean, toggle: (Boolean) -> Unit) {
        Row(
            Modifier.weight(1f).heightIn(min = 40.dp).toggleable(enabled, role = Role.Checkbox, onValueChange = toggle),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(enabled, onCheckedChange = null)
            Text(stringResource(label), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }

    @Composable
    private fun RowScope.ColorOption(
        label: Int, enabled: Boolean, argb: Int, toggle: (Boolean) -> Unit, change: (Int) -> Unit
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            StyleToggle(label, enabled, toggle)
            ColorSample(argb, stringResource(R.string.vtt_style_choose_color, stringResource(label)),
                Modifier.size(42.dp).clickable(role = Role.Button) {
                    val settings = SettingsManager.getInstance(activity)
                    EditorColorPickerDialog(activity).show(argb, settings.getRecentSubtitleColors()) {
                        settings.rememberSubtitleColor(it)
                        change(it)
                    }
                })
        }
    }

    @Composable
    private fun NumberInput(label: Int, text: String, max: Int, valid: Boolean, update: (String) -> Unit) {
        val title = stringResource(label)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                text, update, Modifier.weight(1f), label = { Text(title) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = !valid, supportingText = if (!valid) {
                    { Text(stringResource(R.string.vtt_style_number_range, max)) }
                } else null
            )
            for (delta in listOf(-1, 1)) {
                val hint = stringResource(if (delta < 0) R.string.vtt_style_decrease else R.string.vtt_style_increase, title)
                IconButton({
                    update(format(((number(text) ?: 0.0) + delta).coerceIn(0.0, max.toDouble())))
                }, Modifier.semantics { contentDescription = hint }) {
                    Text(if (delta < 0) "−" else "+")
                }
            }
        }
    }

    private fun number(raw: String): Double? = raw.trim().replace(',', '.').let {
        if (it.isEmpty()) 0.0 else it.toDoubleOrNull()?.takeIf(Double::isFinite)
    }

    private fun valid(text: String, max: Int, imported: Boolean): Boolean {
        val value = number(text) ?: return false
        return value in 0.0..max.toDouble() && (imported || decimalPattern.matches(text.trim()))
    }

    private fun format(value: Double) = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    private val namePattern = Regex("[A-Za-z0-9_#-]+")
    private val decimalPattern = Regex("[0-9]*(?:[.,][0-9]?)?")
}
