package com.subtitleedit.editor

import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.subtitleedit.editor.ui.documentDialog
import com.subtitleedit.R
import com.subtitleedit.editor.ui.EditorWindow
import com.subtitleedit.editor.ui.EditorWindowButtons
import com.subtitleedit.editor.ui.editorConfirm
import com.subtitleedit.util.SubtitleAlignmentOps
import com.subtitleedit.util.SubtitleCoordinate
import com.subtitleedit.util.SubtitleCoordinateOps
import java.util.Locale

/** Grid order and alignment numbers match the desktop editor. Coordinates override the grid. */
internal class EditorAlignmentPickerDialog(private val activity: AppCompatActivity) {
    fun show(
        initialAlignment: Int? = null,
        initialCoordinate: SubtitleCoordinate? = null,
        initialCoordinateEnabled: Boolean = false,
        onSelected: (Int?, SubtitleCoordinate?) -> Unit,
        onCoordinatePick: (Int?, SubtitleCoordinate, Boolean) -> Unit = { _, _, _ -> }
    ) = activity.documentDialog { dialog ->
        var alignment by remember { mutableIntStateOf(initialAlignment ?: 2) }
        var coordinates by remember { mutableStateOf(initialCoordinateEnabled) }
        var x by remember { mutableStateOf(format(initialCoordinate?.xPercent)) }
        var y by remember { mutableStateOf(format(initialCoordinate?.yPercent)) }
        var validate by remember { mutableStateOf(false) }

        fun read(): SubtitleCoordinate? {
            validate = true
            return SubtitleCoordinate(percent(x) ?: return null, percent(y) ?: return null)
        }

        fun confirm() {
            val point = if (coordinates) read() ?: return else null
            dialog.dismiss()
            onSelected(alignment.takeUnless { coordinates }, point)
        }

        fun pick() {
            val point = if (x.isBlank() && y.isBlank()) {
                initialCoordinate ?: SubtitleCoordinateOps.defaultForAlignment(alignment)
            } else read() ?: return
            dialog.dismiss()
            onCoordinatePick(alignment.takeUnless { coordinates }, point, coordinates)
        }

        EditorWindow("选择对齐方式", dialog::dismiss, actions = {
            EditorWindowButtons(dialog::dismiss, ::confirm)
        }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SubtitleAlignmentOps.alignments.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { option ->
                                val checked = !coordinates && alignment == option.number
                                val shape = MaterialTheme.shapes.medium
                                val colors = MaterialTheme.colorScheme
                                Box(
                                    Modifier.weight(1f).heightIn(min = 76.dp).clip(shape)
                                        .background(if (checked) colors.primaryContainer else colors.surface)
                                        .border(1.dp, if (checked) colors.primary else colors.outlineVariant, shape)
                                        .selectable(checked, role = Role.RadioButton) {
                                            alignment = option.number
                                            coordinates = false
                                            validate = false
                                        }
                                        .semantics { contentDescription = "${option.label}（${option.tag}）" },
                                    contentAlignment = Alignment.Center
                                ) { Text(option.label) }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).toggleable(coordinates, role = Role.Checkbox) {
                        coordinates = it
                        validate = false
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(coordinates, onCheckedChange = null)
                        Text("坐标值", Modifier.padding(start = 8.dp))
                    }
                    IconButton(::pick) { Icon(painterResource(R.drawable.ic_crosshair), "在视频中选择坐标") }
                    IconButton({
                        activity.editorConfirm(
                            "坐标值", "坐标使用百分比表示，横坐标从左到右，纵坐标从上到下。点击准心后可在视频画面中拖动。",
                            confirm = "知道了", cancel = null
                        )
                    }) { Text("?") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CoordinateField("横坐标 %", x, validate) { x = it }
                    CoordinateField("纵坐标 %", y, validate) { y = it }
                }
            }
        }
    }

    @Composable
    private fun RowScope.CoordinateField(label: String, value: String, validate: Boolean, update: (String) -> Unit) {
        val invalid = validate && percent(value) == null
        OutlinedTextField(value, update, Modifier.weight(1f), label = { Text(label) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = invalid,
            supportingText = if (invalid) { { Text("请输入 0 到 100 之间的数值") } } else null)
    }

    private fun percent(input: String) = input.trim().toFloatOrNull()?.takeIf { it in 0f..100f }

    private fun format(value: Float?) =
        value?.let { "%.1f".format(Locale.US, it).trimEnd('0').trimEnd('.') }.orEmpty()
}
