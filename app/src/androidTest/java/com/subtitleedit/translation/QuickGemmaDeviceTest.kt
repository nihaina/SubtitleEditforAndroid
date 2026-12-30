package com.subtitleedit.translation

import android.app.Application
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.subtitleedit.EditorActivity
import com.subtitleedit.PageTranslationSettingsActivity
import com.subtitleedit.PageTranslationSettingsViewModel
import com.subtitleedit.localllm.GemmaDefaults
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.player.PlayerEngine
import com.subtitleedit.player.PlayerMpvView
import com.subtitleedit.player.PlayerVolumeSnapshot
import com.subtitleedit.player.SystemMediaVolume
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.realtime.GemmaCaptionTranslator
import java.io.File
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in on the .ci app with -e quickGemma CPU or NPU and cache/quick/models/llm populated. */
@RunWith(AndroidJUnit4::class)
class QuickGemmaDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application
    private val root get() = File(app.cacheDir, "quick")
    private lateinit var engine: GemmaCaptionEngine

    private suspend fun loaded(): Boolean {
        val option = if (engine == GemmaCaptionEngine.CPU) ModelDownloader.LLM_MODELS.first()
            else GemmaNpuModels.entries.first {
                it.soc == GemmaNpuModels.deviceSoc() && it.option.id.contains("e2b")
            }.option
        val path = File(root, "models/llm/" + option.fileName).absolutePath
        return LocalLlmEngine.loadedBackend(app, path, GemmaDefaults.CONTEXT_SIZE, false,
            useNpu = engine == GemmaCaptionEngine.NPU) == engine.name
    }

    private fun checkModel(block: suspend (PageTranslationOptions) -> Unit) = runBlocking<Unit> {
        val arg = InstrumentationRegistry.getArguments().getString("quickGemma")
        assumeTrue(app.packageName.endsWith(".ci") && arg != null)
        engine = GemmaCaptionEngine.valueOf(checkNotNull(arg))
        val settings = SettingsManager.getInstance(app)
        val oldSettings = settings.getPageTranslationOptions()
        val directory = ModelDirectoryManager.softwareDirectory()
        try {
            ModelDirectoryManager.setSoftwareDirectory(root)
            val vm = PageTranslationSettingsViewModel(app)
            vm.selectEngine(engine)
            vm.selectSource(PageTranslationLanguage.ENGLISH)
            vm.selectTarget(PageTranslationLanguage.CHINESE)
            val options = settings.getPageTranslationOptions()
            assertEquals(engine, options.engine)
            assertEquals(engine.id, settings.exportSettingsSnapshot()["page_translation_engine"])
            assertFalse(loaded())
            block(options)
        } finally {
            QuickTranslationDeployment.shared.release()
            LocalLlmEngine.unload()
            settings.setPageTranslationOptions(oldSettings)
            ModelDirectoryManager.setSoftwareDirectory(directory)
        }
    }

    private suspend fun translate(options: PageTranslationOptions) {
        OnlinePageTranslation.openPreview(app, options, Locale.ENGLISH).use { session ->
            var name = ""
            val result = DirectoryNamePreviewer().preview(
                listOf(DirectoryTranslationEntry("/sample", "A walk in the park.txt", false)), session.plan, session,
            ) { _, translated -> name = translated }
            assertNull(result.issue)
            assertTrue(name, name.endsWith(".txt") && name.any { it in '一'..'龥' })
            assertTrue(loaded())
            Log.i("QuickGemmaTest", "$engine translated $name")
        }
    }

    private suspend fun awaitRelease() = withTimeout(15_000) {
        while (loaded()) delay(100)
    }

    @Test fun idleTimeoutAfterLastRequest() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("quickIdle") == "true")
        assumeTrue(app.packageName.endsWith(".ci"))
        ActivityScenario.launch(PageTranslationSettingsActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            checkModel { options ->
                translate(options)
                delay(12_000)
                translate(options)
                val start = SystemClock.elapsedRealtime()
                delay(173_000)
                assertTrue("Earlier timer unloaded the model", loaded())
                awaitRelease()
                val elapsed = SystemClock.elapsedRealtime() - start
                File(root, "idle-ms.txt").writeText(elapsed.toString())
                Log.i("QuickGemmaTest", "idle release after $elapsed ms")
                assertTrue("Elapsed $elapsed ms", elapsed in 179_900..185_000)
            }
        }
    }

    @Test fun previewAndEditorReleaseLeaveExplicitLoadsAlone() = checkModel { options ->
        translate(options)
        ActivityScenario.launch(EditorActivity::class.java).use {
            awaitRelease()
            OnlinePageTranslation.openPreview(app, options, Locale.ENGLISH).use { session ->
                val input = "Please open the window. " + SystemClock.elapsedRealtime()
                val result = TextDocumentPreviewer().preview(input, session.plan, session) { _, index -> index }
                assertNull(result.issue)
                assertTrue(result.text, result.text.any { it in '一'..'龥' })
                assertTrue(loaded())
            }
            // A normal realtime load of the exact same model must survive quick release.
            GemmaCaptionTranslator(app).prepare(engine)
            QuickTranslationDeployment.shared.release()
            LocalLlmEngine.unloadTemporary()
            assertTrue(loaded())
        }
    }

    @Test fun audioAndVideoReleaseOnlyOnPlay() = checkModel { options ->
        lateinit var player: PlayerEngine
        instrumentation.runOnMainSync { player = PlayerEngine(PlayerMpvView(app), app.resources) {} }
        try {
            for (video in listOf(false, true)) {
                val id = if (video) 2L else 1L
                val file = File(root, if (video) "sample.mp4" else "sample.wav")
                val args = mutableListOf("-y", "-f", "lavfi", "-i", "anullsrc=r=16000:cl=mono")
                if (video) args += listOf("-f", "lavfi", "-i", "color=s=320x180:r=10:d=5", "-c:v", "mpeg4", "-c:a", "aac")
                args += listOf("-t", "5", file.path)
                val generated = FFmpegKit.executeWithArguments(args.toTypedArray())
                assertTrue(generated.getAllLogsAsString().takeLast(800), ReturnCode.isSuccess(generated.getReturnCode()))
                translate(options)
                player.start(root, root, file, autoplay = false, loadId = id, muted = true, audioOnly = !video,
                    volume = PlayerVolumeSnapshot(50, 100, false, SystemMediaVolume(5, 0, 10)), pauseAtZeroVolume = false)
                withTimeout(15_000) {
                    while (!player.state.value.let { it.loadId == id && it.ready }) delay(50)
                }
                assertTrue(loaded())
                player.play()
                withTimeout(10_000) { while (!player.state.value.playing) delay(50) }
                awaitRelease()
                player.pause()
                withTimeout(10_000) { while (player.state.value.playing) delay(50) }
            }
        } finally {
            instrumentation.runOnMainSync { player.release() }
        }
    }
}
