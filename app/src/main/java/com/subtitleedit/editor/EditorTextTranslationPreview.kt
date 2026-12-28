package com.subtitleedit.editor

import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.subtitleedit.ComposeDialogHandle
import com.subtitleedit.PageTranslationSettingsActivity
import com.subtitleedit.R
import com.subtitleedit.editor.ui.editorConfirm
import com.subtitleedit.translation.OnlinePageTranslation
import com.subtitleedit.translation.TextDocumentPreviewer
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SubtitleTextSplitOps
import com.subtitleedit.view.SourceEditorView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Displays the translation in its own view so saving and editing always target the source. */
internal class EditorTextTranslationPreview(
    private val activity: AppCompatActivity,
    private val container: FrameLayout,
    private val source: SourceEditorView,
    private val onStateChanged: () -> Unit,
    private val showMessage: (String) -> Unit
) {
    private var job: Job? = null
    private var settingsDialog: ComposeDialogHandle? = null
    private var preview: SourceEditorView? = null
    private var originalViewport: SourceEditorView.DocumentViewport? = null
    val running: Boolean get() = job != null
    val active: Boolean get() = running || preview != null

    fun start() {
        if (active) return
        val original = source.getDocumentText()
        if (original.isBlank()) {
            showMessage(activity.getString(R.string.editor_text_translation_no_changes))
            return
        }
        val initialViewport = source.captureDocumentViewport()
        source.clearFocus()
        WindowInsetsControllerCompat(activity.window, source).hide(WindowInsetsCompat.Type.ime())
        val translation = activity.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            val request = coroutineContext[Job]
            try {
                val (result, translated) = withContext(Dispatchers.Default) {
                    val context = activity.applicationContext
                    val options = SettingsManager.getInstance(context).getPageTranslationOptions()
                    val result = OnlinePageTranslation.openPreview(context, options, OnlinePageTranslation.systemLocale()).use { session ->
                        TextDocumentPreviewer().preview(original, session.plan, session) { text, offset ->
                            SubtitleTextSplitOps.wordStartAt(context, text, offset)
                        }
                    }
                    ensureActive()
                    result to result.text.takeIf { it != original }?.let(SourceEditorView::prepareDocumentText)
                }
                if (translated != null) {
                    source.stopScroll()
                    originalViewport = source.captureDocumentViewport()
                    val matchingViewport = if (source.getDocumentText() == original) {
                        originalViewport ?: initialViewport
                    } else initialViewport
                    preview = SourceEditorView(activity).apply {
                        id = R.id.editor_text_translation_content
                        setPreparedDocumentText(translated)
                        setDocumentEnabled(false)
                        matchingViewport?.let { scrollTextToTop(result.translatedOffset(it.visibleTextOffset)) }
                        container.addView(this, FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                        ))
                    }
                    source.visibility = View.INVISIBLE
                }
                val issue = result.issue
                when {
                    issue?.needsSettings == true -> {
                        settingsDialog = activity.editorConfirm(
                            activity.getString(R.string.page_translation_baidu_settings),
                            activity.getString(issue.message),
                            activity.getString(R.string.page_translation_open_settings),
                            activity.getString(android.R.string.cancel),
                        ) {
                            close()
                            activity.startActivity(Intent(activity, PageTranslationSettingsActivity::class.java))
                        }
                    }
                    issue != null -> showMessage(activity.getString(issue.message))
                    result.hasFailures -> showMessage(activity.getString(R.string.editor_text_translation_partial_failure))
                    translated == null -> showMessage(activity.getString(R.string.editor_text_translation_no_changes))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage(activity.getString(R.string.editor_text_translation_partial_failure))
            } finally {
                if (job === request) {
                    job = null
                    onStateChanged()
                }
            }
        }
        job = translation
        onStateChanged()
        translation.start()
    }

    fun close(): Boolean {
        val wasActive = active
        val previousJob = job
        job = null
        previousJob?.cancel()
        settingsDialog?.dismiss()
        settingsDialog = null
        preview?.let {
            container.removeView(it)
            source.visibility = View.VISIBLE
            originalViewport?.let(source::restoreDocumentViewport)
        }
        preview = null
        originalViewport = null
        if (wasActive) onStateChanged()
        return wasActive
    }
}
