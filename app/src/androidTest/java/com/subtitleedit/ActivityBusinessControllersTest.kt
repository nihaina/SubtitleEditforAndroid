package com.subtitleedit

import android.app.Activity
import android.app.Instrumentation
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.editor.EditorMediaViews
import com.subtitleedit.editor.EditorPlaybackController
import com.subtitleedit.editor.EditorCoordinatePickerController
import com.subtitleedit.editor.EditorFileSessionController
import com.subtitleedit.editor.EditorMediaType
import com.subtitleedit.editor.EditorMergeController
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SubtitleConversionOptions
import com.subtitleedit.util.SubtitleCoordinate
import com.subtitleedit.util.SubtitleFormatConverter
import com.subtitleedit.util.SubtitleFormattingTagOps
import com.subtitleedit.util.SubtitleParser.SubtitleFormat
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActivityBusinessControllersTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<SubtitleEditApplication>()
    private val subtitle = "1\n00:00:00,000 --> 00:00:01,000\n<b>First</b>\n\n" +
        "2\n00:00:01,010 --> 00:00:02,000\nSecond\n\n" +
        "3\n00:00:04,000 --> 00:00:05,000\nThird\n\n" +
        "4\n00:00:05,010 --> 00:00:06,000\nFourth\n"

    private fun withFiles(test: (File) -> Unit) {
        val root = File(app.cacheDir, "activity-controllers-" + System.nanoTime())
        check(root.mkdir())
        try {
            test(root)
        } finally {
            root.deleteRecursively()
        }
    }

    // These tests use app-private files. Return a cancelled system picker result on
    // phones without broad storage access so that MainActivity remains the Compose host.
    private fun withFileTaskHost(test: (ActivityScenario<MainActivity>) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            val filter = IntentFilter(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                addDataScheme("package")
            }
            instrumentation.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        } else null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                dismissStorageNotice()
                test(scenario)
            }
        } finally {
            monitor?.let(instrumentation::removeMonitor)
        }
    }

    private fun dismissStorageNotice() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            val notice = app.getString(R.string.file_op_permission_denied_message)
            compose.waitUntil(10_000) { compose.onAllNodesWithText(notice).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(androidx.compose.ui.test.hasText(app.getString(R.string.cancel)) and
                androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasAnyDescendant(
                    androidx.compose.ui.test.hasText(notice)
                ))).performClick()
            compose.onNodeWithText(notice).assertDoesNotExist()
        }
    }

    @Test fun progressAndCancellationFollowTheRecreatedActivity() {
        lateinit var host: MainActivity.FileTaskHost
        lateinit var progress: ArchiveProgressDialogController.ProgressUi
        var requests = 0
        withFileTaskHost { scenario ->
            scenario.onActivity {
                host = MainActivity.FileTaskHost(ViewModelProvider(it)[MainViewModel::class.java], app)
                progress = host.progress.show("测试复制", "准备中", showCancel = true)
                progress.setCancelAction {
                    requests++
                    progress.showCancelling()
                }
            }
            compose.onNodeWithText("测试复制").assertExists()
            scenario.recreate()
            dismissStorageNotice()
            scenario.onActivity {
                assertSame(it, host.activity())
                assertSame(progress, host.model.fileProgress.single())
            }
            host.progress.updateFileCopy(progress, "恢复后的进度", 2, 4)
            compose.onNodeWithText("恢复后的进度").assertExists()
            compose.onNodeWithText("取消").performClick()
            host.progress.updateFileCopy(progress, "过期的文件进度", 3, 4)
            compose.onNodeWithText("正在取消...").assertExists()
            scenario.onActivity {
                progress.requestCancel()
                assertEquals(1, requests)
                progress.dialog.dismiss()
                assertTrue(host.model.fileProgress.isEmpty())
            }
        }
        assertNull(host.activity())
    }

    @Test fun cancellingACopyConflictKeepsBothFilesAndReleasesTheJob() = withFiles { root ->
        val source = File(root, "example.srt").apply { writeText(subtitle) }
        val directory = File(root, "dest").apply { check(mkdir()) }
        val existing = File(directory, source.name).apply { writeText("existing") }
        withFileTaskHost { scenario ->
            lateinit var host: MainActivity.FileTaskHost
            scenario.onActivity {
                host = MainActivity.FileTaskHost(ViewModelProvider(it)[MainViewModel::class.java], app)
                MainFileTransferController(host).execute(FileOperation.COPY, listOf(source), directory)
            }
            compose.waitUntil(10_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasText("（example.srt）已存在"))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            scenario.onActivity { host.model.fileProgress.single().requestCancel() }
            compose.waitUntil(10_000) { compose.runOnIdle { host.model.fileCopyJob == null } }
            assertEquals(subtitle, source.readText())
            assertEquals("existing", existing.readText())
            assertEquals(listOf(existing), directory.listFiles()?.toList())
            compose.onNodeWithText("（example.srt）已存在").assertDoesNotExist()
        }
    }

    @Test fun partialDeletionDoesNotReportSuccessOrRemoveTheSurvivor() = withFiles { root ->
        val removed = File(root, "remove.srt").apply { writeText(subtitle) }
        val survivor = object : File(root, "survivor.srt") {
            override fun delete(): Boolean = false
        }.apply { writeText(subtitle) }
        var success = false
        withFileTaskHost { scenario ->
            lateinit var host: MainActivity.FileTaskHost
            scenario.onActivity {
                host = MainActivity.FileTaskHost(ViewModelProvider(it)[MainViewModel::class.java], app)
                val controller = MainFileDeletionController(host)
                controller.confirmDeleteFiles(listOf(removed, survivor)) { success = true }
                controller.deleteConfirmedSelection()
            }
            compose.waitUntil(10_000) { compose.runOnIdle { host.model.fileProgress.isEmpty() } }
            assertFalse(success)
            assertFalse(removed.exists())
            assertEquals(subtitle, survivor.readText())
        }
    }

    @Test fun quickConversionKeepsFailedSourcesAndDoesNotOverwriteTargets() = withFiles { root ->
        val good = File(root, "good.srt").apply { writeText(subtitle) }
        val blocked = File(root, "blocked.srt").apply { writeText(subtitle) }
        val existing = File(root, "blocked.vtt").apply { writeText("existing") }
        withFileTaskHost { scenario ->
            lateinit var conversion: MainSubtitleConversionController
            var completed = 0
            scenario.onActivity {
                conversion = MainSubtitleConversionController(it, it.lifecycleScope, {}) { completed++ }
                conversion.show(listOf(good, blocked), 2)
            }
            compose.waitUntil(10_000) { conversion.subtitleConversionDialog != null }
            scenario.onActivity {
                val id = conversion.subtitleConversionDialog!!.id
                val formats = SubtitleFormatConverter.supportedTargetFormats
                val options = SubtitleConversionOptions()
                assertFalse(conversion.convertSelectedSubtitles(id, formats.indexOf(SubtitleFormat.SRT), false, options))
                assertFalse(conversion.convertSelectedSubtitles(id + 1, 0, false, options))
                assertTrue(conversion.convertSelectedSubtitles(id, formats.indexOf(SubtitleFormat.VTT), false, options))
            }
            compose.waitUntil(10_000) { conversion.subtitleConversionResult != null }
            assertEquals(1, completed)
            assertTrue(conversion.subtitleConversionResult!!.message.contains(blocked.name))
            assertTrue(File(root, "good.vtt").readText().contains("First"))
            assertFalse(good.exists())
            assertEquals("existing", existing.readText())
            assertEquals(subtitle, blocked.readText())
        }
    }

    @Test fun fileSessionReadsSubtitlesAndCopiesMediaToAnIndependentCacheFile() = withFiles { root ->
        val files = EditorFileSessionController(app, app.dependencies.subtitleRepository)
        val source = File(root, "captions.srt").apply { writeText(subtitle) }
        val audio = File(root, "测试.MP3").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        runBlocking {
            val opened = files.prepareOpen(Uri.fromFile(source)) as EditorFileSessionController.Opened.Subtitle
            assertEquals(subtitle.trim(), opened.content.trim())
            val media = files.prepareOpen(Uri.fromFile(audio)) as EditorFileSessionController.Opened.Media
            try {
                assertTrue(media.inspectMp3)
                assertEquals(EditorMediaType.AUDIO, media.type)
                assertNotEquals(audio, media.file)
                assertArrayEquals(audio.readBytes(), media.file.readBytes())
            } finally {
                media.file.delete()
            }
            val missing = File(root, "missing-${System.nanoTime()}.mp3")
            val failed = runCatching { files.prepareOpen(Uri.fromFile(missing)) }
            assertTrue(failed.isFailure)
            assertFalse(media.file.parentFile!!.listFiles().orEmpty().any { it.name.endsWith(missing.name) })
        }
    }

    private fun withEditor(test: (ActivityScenario<EditorActivity>) -> Unit) {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            try {
                test(scenario)
            } finally {
                // Finish directly so teardown never needs to launch the test APK's helper activity.
                scenario.onActivity { it.finish() }
                compose.waitUntil(5_000) { scenario.state == Lifecycle.State.DESTROYED }
            }
        }
    }

    private fun chooseFileOption(name: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(name, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(name, substring = true).performClick()
    }

    @Test fun autoOpenVideoAffectsBothSubtitleEntryPointsOnly() = withFiles { root ->
        val settings = SettingsManager.getInstance(app)
        val initial = settings.editorGeneral
        val captions = File(root, "clip.srt").apply { writeText(subtitle) }
        val video = File(root, "clip.mp4").apply { createNewFile() }
        val opened = LinkedBlockingQueue<Triple<File, EditorMediaType, File?>>()
        try {
            settings.editorGeneral = initial.copy(autoOpenVideo = false)
            withEditor { scenario ->
                lateinit var controller: MediaOpenController
                scenario.onActivity { host ->
                    controller = MediaOpenController(host) { file, type, paired -> opened.add(Triple(file, type, paired)) }
                    controller.open(captions)
                }
                assertEquals(Triple(captions, EditorMediaType.SUBTITLE_ONLY, null), opened.poll(5, TimeUnit.SECONDS))
                scenario.onActivity { it.documents.openUri(Uri.fromFile(captions)) }
                compose.waitUntil(10_000) {
                    var loaded = false
                    scenario.onActivity {
                        val model = ViewModelProvider(it)[EditorViewModel::class.java]
                        loaded = model.documentUri == Uri.fromFile(captions).toString() && !it.documents.opening
                        if (loaded) assertEquals(EditorMediaType.SUBTITLE_ONLY, model.mediaType)
                    }
                    loaded
                }
                scenario.onActivity { controller.open(video) }
                assertEquals(Triple(video, EditorMediaType.VIDEO, captions), opened.poll(5, TimeUnit.SECONDS))
                settings.editorGeneral = initial.copy(autoOpenVideo = true)
                scenario.onActivity { controller.open(captions) }
                assertEquals(Triple(video, EditorMediaType.VIDEO, captions), opened.poll(5, TimeUnit.SECONDS))
            }
        } finally {
            settings.editorGeneral = initial
        }
    }

    @Test fun matchingFilesKeepTheExplicitSelectionInBothDirections() = withFiles { root ->
        val captions = File(root, "episode.srt").apply { writeText(subtitle) }
        val other = File(root, "episode.vtt").apply { createNewFile() }
        val opened = LinkedBlockingQueue<Triple<File, EditorMediaType, File?>>()
        withEditor { scenario ->
            lateinit var controller: MediaOpenController
            scenario.onActivity { host ->
                controller = MediaOpenController(host) { file, type, sidecar ->
                    opened.add(Triple(file, type, sidecar))
                }
            }
            fun open(file: File) = scenario.onActivity { controller.open(file) }

            open(captions)
            assertEquals(Triple(captions, EditorMediaType.SUBTITLE_ONLY, null), opened.poll(5, TimeUnit.SECONDS))
            val audio = File(root, "episode.MP3").apply { createNewFile() }
            open(captions)
            assertEquals(Triple(audio, EditorMediaType.AUDIO, captions), opened.poll(5, TimeUnit.SECONDS))
            val video = File(root, "episode.mp4").apply { createNewFile() }
            open(captions)
            chooseFileOption("取消")
            assertTrue(opened.isEmpty())
            open(captions)
            chooseFileOption(video.name)
            assertEquals(Triple(video, EditorMediaType.VIDEO, captions), opened.poll(5, TimeUnit.SECONDS))
            open(audio)
            chooseFileOption(other.name)
            assertEquals(Triple(audio, EditorMediaType.AUDIO, other), opened.poll(5, TimeUnit.SECONDS))
        }
    }

    @Test fun localSubtitleKeepsItsSaveUriWithAutomaticAudioOrSelectedVideo() = withFiles { root ->
        val captions = File(root, "song.srt").apply { writeText(subtitle) }
        val audio = File(root, "song.wav")
        val video = File(root, "song.mp4")
        fun generate(file: File, source: String, codec: String) {
            val result = FFmpegKit.executeWithArguments(arrayOf(
                "-f", "lavfi", "-i", source, "-t", "6", "-c", codec, file.path
            ))
            assertTrue(result.getAllLogsAsString().takeLast(1000), ReturnCode.isSuccess(result.getReturnCode()))
        }
        fun ActivityScenario<EditorActivity>.open(file: File) = onActivity { activity ->
            activity.documents.openUri(Uri.fromFile(file))
        }
        fun ActivityScenario<EditorActivity>.checkDocument(file: File, media: File, type: EditorMediaType) {
            compose.waitUntil(15_000) {
                var ready = false
                onActivity { activity ->
                    val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                    ready = model.documentUri == Uri.fromFile(file).toString() &&
                        model.subtitleEntries.size == 4 && model.mediaType == type &&
                        model.currentFile == media && activity.editorField<EditorPlaybackController>("playbackController").controlsEnabled
                }
                ready
            }
        }
        generate(audio, "sine=frequency=440", "pcm_s16le")
        withEditor { scenario ->
            scenario.open(captions)
            scenario.checkDocument(captions, audio, EditorMediaType.AUDIO)
            val replacement = File(root, "translation.srt").apply { writeText(subtitle) }
            File(root, "translation.mp4").createNewFile()
            scenario.open(replacement)
            scenario.checkDocument(replacement, audio, EditorMediaType.AUDIO)
        }
        generate(video, "color=size=64x64:rate=10", "mpeg4")
        withEditor { scenario ->
            scenario.open(captions)
            chooseFileOption(video.name)
            scenario.checkDocument(captions, video, EditorMediaType.VIDEO)
        }
    }

    @Test fun openingAnUnrelatedLargeDocumentInstallsNewRowsWithoutCarryingOverSelection() {
        val source = buildString {
            repeat(1_000) { index ->
                append("${index + 1}\n00:00:00,000 --> 00:00:01,000\nrow $index\n\n")
            }
        }
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val adapter = activity.findViewById<RecyclerView>(R.id.rvSubtitles).adapter as SubtitleAdapter
                activity.parseTestSubtitle(source, "first.srt")
                assertEquals(1_000, adapter.itemCount)
                val firstId = adapter.currentList.first().stableId
                adapter.toggleSelection(0)
                activity.parseTestSubtitle(source.replace("row ", "second "), "second.srt")
                assertEquals(1_000, adapter.itemCount)
                assertEquals("second 999", adapter.currentList.last().text)
                assertNotEquals(firstId, adapter.currentList.first().stableId)
                assertTrue(adapter.getSelectedPositions().isEmpty())
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                assertTrue(model.historySelectionSnapshot.isEmpty())
                assertNull(model.peekUndo())
            }
        }
    }

    @Test fun coordinatePreviewRestoresTheOverlayWithoutCommittingTheDocument() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.parseTestSubtitle(subtitle, "test.srt")
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val surfaces = activity.editorField<EditorMediaViews>("mediaViews")
                @Suppress("UNCHECKED_CAST")
                fun <T> field(name: String) = EditorActivity::class.java.getDeclaredField(name)
                    .apply { isAccessible = true }.get(activity) as T
                val original = model.subtitleEntries.map { it.copy() }
                val initial = SubtitleCoordinate(45f, 76f)
                val returned = mutableListOf<SubtitleCoordinate>()
                val picker = EditorCoordinatePickerController(
                    surfaces.viewport, model, field("playbackController"), field("subtitlePreviewController"),
                    fullscreen = { null }, finishWaveformEdits = {}, scheduleSubtitlePreview = {},
                    showShortToast = { fail(it) },
                    returnToAlignment = { positions, coordinate, enabled, alignment ->
                        assertEquals(setOf(0), positions)
                        assertTrue(enabled)
                        assertEquals(2, alignment)
                        returned += coordinate
                    }
                )
                val previousType = model.mediaType
                try {
                    model.mediaType = EditorMediaType.VIDEO
                    val playback = field<EditorPlaybackController>("playbackController")
                    val originalControls = playback.videoControlsVisible
                    val viewport = surfaces.viewport
                    viewport.layout(0, 0, 640, 360)
                    val initialCount = viewport.childCount
                    for (button in listOf(1, 2)) {
                        picker.begin(setOf(0), 2, initial, true)
                        assertTrue(picker.active)
                        assertNotNull(picker.previewEntries())
                        picker.finishCoordinatePicker(confirm = button == 2)
                        assertEquals(initialCount, viewport.childCount)
                        assertFalse(picker.active)
                        assertEquals(originalControls, playback.videoControlsVisible)
                        assertNull(picker.previewEntries())
                        assertEquals(original, model.subtitleEntries)
                    }
                    assertEquals(listOf(initial, initial), returned)
                } finally {
                    picker.close()
                    model.mediaType = previousType
                }
            }
        }
    }

    @Test fun partialMergeAndFormattingKeepHistoryAndUnmergedIds() {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { it.parseTestSubtitle(subtitle, "test.srt") }
            compose.waitForIdle()
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[EditorViewModel::class.java]
                val ids = model.subtitleEntries.map { it.stableId }
                val adapter = activity.findViewById<RecyclerView>(R.id.rvSubtitles).adapter as SubtitleAdapter
                // Use the row interaction path so the selection itself is recorded in history.
                adapter.toggleSelection(0)
                adapter.toggleSelection(3)
                assertEquals(setOf(ids.first(), ids.last()), model.historySelectionSnapshot)
                val groups = EditorMergeController.groups(model.subtitleEntries, 10)
                val accepted = EditorMergeController.preview(groups).take(1)
                activity.rows.applyMergedPreview(groups, accepted)
                assertEquals(ids.drop(2), model.subtitleEntries.drop(1).map { it.stableId })
                assertEquals(setOf(ids.last()), model.historySelectionSnapshot)
                val mergedId = model.subtitleEntries.first().stableId
                val bold = SubtitleFormattingTagOps.Kind.BOLD
                activity.edits.removeFormattingTags(setOf(0), bold)
                assertEquals("First；Second", model.subtitleEntries.first().text)
                activity.edits.undo()
                assertEquals("<b>First</b>；Second", model.subtitleEntries.first().text)
                activity.edits.undo()
                assertEquals(ids, model.subtitleEntries.map { it.stableId })
                assertEquals(setOf(ids.first(), ids.last()), model.historySelectionSnapshot)
                activity.edits.redo()
                activity.edits.redo()
                assertEquals(mergedId, model.subtitleEntries.first().stableId)
                assertEquals(setOf(ids.last()), model.historySelectionSnapshot)
                assertEquals("First；Second", model.subtitleEntries.first().text)
            }
        }
    }
}
