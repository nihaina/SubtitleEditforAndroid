package com.subtitleedit.util

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.subtitleedit.ui.components.AppDialog

@Composable
internal fun UpdateAvailableDialog(
    update: UpdateChecker.UpdateInfo,
    onDismiss: () -> Unit,
    onDownload: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
        properties = DialogProperties(
            dismissOnBackPress = !update.forceUpdate,
            dismissOnClickOutside = !update.forceUpdate,
            usePlatformDefaultWidth = false
        ),
        title = { Text("发现新版本 ${update.versionName}", style = MaterialTheme.typography.titleLarge) },
        text = { ReleaseNotes(update.releaseNotes) },
        confirmButton = {
            TextButton(onClick = onDownload) { Text("前往下载") }
        },
        dismissButton = if (update.forceUpdate) null else {
            { TextButton(onClick = onDismiss) { Text("稍后") } }
        }
    )
}

@Composable
private fun ReleaseNotes(notes: String) {
    val entries = remember(notes) { parseReleaseNotes(notes) }
    val firstNumbered = entries.indexOfFirst { it.marker != null }
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        entries.forEachIndexed { index, entry ->
            when {
                index < firstNumbered -> Text(
                    text = entry.text,
                    modifier = Modifier.fillMaxWidth()
                        .background(colors.primaryContainer, MaterialTheme.shapes.medium)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    color = colors.onPrimaryContainer,
                    style = MaterialTheme.typography.bodyMedium
                )
                entry.marker != null -> Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = entry.marker,
                        modifier = Modifier.alignByBaseline().widthIn(min = 20.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.primary,
                        softWrap = false
                    )
                    Text(
                        text = entry.text,
                        modifier = Modifier.alignByBaseline().weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface
                    )
                }
                else -> Text(entry.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

internal data class ReleaseNote(val text: String, val marker: String? = null)

// Older releases use both "1.内容" and "1. 内容". Leave version strings like "1.2.9" intact.
private val numberedNote = Regex("""(\d+[.、．])(?!\d)\s*(.+)""")

internal fun parseReleaseNotes(notes: String): List<ReleaseNote> = buildList {
    for (line in notes.lineSequence()) {
        val text = line.trim()
        if (text.isEmpty()) continue
        val match = numberedNote.matchEntire(text)
        when {
            match != null -> add(ReleaseNote(match.groupValues[2], match.groupValues[1]))
            line.first().isWhitespace() && lastOrNull()?.marker != null -> {
                val previous = removeAt(lastIndex)
                add(previous.copy(text = previous.text + "\n" + text))
            }
            else -> add(ReleaseNote(text))
        }
    }
}
