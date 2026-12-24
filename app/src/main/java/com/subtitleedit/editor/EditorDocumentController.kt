package com.subtitleedit.editor

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.subtitleedit.EditorViewModel
import com.subtitleedit.SaveContinuation
import com.subtitleedit.adapter.TranslationPreviewItem
import com.subtitleedit.chooseMatchingFile
import com.subtitleedit.editor.ui.editorChoice
import com.subtitleedit.editor.ui.editorConfirm
import com.subtitleedit.editor.ui.editorDecision
import com.subtitleedit.editor.ui.editorProgress
import com.subtitleedit.util.DraftManager
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.usecase.LoadSubtitleDocumentUseCase
import com.subtitleedit.util.PickedUriAccess
import com.subtitleedit.util.SubtitleFormatPolicy
import com.subtitleedit.util.SubtitleParser
import com.subtitleedit.util.SubtitleSerialization
import com.subtitleedit.util.SubtitleSourceSynchronizer
import com.subtitleedit.util.subtitle.SubtitleDocument
import com.subtitleedit.view.SourceEditorView
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.charset.Charset

/** Coordinates document ownership, background parsing and save targets for this editor. */
internal class EditorDocumentController(
    private val activity: AppCompatActivity,
    private val stateModel: EditorViewModel,
    private val install: (String, Prepared) -> Unit,
    private val attachMedia: (File, EditorMediaType, Boolean?) -> Unit,
    private val cancelMediaLoad: () -> Unit,
    private val setTitle: (String) -> Unit,
    private val pickDestination: (String) -> Unit,
    private val editableContent: (Boolean) -> String?,
    private val canSave: () -> Boolean,
    private val showMessage: (String) -> Unit
) {
    private val settings = SettingsManager.getInstance(activity)
    private val loader = LoadSubtitleDocumentUseCase(stateModel.subtitleRepository)
    private val lifecycleScope get() = activity.lifecycleScope
    private val fileSessionController = EditorFileSessionController(activity, stateModel.subtitleRepository)
    private val saveSessionController = EditorSaveSessionController(activity, stateModel.subtitleRepository)
    private val automatic = EditorAutomaticSave(
        activity.applicationContext, lifecycleScope, stateModel, saveSessionController,
        ready = { canSave() && !opening && !saving },
        showMessage = showMessage
    )

    fun onStart() = automatic.start()
    fun onStop() = automatic.stop(flush = !activity.isFinishing)

    private var openJob: Job? = null
    private var saveJob: Job? = null
    private var documentId = 0L
    private val parseDispatcher = Dispatchers.Default.limitedParallelism(1)

    data class Prepared(
        val document: SubtitleDocument,
        val source: SourceEditorView.PreparedDocument?,
        val index: SubtitleSourceSynchronizer.SrtIndex?,
        val showBlankLyrics: Boolean = false
    )

    fun cancelOpen() {
        openJob?.cancel()
        openJob = null
    }

    /** Identify a document independently of its rows: creating a new file may reuse the list. */
    fun documentReplaced() {
        documentId++
        automatic.documentReplaced()
        stateModel.saveCoordinator.cancel()
    }

    private inner class Revision {
        private val id = documentId
        private val rows = stateModel.subtitleEntries
        private val text = stateModel.sourceViewContent
        private val generation = stateModel.documentState.sourceViewEditGeneration
        private val snapshot = stateModel.document.value

        val sameDocument get() = id == documentId && rows === stateModel.subtitleEntries
        val unchanged get() = sameDocument && text === stateModel.sourceViewContent &&
            generation == stateModel.documentState.sourceViewEditGeneration && snapshot === stateModel.document.value

        fun canReplace(): Boolean {
            if (unchanged) return true
            showMessage("编辑内容已变化，已保留当前文档")
            return false
        }
    }

    /** Confirmed commands must still refer to the document shown when the dialog opened. */
    fun guardEdit(action: () -> Unit): () -> Unit {
        val revision = Revision()
        val sourceMode = stateModel.isSourceViewMode
        return {
            if (revision.canReplace() && sourceMode == stateModel.isSourceViewMode) action()
        }
    }

    val opening get() = openJob?.isActive == true
    val saving get() = saveJob?.isActive == true

    private fun open(failure: String, read: suspend Revision.() -> Unit) {
        cancelOpen()
        val revision = Revision()
        openJob = lifecycleScope.launch {
            try {
                revision.read()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                showMessage("$failure：${error.message ?: "未知错误"}")
            }
        }
    }

    private suspend fun prepare(raw: String, name: String) = withContext(parseDispatcher) {
        val removeBlanks = settings.editorGeneral.removeBlanks
        val (content, document) = loader.open(raw, name, removeBlanks)
        ensureActive()
        val index = if (document.format == SubtitleParser.SubtitleFormat.SRT) {
            SubtitleSourceSynchronizer.SrtIndex().takeIf { it.prepare(content, document.entries.size) }
        } else null
        val source = if (document.format.isSourceOnly) SourceEditorView.prepareDocumentText(content) else null
        content to Prepared(document, source, index, showBlankLyrics = !removeBlanks)
    }

    fun loadFile(file: File?, companion: Boolean = false) {
        if (file == null || !file.exists()) {
            showMessage(if (file == null) "文件路径无效" else "文件不存在")
            if (!companion) activity.finish()
            return
        }
        if (!companion && !stateModel.documentLoaded) setTitle(file.name)
        open(if (companion) "读取字幕文件失败" else "读取文件失败") {
            val (charset, content) = withContext(Dispatchers.IO) {
                val charset = fileSessionController.charsetFor(file)
                charset to fileSessionController.readFile(file, charset)
            }
            val (sourceText, prepared) = prepare(content, file.name)
            if (!canReplace()) return@open
            stateModel.currentCharset = charset
            install(sourceText, prepared)
            stateModel.isNewFile = false
        }
    }

    fun openUri(uri: Uri) {
        cancelMediaLoad()
        open("打开文件失败") {
            when (val opened = fileSessionController.prepareOpen(uri)) {
                is EditorFileSessionController.Opened.Subtitle -> {
                    val (fileName, charset, content) = opened
                    val (sourceText, prepared) = prepare(content, fileName)
                    if (!canReplace()) return@open
                    stateModel.currentCharset = charset
                    val mediaTitle = stateModel.documentTitle.takeIf {
                        stateModel.mediaType.hasPlayableMedia
                    }
                    stateModel.openUriSubtitleDocument(uri.toString(), fileName)
                    setTitle(mediaTitle ?: stateModel.documentTitle)
                    takePersistableWritePermission(uri)
                    install(sourceText, prepared)
                    stateModel.hasUnsavedChanges = false
                    stateModel.documentLoaded = true
                    showMessage("文件已打开：$fileName")

                    // Opening a subtitle over existing media is an explicit track replacement.
                    // For a standalone local subtitle, keep its URI as the save target.
                    if (!stateModel.mediaType.hasPlayableMedia) {
                        val subtitle = PickedUriAccess.file(uri) ?: return@open
                        val media = activity.chooseMatchingFile(subtitle, EditorMediaType.SUBTITLE_ONLY) ?: return@open
                        attachMedia(media, EditorMediaType.fromFile(media), null)
                    }
                }

                is EditorFileSessionController.Opened.Media -> {
                    val (fileName, mediaFile, openedType, inspectMp3) = opened
                    // A subtitle-only document keeps its local file as the subtitle sidecar
                    // when media is added, so saving still updates the original subtitle.
                    if (!stateModel.mediaType.hasPlayableMedia && stateModel.documentUri == null) {
                        stateModel.currentFile?.let { subtitle ->
                            stateModel.subtitleFilePath = subtitle.absolutePath
                            stateModel.subtitleFile = subtitle
                        }
                    }
                    attachMedia(mediaFile, openedType, inspectMp3)
                    stateModel.documentState.mediaDisplayName = fileName
                    setTitle(fileName)
                    stateModel.documentLoaded = true
                    showMessage("文件已打开：$fileName")
                }

                EditorFileSessionController.Opened.Unsupported -> {
                    showMessage("请选择字幕或音视频文件")
                    if (activity.intent.action == Intent.ACTION_VIEW) activity.finish()
                }
            }
        }
    }

    private val subtitleFile: File?
        get() = if (stateModel.mediaType.hasPlayableMedia) stateModel.subtitleFile else stateModel.currentFile

    private fun reload(charset: Charset) {
        val file = subtitleFile
        val uri = stateModel.documentUri?.let(Uri::parse)
        if (uri == null && (file == null || !file.exists())) {
            showMessage("当前文件无法重新加载编码，请通过「打开」功能重新选择文件")
            return
        }
        open("切换编码失败") {
            val (name, content) = withContext(Dispatchers.IO) {
                if (uri != null) fileSessionController.fileName(uri) to fileSessionController.readUri(uri, charset)
                else requireNotNull(file).name to fileSessionController.readFile(file, charset)
            }
            val (sourceText, prepared) = prepare(content, name)
            if (!canReplace()) return@open
            stateModel.currentCharset = charset
            install(sourceText, prepared)
            val label = FileUtils.SUPPORTED_ENCODINGS.firstOrNull { !it.isAuto && it.charset == charset }
            showMessage("已切换编码为：" + (label?.displayName ?: charset.name()))
        }
    }

    fun saveFile(continuation: SaveContinuation = SaveContinuation.NONE, saveAs: Boolean = false) {
        if (!canSave() || saving) {
            showMessage("正在同步，请稍候")
            return
        }
        val uri = stateModel.documentUri?.let(Uri::parse)
        val target = subtitleFile
        val chooseDestination = saveAs || (uri == null && (stateModel.isNewFile || target == null))
        stateModel.saveCoordinator.begin(continuation, chooseDestination)
        if (chooseDestination) {
            val document = stateModel.documentState
            pickDestination(editorSaveFileName(settings.editorGeneral.saveAsName, document.subtitleName,
                document.mediaName, stateModel.currentFormat))
        } else persist(uri, target)
    }

    fun onDestination(uri: Uri?) {
        if (!stateModel.saveCoordinator.consumeDestination()) return
        if (uri == null || !canSave() || saving) {
            stateModel.saveCoordinator.cancel()
            if (uri != null) showMessage("正在同步，请稍候")
            return
        }
        persist(uri, null)
    }

    private fun persist(uri: Uri?, file: File?) {
        val content = editableContent(false) ?: return stateModel.saveCoordinator.cancel()
        val charset = stateModel.currentCharset
        val revision = Revision()
        saveJob = lifecycleScope.launch {
            val result = stateModel.saveCoordinator.writes.withLock {
                if (uri != null) saveSessionController.saveUri(uri, content, charset)
                else saveSessionController.saveFile(requireNotNull(file), content, charset)
            }
            ensureActive()
            val name = if (result.success && uri != null) {
                withContext(Dispatchers.IO) { fileSessionController.fileName(uri) }
            } else null
            // An asynchronous save cannot mark a later edit clean or close a newer document.
            val current = revision.unchanged
            if (result.success) {
                if (revision.sameDocument && uri != null && name != null) {
                    stateModel.saveUriSubtitleDocument(uri.toString(), name)
                    takePersistableWritePermission(uri)
                    setTitle(stateModel.documentTitle)
                }
                if (current) stateModel.markDocumentSaved()
                showMessage(if (current) "保存成功" else "已保存，后续更改尚未保存")
            } else {
                showMessage("保存失败：" + result.error?.message)
            }
            if (stateModel.saveCoordinator.complete(result.success && current) == SaveContinuation.FINISH) {
                activity.finish()
            }
        }
    }

    private fun takePersistableWritePermission(uri: Uri) {
        runCatching {
            PickedUriAccess.retainPermission(activity, uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    fun showEncodingDialog() {
        val encodings = FileUtils.SUPPORTED_ENCODINGS.filterNot { it.isAuto }
        val currentIndex = encodings.indexOfFirst { it.charset == stateModel.currentCharset }

        activity.editorChoice("选择编码", encodings.map { it.displayName }, currentIndex) { which ->
            val newCharset = encodings[which].charset
            if (newCharset != stateModel.currentCharset) {
                activity.editorDecision(
                    "切换编码", "请选择使用指定编码重新加载文件，或以该编码保存当前内容。", "重载", "保存",
                    onPrimary = { reload(newCharset) },
                    onSecondary = { stateModel.currentCharset = newCharset; saveFile() }
                )
            }
        }
    }

    /**
     * 保存草稿
     */
    fun saveDraft() {
        val content = editableContent(true) ?: return
        saveDraftContent(content) { savedFileName ->
            com.subtitleedit.util.OverwritingToast.makeText(activity, "草稿已保存：$savedFileName", Toast.LENGTH_LONG).show()
        }
    }

    private fun saveDraftContent(content: String, onSaved: (String) -> Unit) {
        val folderName = stateModel.currentFile?.name ?: "未命名"
        val subtitleFile = if (stateModel.mediaType.hasPlayableMedia) {
            stateModel.subtitleFile ?: stateModel.currentFile
        } else stateModel.currentFile
        val subtitleName = "${subtitleFile?.nameWithoutExtension ?: "未命名"}.${SubtitleFormatPolicy.extension(stateModel.currentFormat)}"
        lifecycleScope.launch {
            try {
                val savedFileName = withContext(Dispatchers.IO) {
                    DraftManager.saveDraft(activity, folderName, subtitleName, content)
                }
                onSaved(savedFileName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showMessage("保存草稿失败：${error.message ?: "未知错误"}")
            }
        }
    }

    fun saveTranslationDraft(previewItems: List<TranslationPreviewItem>) {
        if (!previewItems.all { it.matchesSource(stateModel.subtitleEntries) }) {
            showMessage("字幕已变化，请重新翻译")
            return
        }
        val draftEntries = stateModel.subtitleEntries.map { it.copy() }
        previewItems.filter { it.apply }.forEach { item ->
            draftEntries.getOrNull(item.entryPosition)?.text = item.translatedText
        }
        val draftContent = SubtitleSerialization.serialize(
            stateModel.document.value.copy(header = stateModel.documentHeader, footer = stateModel.documentFooter),
            stateModel.currentFormat, draftEntries, stateModel.sourceViewContent
        )
        saveDraftContent(draftContent) { savedFileName ->
            showMessage("翻译草稿已保存：$savedFileName")
        }
    }

    /**
     * 加载草稿内容（覆盖当前内容）
     */
    fun loadDraftContent(content: String, draftFileName: String) {
        activity.editorConfirm("加载草稿", "确定要用草稿内容覆盖当前编辑内容吗？（只覆盖内容，不更改文件名）") {
            applyDraftContent(content, draftFileName)
        }
    }

    private fun applyDraftContent(content: String, draftFileName: String) {
        // The modal keeps user edits behind the worker parse. Also reject a result if an
        // already pending source/list operation publishes a newer document while it runs.
        cancelOpen()
        val revision = Revision()
        val filePath = stateModel.filePath
        val loading = activity.editorProgress("正在加载草稿…")
        openJob = lifecycleScope.launch {
            try {
                val (sourceText, prepared) = prepare(content, draftFileName)
                if (!revision.unchanged || stateModel.filePath != filePath) {
                    showMessage("编辑内容已变化，请重新应用草稿")
                    return@launch
                }
                install(sourceText, prepared)
                stateModel.hasUnsavedChanges = true
                showMessage("已加载草稿：$draftFileName")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showMessage("加载草稿失败：${error.message ?: "未知错误"}")
            } finally {
                loading.dismiss()
            }
        }
    }

}
