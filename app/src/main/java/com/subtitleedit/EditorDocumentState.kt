package com.subtitleedit

import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.subtitle.LrcVariant
import com.subtitleedit.util.subtitle.SubtitleDocument
import com.subtitleedit.util.subtitle.WebVttSourceHeader
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Editor document state kept separate from transient view and playback state.
 *
 * The fields remain mutable for now to preserve the editor's existing update flow. The
 * compatibility properties in [EditorViewModel] can be removed after callers migrate to this
 * boundary.
 */
internal class EditorDocumentState {
    var filePath = ""
    var currentFile: File? = null
    var subtitleFilePath = ""
    var subtitleFile: File? = null
    var documentUri: String? = null
    private var uriSubtitleName: String? = null
    var mediaDisplayName: String? = null
    val subtitleName: String?
        get() = uriSubtitleName ?: if (mediaType.hasPlayableMedia) subtitleFile?.name else currentFile?.name
    val mediaName: String?
        get() = if (mediaType.hasPlayableMedia) mediaDisplayName ?: currentFile?.name else null
    var documentTitle = "未命名"
    var subtitleEntries = mutableListOf<SubtitleEntry>()
    var lastIndexedEntryCount = -1
    var currentCharset: Charset = StandardCharsets.UTF_8
    var currentFormat: SubtitleParser.SubtitleFormat = SubtitleParser.SubtitleFormat.UNKNOWN
    var showBlankLyrics = false
    var documentLrcVariant = LrcVariant.CENTISECONDS
    var documentHeader = ""
    var documentFooter = ""
    var originalFileContent = ""
    var sourceViewContent = ""
    var sourceViewNeedsListSync = false
    // Automatic draft backups track edits independently of whether the file was saved.
    val editVersion = MutableStateFlow(0L)
    var backedUpVersion = 0L
    var backupDueAt = 0L
    var hasUnsavedChanges = false
        set(value) {
            field = value
            if (value) editVersion.value++
        }
    var isNewFile = true
    var currentFormatInfo = ""
    var clipboardTexts: List<String> = emptyList()
    var mediaType = EditorMediaType.SUBTITLE_ONLY
    var historyEntriesSnapshot: List<SubtitleEntry> = emptyList()
    var historySelectionSnapshot: Set<Long> = emptySet()
    var sourceHistoryTextSnapshot = ""
    var historyBaselineInitialized = false
    var sourceViewEditGeneration = 0L
    var sourceViewEntriesGeneration = 0L

    val subtitleDocument: SubtitleDocument
        get() = SubtitleDocument(
            format = currentFormat,
            entries = subtitleEntries.map { it.copy() },
            header = documentHeader,
            footer = documentFooter,
            lrcVariant = documentLrcVariant
        )

    /** Refresh the VTT metadata prefix without treating its first cue identifier as header text. */
    fun updateVttMetadataForSourceEdit(content: String, editedLine: Int) {
        if (currentFormat != SubtitleParser.SubtitleFormat.VTT) return
        WebVttSourceHeader.forSourceEdit(content, editedLine, subtitleEntries.isNotEmpty())?.let {
            documentHeader = it
        }
    }

    fun replaceDocument(document: SubtitleDocument) {
        currentFormat = document.format
        documentLrcVariant = document.lrcVariant
        documentHeader = document.header
        documentFooter = document.footer
        subtitleEntries = document.entries.map { it.copy() }.toMutableList()
    }

    fun startNewSubtitleDocument() {
        clearSubtitleDocumentReference()
        documentLrcVariant = LrcVariant.CENTISECONDS
        if (!mediaType.hasPlayableMedia) {
            filePath = ""
            currentFile = null
        }
        documentTitle = titleForSubtitleDocument("未命名")
        isNewFile = true
    }

    fun openUriSubtitleDocument(uri: String, subtitleTitle: String) {
        clearSubtitleDocumentReference()
        if (!mediaType.hasPlayableMedia) {
            filePath = ""
            currentFile = null
        }
        documentUri = uri
        uriSubtitleName = subtitleTitle
        documentTitle = titleForSubtitleDocument(subtitleTitle)
        isNewFile = false
    }

    fun saveUriSubtitleDocument(uri: String, subtitleTitle: String) {
        subtitleFilePath = ""
        subtitleFile = null
        documentUri = uri
        uriSubtitleName = subtitleTitle
        documentTitle = titleForSubtitleDocument(subtitleTitle)
        isNewFile = false
    }

    private fun clearSubtitleDocumentReference() {
        subtitleFilePath = ""
        subtitleFile = null
        documentUri = null
        uriSubtitleName = null
    }

    private fun titleForSubtitleDocument(subtitleTitle: String): String {
        return if (mediaType.hasPlayableMedia) {
            currentFile?.name ?: subtitleTitle
        } else {
            subtitleTitle
        }
    }
}
