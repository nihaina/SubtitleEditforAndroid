package com.subtitleedit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arthenica.ffmpegkit.FFmpegKit
import com.subtitleedit.editor.EditorWaveformController
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.repository.DefaultMediaRepository
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.settings.ExtractAudioFormat
import com.subtitleedit.util.settings.WaveformSettings
import com.subtitleedit.view.WaveformTimelineView
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorWaveformSessionTest {
    @Test fun rapidReplacementOnlyPublishesTheLastMediaAndCleansStagedChunks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "wave-switch-" + System.nanoTime()).apply { check(mkdir()) }
        val repository = DefaultMediaRepository(root)
        val scope = MainScope()
        val tone = File(root, "tone.wav")
        val silent = File(root, "silent.wav")
        val settings = SettingsManager.getInstance(context)
        val original = settings.editorWaveform
        try {
            fun generate(file: File, source: String) {
                val result = FFmpegKit.executeWithArguments(arrayOf(
                    "-f", "lavfi", "-i", source, "-c:a", "pcm_s16le", file.path
                ))
                assertTrue(result.getOutput(), result.getReturnCode()?.isValueSuccess() == true)
            }
            generate(tone, "sine=frequency=440:sample_rate=16000:duration=240")
            generate(silent, "anullsrc=r=16000:cl=mono:d=2")
            val key = repository.getCacheKey(silent)
            withContext(Dispatchers.Main) {
                val view = WaveformTimelineView(context).apply { layout(0, 0, 1080, 440) }
                val controller = EditorWaveformController(
                    context, view, scope, true, root, repository, { 0L }, { false }, {},
                    onTimestampInserted = { _, _ -> }, onCollapsed = {}, showMessage = {}
                )
                suspend fun awaitIdle() = withTimeout(15_000) {
                    while (scope.coroutineContext.job.children.any()) delay(10)
                }
                try {
                    settings.editorWaveform = WaveformSettings(audioFormat = ExtractAudioFormat.M4A)
                    controller.bind()
                    repeat(5) {
                        controller.load(tone, 240_000, emptyList())
                        delay(5)
                        controller.toggleDisplayMode()
                        delay(5)
                        controller.toggleDisplayMode()
                    }
                    controller.load(silent, 2000, emptyList())
                    awaitIdle()
                    assertTrue(view.hasWaveformChunk(0))
                    assertFalse(view.hasWaveformChunk(1))
                    assertNull(controller.getAudioCacheKey(tone))
                    assertEquals(key, controller.getAudioCacheKey(silent))
                    val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(frame))
                    // A tone would occupy the rows above the center line.
                    assertEquals(frame.getPixel(120, 70), frame.getPixel(120, 175))
                    frame.recycle()

                    controller.toggleExpanded()
                    controller.load(tone, 240_000, listOf(SubtitleEntry(1, 60_000, 62_000, "cue")))
                    awaitIdle()
                    assertFalse(view.hasWaveformChunk(0))
                    view.scrollToTime(60_000)
                    view.setSelectedIndices(setOf(0))
                    settings.editorWaveform = WaveformSettings(autoGenerate = false)
                    controller.refreshSettings()
                    assertEquals(setOf(0), view.getSelectedIndices())
                    var leftEdge = -1L
                    view.onWaveformTap = { position, _ -> leftEdge = position }
                    view.performWaveformTap(0f)
                    assertEquals(60_000L, leftEdge)
                    controller.expand()
                    assertTrue(controller.cacheButton?.enabled == true)
                    assertFalse(view.hasWaveformChunk(2))
                    controller.generateCache()
                    awaitIdle()
                    assertTrue(view.hasWaveformChunk(7))
                    assertEquals(setOf(0), view.getSelectedIndices())
                    controller.showNoAudioTrack(240_000, emptyList())
                    assertFalse(view.hasWaveformChunk(7))
                    assertFalse(requireNotNull(controller.cacheButton).enabled)
                } finally {
                    controller.release()
                }
            }
            assertEquals(setOf(tone.name, silent.name), root.list()?.toSet())
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            settings.editorWaveform = original
            repository.release()
            root.deleteRecursively()
        }
    }
}
