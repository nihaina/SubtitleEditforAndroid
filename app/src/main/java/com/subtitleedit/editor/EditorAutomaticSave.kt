package com.subtitleedit.editor

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.subtitleedit.EditorViewModel
import com.subtitleedit.usecase.SaveSubtitleDocumentUseCase
import com.subtitleedit.util.DraftManager
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.settings.SaveAsName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** File writes wait for a pause in editing. The independent draft timer also runs during continuous edits. */
internal class EditorAutomaticSave(
    private val app: Context,
    private val scope: CoroutineScope,
    private val model: EditorViewModel,
    private val writer: EditorSaveSessionController,
    private val ready: () -> Boolean,
    private val showMessage: (String) -> Unit
) {
    private val settings = SettingsManager.getInstance(app)
    private val state = model.documentState
    private val serialize = SaveSubtitleDocumentUseCase(model.subtitleRepository)
    private var observers: Job? = null
    private var started = false
    private var documentId = 0L

    fun documentReplaced() {
        documentId++
        state.backedUpVersion = state.editVersion.value
        state.backupDueAt = 0L
        if (started) start()
    }

    fun start() {
        started = true
        observers?.cancel()
        val options = settings.editorGeneral
        observers = scope.launch {
            if (options.autoSave) launch {
                state.editVersion.collect { version ->
                    if (!state.hasUnsavedChanges) return@collect
                    delay(800)
                    while (version == state.editVersion.value && !stable()) delay(250)
                    if (version == state.editVersion.value) saveFile()
                }
            }
            if (options.autoBackup) launch {
                state.editVersion.collect {
                    if (state.editVersion.value == state.backedUpVersion) return@collect
                    if (state.backupDueAt == 0L) {
                        state.backupDueAt = SystemClock.elapsedRealtime() + options.backupIntervalMinutes * 60_000L
                    }
                    delay(state.backupDueAt - SystemClock.elapsedRealtime())
                    while (!stable()) delay(250)
                    state.backupDueAt = 0L
                    backup()
                }
            }
        }
    }

    fun stop(flush: Boolean) {
        started = false
        observers?.cancel()
        observers = null
        if (flush && settings.editorGeneral.autoSave && stable()) scope.launch { saveFile() }
    }

    private fun stable() = model.documentLoaded && ready() && !model.waveformDragging &&
        !model.waveformSourceEditsPending && !model.isSourceViewTransitioning && !model.saveCoordinator.awaitingDestination

    /** Only immutable snapshots leave the main thread. Source edits need not wait for list parsing. */
    private suspend fun content(): String {
        val source = state.sourceViewContent
        val sourceMode = model.isSourceViewMode
        val snapshot = if (sourceMode) model.document.value else state.subtitleDocument
        return withContext(Dispatchers.Default) {
            checkNotNull(serialize(snapshot, source, sourceMode))
        }
    }

    private suspend fun saveFile() {
        val id = documentId
        val version = state.editVersion.value
        val uri = state.documentUri?.let(Uri::parse)
        val file = if (state.mediaType.hasPlayableMedia) state.subtitleFile else state.currentFile
        if (!state.hasUnsavedChanges || state.isNewFile || (uri == null && file == null)) return
        val charset = state.currentCharset
        fun current() = id == documentId && state.editVersion.value == version && state.currentCharset == charset &&
            state.documentUri == uri?.toString() && state.hasUnsavedChanges && stable()
        try {
            val text = content()
            val result = model.saveCoordinator.writes.withLock {
                if (!current() || !settings.editorGeneral.autoSave) return
                if (uri != null) writer.saveUri(uri, text, charset)
                else writer.saveFile(requireNotNull(file), text, charset)
            }
            if (result.success) {
                if (current()) model.markDocumentSaved()
            } else if (current()) {
                showMessage("自动保存失败：${result.error?.message}")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (current()) showMessage("自动保存失败：${error.message}")
        }
    }

    private suspend fun backup() {
        val version = state.editVersion.value
        if (version == state.backedUpVersion || !settings.editorGeneral.autoBackup) return
        val folder = state.mediaName ?: state.subtitleName ?: "未命名"
        val name = editorSaveFileName(SaveAsName.SUBTITLE, state.subtitleName, state.mediaName, state.currentFormat)
        try {
            val text = content()
            withContext(Dispatchers.IO) {
                DraftManager.saveAutoDraft(DraftManager.getDraftsDir(app), folder, name, text)
                DraftManager.scheduleCleanup(app)
            }
            state.backedUpVersion = version
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            showMessage("自动备份失败：${error.message}")
        }
    }
}
