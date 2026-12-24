package com.subtitleedit

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.editor.EditorAutomaticSave
import com.subtitleedit.editor.EditorSaveSessionController
import com.subtitleedit.util.DraftManager
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.settings.EditorGeneralSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class EditorAutomaticSaveTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = SettingsManager.getInstance(context)
    private val original = settings.editorGeneral
    private val file = File.createTempFile("editor-general-", ".srt", context.cacheDir)
    private val source = "1\n00:00:01,000 --> 00:00:02,000\ninitial\n\n2\n00:00:03,000 --> 00:00:04,000\n\n"

    @After fun cleanUp() {
        settings.editorGeneral = original
        DraftManager.deleteDraftFolder(context, file.name)
        file.delete()
    }

    @Test fun fileSaveAndTimedDraftTrackEditsIndependently() = runBlocking {
        settings.editorGeneral = EditorGeneralSettings(autoSave = true, backupIntervalMinutes = 1)
        file.writeText(source)
        val model = EditorViewModel().apply {
            currentFile = file
            isNewFile = false
            loadSubtitleContent(source, file.name)
        }
        val automatic = EditorAutomaticSave(context, this, model,
            EditorSaveSessionController(context, model.subtitleRepository), { true }, { error(it) })
        automatic.start()
        try {
            val id = model.subtitleEntries.first().stableId
            assertEquals(listOf("initial", ""), model.subtitleEntries.map { it.text })
            val start = SystemClock.elapsedRealtime()
            model.commitSingleEdit(EditorEntryEdit.Text(id, "changed"), emptySet())
            model.commitSingleEdit(EditorEntryEdit.Text(id, "latest"), emptySet())
            withTimeout(10_000) { while (model.hasUnsavedChanges) delay(50) }
            assertTrue("latest" in file.readText())
            assertTrue(model.documentState.backupDueAt >= start + 60_000L)
            assertTrue(DraftManager.getDraftsInFolder(context, file.name).isEmpty())
            // Resume just before the scheduled deadline, without blocking the test for a minute.
            automatic.stop(flush = false)
            model.documentState.backupDueAt = SystemClock.elapsedRealtime() + 200L
            automatic.start()
            withTimeout(10_000) { while (model.documentState.backedUpVersion == 0L) delay(50) }
            val draft = DraftManager.getDraftsInFolder(context, file.name).single()
            assertTrue(draft.name.startsWith("【自动备份】"))
            assertEquals(file.readText(), draft.readText())
        } finally {
            automatic.stop(flush = false)
        }
    }

    @Test fun sourceEditsUseTheUriAndNeverWriteUntitledDocuments() = runBlocking {
        settings.editorGeneral = EditorGeneralSettings(autoSave = true, autoBackup = false)
        file.writeText(source)
        val model = EditorViewModel().apply {
            openUriSubtitleDocument(Uri.fromFile(file).toString(), file.name)
            loadSubtitleContent(source, file.name)
            isSourceViewMode = true
        }
        val automatic = EditorAutomaticSave(context, this, model,
            EditorSaveSessionController(context, model.subtitleRepository), { true }, { error(it) })
        automatic.start()
        try {
            val edited = source.replace("initial", "raw")
            model.setSourceDocumentContent(edited)
            withTimeout(10_000) { while (model.hasUnsavedChanges) delay(50) }
            assertEquals(edited, file.readText())
            model.startNewSubtitleDocument()
            automatic.documentReplaced()
            model.setSourceDocumentContent("untitled")
            delay(1200)
            assertTrue(model.hasUnsavedChanges)
            assertEquals(edited, file.readText())
        } finally {
            automatic.stop(flush = false)
        }
    }
}
