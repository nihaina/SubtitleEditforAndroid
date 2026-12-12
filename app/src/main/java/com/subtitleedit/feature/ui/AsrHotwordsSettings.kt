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
import com.subtitleedit.util.AsrHotwordFile
import com.subtitleedit.util.AsrHotwords
import com.subtitleedit.util.Qwen3AsrBudget
import com.subtitleedit.util.Qwen3AsrModelBudget
import com.subtitleedit.util.Qwen3AsrHotwords
import com.k2fsa.sherpa.onnx.Qwen3HotwordTokenizer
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

private class WordCounter(val limit: Int, val measure: (List<String>) -> AsrHotwords.Usage)

@Composable
internal fun AsrHotwordsSettings(
    settings: SettingsManager,
    refreshKey: Int,
    visible: Boolean,
    isFunAsrNano: Boolean,
) {
    fun readWords() = AsrHotwords.parse(
        if (isFunAsrNano) settings.getFunAsrNanoHotwordsText() else settings.getQwen3AsrHotwordsText()
    )
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember(settings, refreshKey, isFunAsrNano) {
        mutableStateOf(if (isFunAsrNano) settings.isFunAsrNanoHotwordsEnabled() else settings.isQwen3AsrHotwordsEnabled())
    }
    var words by remember(settings, isFunAsrNano) { mutableStateOf(readWords()) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val modelPath = remember(settings, refreshKey, isFunAsrNano) {
        if (isFunAsrNano) settings.getFunAsrNanoModelPath() else settings.getQwen3AsrTokenizerPath()
    }
    val decoderPath = remember(settings, refreshKey, isFunAsrNano) {
        if (isFunAsrNano) "" else settings.getQwen3AsrDecoderPath()
    }
    val defaultLimit = if (isFunAsrNano) AsrHotwords.FUN_ASR_MAX_TOKENS else Qwen3AsrBudget.MAX_HOTWORD_TOKENS
    var limit by remember(modelPath, decoderPath, isFunAsrNano) { mutableStateOf(defaultLimit) }
    // Load only when the tab needs to measure a non-empty list.
    val tokenizer = remember(modelPath, decoderPath, isFunAsrNano) {
        scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            if (modelPath.isBlank()) return@async null
            val root = PickedUriAccess.file(Uri.parse(modelPath)) ?: return@async null
            try {
                if (isFunAsrNano) {
                    val encoder = FunAsrNanoQwenTokenizer(File(root, "assets/qwen3-tokenizer"))
                    WordCounter(defaultLimit) { list ->
                        AsrHotwords.measure(list, defaultLimit) { encoder.encode(it.joinToString(", ")).size }
                    }
                } else {
                    val decoder = PickedUriAccess.file(Uri.parse(decoderPath))?.takeIf { it.isFile }
                    val budget = Qwen3AsrBudget.fromCacheLength(decoder?.let(Qwen3AsrModelBudget::readCacheLength))
                    WordCounter(budget.hotwordLimit) { list ->
                        Qwen3AsrHotwords.prepare(list, budget) { csv, limit ->
                            Qwen3HotwordTokenizer.measure(root.absolutePath, csv, limit)
                        }.usage
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
    }
    var measuredList by remember(tokenizer) { mutableStateOf<List<String>?>(null) }
    var usage by remember(tokenizer) { mutableStateOf<AsrHotwords.Usage?>(null) }
    val counting = words.isNotEmpty() && measuredList != words

    suspend fun measure(list: List<String>): AsrHotwords.Usage? {
        val encoder = tokenizer.await() ?: return null
        limit = encoder.limit
        return withContext(Dispatchers.Default) {
            try {
                encoder.measure(list)
            } catch (_: IllegalStateException) {
                // Incomplete vocabulary. Keep the list editable until the model is reimported.
                null
            }
        }
    }

    LaunchedEffect(settings, refreshKey, isFunAsrNano) {
        words = readWords()
    }
    LaunchedEffect(visible, words, tokenizer) {
        if (visible && words.isNotEmpty() && counting) {
            val snapshot = words
            usage = measure(snapshot)
            measuredList = snapshot
        }
    }

    fun save(list: List<String>) {
        val text = list.joinToString("\n")
        if (isFunAsrNano) settings.setFunAsrNanoHotwordsText(text) else settings.setQwen3AsrHotwordsText(text)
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
        if (added == 0) return message(R.string.asr_hotwords_duplicate)
        if (merged.size > limit) {
            return message(R.string.asr_hotwords_count_limit, limit)
        }
        val candidate = measure(merged)
        if (candidate?.limited == true) {
            return message(R.string.asr_hotwords_limit, limit)
        }
        usage = candidate
        measuredList = merged
        save(merged)
        if (imported) message(R.string.asr_hotwords_imported, added) else adding = false
    }

    val importer = rememberLauncherForActivityResult(AppFilePickerContracts.OpenDocument(setOf("json"))) { uri ->
        if (uri != null) runOperation(R.string.asr_hotwords_read_failed) {
            val incoming = withContext(Dispatchers.IO) {
                AsrHotwordFile.read(requireNotNull(PickedUriAccess.file(uri)))
            }
            merge(incoming, imported = true)
        }
    }
    val exporter = rememberLauncherForActivityResult(AppFilePickerContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runOperation(R.string.asr_hotwords_write_failed) {
            val snapshot = words
            withContext(Dispatchers.IO) {
                AsrHotwordFile.write(requireNotNull(PickedUriAccess.file(uri)), snapshot)
            }
            message(R.string.asr_hotwords_exported, snapshot.size)
        }
    }

    val measured = usage
    val summary = when {
        words.isEmpty() -> stringResource(R.string.asr_hotwords_usage, 0, 0, limit)
        counting -> stringResource(R.string.asr_hotwords_loading, words.size)
        measured == null -> stringResource(R.string.asr_hotwords_unavailable, words.size)
        measured.limited -> stringResource(R.string.asr_hotwords_limited, measured.used, measured.total, measured.tokens)
        else -> stringResource(R.string.asr_hotwords_usage, words.size, measured.tokens, limit)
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
                        if (isFunAsrNano) settings.setFunAsrNanoHotwordsEnabled(it) else settings.setQwen3AsrHotwordsEnabled(it)
                    },
                )
                SettingsTileCard(grouped = true, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = !busy, onClick = { importer.launch(arrayOf("application/json")) }) {
                            Text(stringResource(R.string.asr_hotwords_import))
                        }
                        TextButton(enabled = !busy && words.isNotEmpty(), onClick = { exporter.launch(if (isFunAsrNano) "funasr-hotwords.json" else "qwen3-asr-hotwords.json") }) {
                            Text(stringResource(R.string.export))
                        }
                        TextButton(onClick = { showHelp = true }) { Text(stringResource(R.string.qwen3_asr_hotwords_help)) }
                        Spacer(Modifier.weight(1f))
                        FilledIconButton(enabled = !busy, onClick = { adding = true }) {
                            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.asr_hotwords_add))
                        }
                    }
                }
            }
        }
        if (words.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.asr_hotwords_empty),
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
                            stringResource(R.string.asr_hotwords_remove, word),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
    if (adding) {
        AddHotwordDialog(words, busy, onDismiss = { adding = false }) { word ->
            runOperation(R.string.asr_hotwords_add_failed) { merge(listOf(word), imported = false) }
        }
    }
    if (showHelp) {
        AppAlertDialog(
            title = stringResource(R.string.qwen3_asr_hotwords_help_title),
            message = stringResource(
                if (isFunAsrNano) R.string.funasr_nano_hotwords_help_message else R.string.qwen3_asr_hotwords_help_message,
                limit,
            ),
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
        !AsrHotwords.validWord(word) ->
            stringResource(R.string.asr_hotwords_invalid, AsrHotwords.MAX_WORD_LENGTH)
        word in words -> stringResource(R.string.asr_hotwords_duplicate)
        else -> null
    }
    AppInputDialog(
        onDismissRequest = onDismiss,
        dismissOnBackPress = !busy,
        dismissOnClickOutside = !busy,
        title = { Text(stringResource(R.string.asr_hotwords_add)) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("asr-hotword-input"),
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
                Text(stringResource(R.string.asr_hotwords_add_action))
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
