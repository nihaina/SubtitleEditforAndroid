package com.subtitleedit.feature.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.filepicker.AppFilePickerContracts
import com.subtitleedit.ui.components.AppAlertDialog
import com.subtitleedit.ui.components.AppInputDialog
import com.subtitleedit.ui.settings.SettingsTileCard
import com.subtitleedit.ui.settings.SettingsTileGroup
import com.subtitleedit.ui.settings.SettingsTileSwitchRow
import com.subtitleedit.ui.settings.settingsOutlinedTextFieldColors
import com.subtitleedit.ui.theme.AppSpacing
import com.subtitleedit.util.FunAsrNanoHotwordFile
import com.subtitleedit.util.FunAsrNanoHotwords
import com.subtitleedit.util.FunAsrNanoQwenTokenizer
import com.subtitleedit.util.PickedUriAccess
import com.subtitleedit.util.SettingsManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FunAsrNanoHotwordsSettings(settings: SettingsManager, refreshKey: Int, visible: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember(settings, refreshKey) { mutableStateOf(settings.isFunAsrNanoHotwordsEnabled()) }
    var words by remember(settings) { mutableStateOf(FunAsrNanoHotwords.parse(settings.getFunAsrNanoHotwordsText())) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val modelPath = remember(settings, refreshKey) { settings.getFunAsrNanoModelPath() }
    // Pager pre-composes this tab. Keep the vocabulary off the UI thread and load it only on demand.
    val tokenizer = remember(modelPath) {
        scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            if (modelPath.isBlank()) return@async null
            val root = PickedUriAccess.file(Uri.parse(modelPath)) ?: return@async null
            try {
                FunAsrNanoQwenTokenizer(File(root, "assets/qwen3-tokenizer"))
            } catch (_: Exception) {
                null
            }
        }
    }
    var usage by remember(words, tokenizer) { mutableStateOf<FunAsrNanoHotwords.Usage?>(null) }
    var counting by remember(words, tokenizer) { mutableStateOf(words.isNotEmpty()) }

    suspend fun measure(list: List<String>): FunAsrNanoHotwords.Usage? {
        val encoder = tokenizer.await() ?: return null
        return withContext(Dispatchers.Default) {
            try {
                FunAsrNanoHotwords.measure(list, encoder::encode)
            } catch (_: IllegalStateException) {
                // Incomplete vocabulary. Keep the list editable until the model is reimported.
                null
            }
        }
    }

    LaunchedEffect(settings, refreshKey) {
        words = FunAsrNanoHotwords.parse(settings.getFunAsrNanoHotwordsText())
    }
    LaunchedEffect(visible, words, tokenizer) {
        if (visible && words.isNotEmpty() && counting) {
            usage = measure(words)
            counting = false
        }
    }

    fun save(list: List<String>) {
        settings.setFunAsrNanoHotwordsText(list.joinToString("\n"))
        words = list
    }
    fun message(id: Int, vararg args: Any) {
        Toast.makeText(context, context.getString(id, *args), Toast.LENGTH_LONG).show()
    }
    fun runOperation(error: Int, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message(error)
            } finally {
                busy = false
            }
        }
    }

    suspend fun merge(incoming: List<String>, imported: Boolean) {
        val merged = (words + incoming).distinct()
        val added = merged.size - words.size
        if (added == 0) return message(R.string.funasr_hotwords_duplicate)
        if (merged.size > FunAsrNanoHotwords.MAX_TOKENS) {
            return message(R.string.funasr_hotwords_count_limit, FunAsrNanoHotwords.MAX_TOKENS)
        }
        if (measure(merged)?.limited == true) {
            return message(R.string.funasr_hotwords_limit, FunAsrNanoHotwords.MAX_TOKENS)
        }
        save(merged)
        if (imported) message(R.string.funasr_hotwords_imported, added) else adding = false
    }

    val importer = rememberLauncherForActivityResult(AppFilePickerContracts.OpenDocument(setOf("json"))) { uri ->
        if (uri != null) runOperation(R.string.funasr_hotwords_read_failed) {
            val incoming = withContext(Dispatchers.IO) {
                FunAsrNanoHotwordFile.read(requireNotNull(PickedUriAccess.file(uri)))
            }
            merge(incoming, imported = true)
        }
    }
    val exporter = rememberLauncherForActivityResult(AppFilePickerContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runOperation(R.string.funasr_hotwords_write_failed) {
            val snapshot = words
            withContext(Dispatchers.IO) {
                FunAsrNanoHotwordFile.write(requireNotNull(PickedUriAccess.file(uri)), snapshot)
            }
            message(R.string.funasr_hotwords_exported, snapshot.size)
        }
    }

    val measured = usage
    val summary = when {
        words.isEmpty() -> stringResource(R.string.funasr_hotwords_usage, 0, 0, FunAsrNanoHotwords.MAX_TOKENS)
        counting -> stringResource(R.string.funasr_hotwords_loading, words.size)
        measured == null -> stringResource(R.string.funasr_hotwords_unavailable, words.size)
        measured.limited -> stringResource(R.string.funasr_hotwords_limited, measured.used, measured.total, measured.tokens)
        else -> stringResource(R.string.funasr_hotwords_usage, words.size, measured.tokens, FunAsrNanoHotwords.MAX_TOKENS)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(AppSpacing.Page),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            SettingsTileGroup(Modifier.padding(bottom = AppSpacing.CardGap)) {
                SettingsTileSwitchRow(
                    title = stringResource(R.string.qwen3_asr_use_hotwords),
                    description = summary,
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        settings.setFunAsrNanoHotwordsEnabled(it)
                    },
                )
                SettingsTileCard(grouped = true, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = !busy, onClick = { importer.launch(arrayOf("application/json")) }) {
                            Text(stringResource(R.string.funasr_hotwords_import))
                        }
                        TextButton(enabled = !busy && words.isNotEmpty(), onClick = { exporter.launch("funasr-hotwords.json") }) {
                            Text(stringResource(R.string.export))
                        }
                        TextButton(onClick = { showHelp = true }) { Text(stringResource(R.string.qwen3_asr_hotwords_help)) }
                        Spacer(Modifier.weight(1f))
                        FilledIconButton(enabled = !busy, onClick = { adding = true }) {
                            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.funasr_hotwords_add))
                        }
                    }
                }
            }
        }
        if (words.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.funasr_hotwords_empty),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(words, key = { it }) { word ->
            SettingsTileCard(grouped = true, contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 2.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(word, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    IconButton(enabled = !busy, onClick = { save(words - word) }) {
                        Icon(
                            painterResource(R.drawable.ic_delete),
                            stringResource(R.string.funasr_hotwords_remove, word),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
    if (adding) {
        AddHotwordDialog(words, busy, onDismiss = { adding = false }) { word ->
            runOperation(R.string.funasr_hotwords_add_failed) { merge(listOf(word), imported = false) }
        }
    }
    if (showHelp) {
        AppAlertDialog(
            title = stringResource(R.string.qwen3_asr_hotwords_help_title),
            message = stringResource(R.string.funasr_nano_hotwords_help_message, FunAsrNanoHotwords.MAX_TOKENS),
            onConfirm = { showHelp = false },
            onDismiss = { showHelp = false },
        )
    }
}

@Composable
private fun AddHotwordDialog(words: List<String>, busy: Boolean, onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val word = draft.trim()
    val error = when {
        draft.isEmpty() -> null
        !FunAsrNanoHotwords.validWord(word) ->
            stringResource(R.string.funasr_hotwords_invalid, FunAsrNanoHotwords.MAX_WORD_LENGTH)
        word in words -> stringResource(R.string.funasr_hotwords_duplicate)
        else -> null
    }
    AppInputDialog(
        onDismissRequest = onDismiss,
        dismissOnBackPress = !busy,
        dismissOnClickOutside = !busy,
        title = { Text(stringResource(R.string.funasr_hotwords_add)) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("funasr-hotword-input"),
                enabled = !busy,
                singleLine = true,
                label = { Text(stringResource(R.string.qwen3_asr_hotwords)) },
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                colors = settingsOutlinedTextFieldColors(),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(enabled = !busy && word.isNotEmpty() && error == null, onClick = { onAdd(word) }) {
                Text(stringResource(R.string.funasr_hotwords_add_action))
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
