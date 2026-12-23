package com.subtitleedit.editor

import android.graphics.Typeface
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.editor.ui.documentDialog
import com.subtitleedit.editor.ui.EditorWindow
import com.subtitleedit.editor.ui.EditorWindowButtons
import com.subtitleedit.util.SubtitleFontChoice
import com.subtitleedit.util.SubtitleFontManager
import com.subtitleedit.util.SubtitleFontMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal class EditorFontPickerDialog(private val activity: AppCompatActivity) {
    fun show(
        initialName: String,
        localDir: File?,
        onChooseFile: () -> Unit,
        onConfirm: (SubtitleFontChoice) -> Unit
    ) = activity.documentDialog { dialog ->
        val name = initialName.trim()
        var filter by remember { mutableStateOf("") }
        var selected by remember { mutableStateOf(SubtitleFontChoice(name.ifBlank { "sans-serif" })) }
        var fonts by remember { mutableStateOf<Fonts?>(null) }
        LaunchedEffect(Unit) {
            val catalog = withContext(Dispatchers.IO) { loadFonts(name, localDir) }
            selected = catalog.initial
            fonts = catalog
        }
        val preview by produceState<FontFamily>(FontFamily.Default, selected) {
            val choice = selected
            value = withContext(Dispatchers.IO) {
                val face = runCatching {
                    choice.file?.let { Typeface.Builder(it).setTtcIndex(choice.collectionIndex).build() }
                        ?: Typeface.create(choice.name, Typeface.NORMAL)
                }.getOrNull() ?: Typeface.DEFAULT
                FontFamily(face)
            }
        }

        EditorWindow("选择字体", dialog::dismiss, 680.dp, actions = {
            EditorWindowButtons(dialog::dismiss, {
                dialog.dismiss()
                onConfirm(selected)
            }, enabled = fonts != null)
        }) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("搜索字体") })
                Text("当前字体：${selected.name}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "AaBbCc 0123 你好 字幕\n${selected.name}",
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
                        .padding(8.dp),
                    fontFamily = preview, fontSize = 18.sp, textAlign = TextAlign.Center
                )
                FilledTonalButton({
                    dialog.dismiss()
                    onChooseFile()
                }, Modifier.fillMaxWidth()) { Text("选择字体文件") }
                val loaded = fonts
                if (loaded == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FontList("系统字体", loaded.system, filter, selected, false) { selected = it }
                    FontList("本地字体", loaded.local, filter, selected, true) { selected = it }
                }
            }
        }
    }

    @Composable
    private fun RowScope.FontList(
        title: String, choices: List<SubtitleFontChoice>, filter: String, selected: SubtitleFontChoice,
        local: Boolean, choose: (SubtitleFontChoice) -> Unit
    ) {
        val available = remember(choices, filter) {
            val query = filter.trim()
            choices.filter { it.name.contains(query, true) || (local && it.file?.name?.contains(query, true) == true) }
        }
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.padding(6.dp), style = MaterialTheme.typography.titleSmall)
            LazyColumn(Modifier.fillMaxWidth().height(230.dp).selectableGroup()) {
                if (available.isEmpty()) {
                    item { Text(if (local && choices.isEmpty()) "未导入字体文件" else "无匹配字体", Modifier.padding(8.dp)) }
                }
                items(available) { option ->
                    val checked = option == selected
                    val colors = MaterialTheme.colorScheme
                    Text(
                        option.name,
                        Modifier.fillMaxWidth().background(if (checked) colors.primaryContainer else colors.surfaceContainerHigh,
                            MaterialTheme.shapes.small)
                            .selectable(checked, role = Role.RadioButton) { choose(option) }.padding(8.dp, 12.dp),
                        fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    private data class Fonts(
        val system: List<SubtitleFontChoice>, val local: List<SubtitleFontChoice>, val initial: SubtitleFontChoice
    )

    private fun loadFonts(name: String, directory: File?): Fonts {
        val order = compareBy<SubtitleFontChoice, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val system = SubtitleFontManager.systemFontChoices(activity).toMutableList()
        val local = directory?.listFiles().orEmpty().asSequence()
            .filter { it.isFile && it.canRead() && it.extension.lowercase() in setOf("ttf", "otf", "ttc", "otc") }
            .flatMap { file ->
                SubtitleFontMetadata.families(file).map { SubtitleFontChoice(it.name, file, it.collectionIndex) }
                    .ifEmpty { listOf(SubtitleFontChoice(file.nameWithoutExtension, file)) }
            }.sortedWith(order).toList()
        val selected = system.firstOrNull { it.name.equals(name, true) }
            ?: SubtitleFontManager.resolveSystemFont(activity, name)
            ?: local.firstOrNull { it.name.equals(name, true) || it.file?.name.equals(name, true) }
            ?: SubtitleFontChoice(name.ifBlank { "sans-serif" })
        if (name.isNotBlank() && system.none { it.name.equals(name, true) } && selected !in local) system += selected
        return Fonts(system.sortedWith(order), local, selected)
    }
}
