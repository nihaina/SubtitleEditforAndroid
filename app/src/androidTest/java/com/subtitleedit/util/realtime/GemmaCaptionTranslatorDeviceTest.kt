package com.subtitleedit.util.realtime

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.RealtimeSubtitleActivity
import com.subtitleedit.localllm.GemmaDefaults
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.Pcm16WavReader
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.AsrReleases
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional fixture in the isolated CI app's cache/realtime/models/llm folder. */
@RunWith(AndroidJUnit4::class)
class GemmaCaptionTranslatorDeviceTest {
    @Test fun localTurnsUseSelectedBackendWithoutChangingChatSettings() = runBlocking<Unit> {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val requested = InstrumentationRegistry.getArguments().getString("realtimeGemma")
        assumeTrue(app.packageName.endsWith(".ci") && requested != null)
        val engine = GemmaCaptionEngine.valueOf(checkNotNull(requested))
        val settings = SettingsManager.getInstance(app)
        val directory = ModelDirectoryManager.softwareDirectory()
        val originalContext = settings.getLlmContextSize()
        val temperature = settings.getLlmTemperature()
        val provider = settings.isLlmNpuEnabled()
        try {
            ModelDirectoryManager.setSoftwareDirectory(File(app.cacheDir, "realtime"))
            settings.setLlmContextSize(1536)
            settings.setLlmTemperature(0.25f)
            settings.setLlmNpuEnabled(engine != GemmaCaptionEngine.NPU)
            val previous = GemmaCaptionTranslator(app)
            val previousService = CoroutineScope(Job())
            previousService.captionTranslationScope({ engine }, previous::unloadRealtime)
            val local = GemmaCaptionTranslator(app)
            val service = CoroutineScope(Job())
            val translation = service.captionTranslationScope({ engine }, local::unloadRealtime)
            assertNull(local.issue(engine))
            val options = CaptionTranslationRequest(PageTranslationLanguage.ENGLISH,
                PageTranslationLanguage.CHINESE, engine)
            val start = SystemClock.elapsedRealtime()
            val model = withTimeout(60_000) { previous.prepare(engine) }
            suspend fun backend() = LocalLlmEngine.loadedBackend(
                app, model.path, GemmaDefaults.CONTEXT_SIZE, preferGpu = false, useNpu = model.npu)
            assertEquals(engine.name, backend())
            Log.i("CaptionTest", "$engine loadMs=${SystemClock.elapsedRealtime() - start}")
            // A stale stop must not evict a newer session, even with identical weights and backend.
            local.prepare(engine)
            previousService.cancel()
            LocalLlmEngine.unloadTemporary()
            assertEquals(engine.name, backend())
            for (sample in listOf("The weather is nice today.", "Please open the window.")) {
                val t = SystemClock.elapsedRealtime()
                var last = ""
                val result = withTimeout(30_000) { local.translate(sample, options) { last = it } }
                Log.i("CaptionTest", "$engine translateMs=${SystemClock.elapsedRealtime() - t} $result")
                assertEquals(result, last)
                assertTrue(result.any { it in '\u4e00'..'\u9fff' })
            }
            if (InstrumentationRegistry.getArguments().getString("captionReplay") == "true") {
                // Keep the playback simulation foregrounded on devices that freeze background apps.
                ActivityScenario.launch(RealtimeSubtitleActivity::class.java).use {
                    withTimeout(45_000) { replay(app, local, engine) }
                }
            }
            assertEquals(1536, settings.getLlmContextSize())
            assertEquals(0.25f, settings.getLlmTemperature(), 0.001f)

            translation.cancel()
            // The service stays active while the user decides whether to save.
            LocalLlmEngine.unloadTemporary()
            assertEquals(engine.name, backend())
            Log.i("CaptionTest", "$engine still loaded after translation stopped")
            val stop = SystemClock.elapsedRealtime()
            service.cancel()
            withTimeout(5_000) { while (backend().isNotEmpty()) delay(20) }
            Log.i("CaptionTest", "$engine unloaded after service stop in ${SystemClock.elapsedRealtime() - stop} ms")
        } finally {
            LocalLlmEngine.unload()
            ModelDirectoryManager.setSoftwareDirectory(directory)
            settings.setLlmNpuEnabled(provider)
            settings.setLlmContextSize(originalContext)
            settings.setLlmTemperature(temperature)
        }
    }

    private suspend fun replay(app: Context, gemma: GemmaCaptionTranslator, engine: GemmaCaptionEngine) {
        val root = File(app.cacheDir, "realtime")
        val settings = SettingsManager.getInstance(app)
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val original = AsrModelChoice.SENSEVOICE.paths(settings)
        val audio = Pcm16WavReader(File(root, "zh.wav")).use {
            check(it.sampleRate == 16000)
            it.readRange(0, it.totalSamples.toInt())
        }
        try {
            settings.setSenseVoiceModelPath(File(root, "${AsrReleases.sv.name}/model.int8.onnx").path, cpu)
            settings.setSenseVoiceTokensPath(File(root, "${AsrReleases.sv.name}/tokens.txt").path, cpu)
            withContext(Dispatchers.Main) {
                val stream = RealtimeSpeechStream()
                val options = CaptionTranslationRequest(PageTranslationLanguage.CHINESE,
                    PageTranslationLanguage.ENGLISH, engine)
                val settled = mutableMapOf<Int, RealtimeCaption>()
                val inputs = mutableListOf<String>()
                val starts = mutableListOf<Long>()
                val hypotheses = mutableSetOf<String>()
                val finals = mutableListOf<String>()
                var previews = 0
                val pipeline = RealtimeCaptionTranslation(
                    scope = this,
                    translate = { text, selection, partial ->
                        starts += SystemClock.elapsedRealtime()
                        inputs += text
                        gemma.translate(text, selection, partial)
                    },
                    publish = { i, line ->
                        if (!line.pending && !line.translated.isNullOrBlank()) {
                            settled[i] = line
                            Log.i("CaptionTest", "$engine #$i ${line.original} => ${line.translated}")
                        }
                    },
                    report = { error("Unexpected translation failure: $it") },
                )
                coroutineScope {
                    launch(Dispatchers.Default) {
                        stream.recognize(app, { "中文" }, { false }, {}) { text, final, _ ->
                            withContext(Dispatchers.Main) {
                                if (final == null) previews++ else if (text.isNotBlank()) finals += text
                                hypotheses += text
                                pipeline.accept(text, final != null, options)
                            }
                        }
                    }
                    // One continuous utterance can now remain a single row past the first 8 s cut.
                    // Replay twice to exercise translation across a real row transition.
                    repeat(2) {
                        for (offset in audio.indices step 512) {
                            stream.accept(audio.copyOfRange(offset, minOf(offset + 512, audio.size)))
                            delay(32)
                        }
                    }
                    stream.finish()
                }
                pipeline.finish()
                Log.i("CaptionTest", "$engine previews=$previews finals=${finals.size} translations=${settled.size}")
                assertTrue(previews > 2)
                val intervals = starts.zipWithNext { previous, next -> next - previous }
                val timing = "$engine calls=" + inputs.size + " intervalsMs=" + intervals +
                    " previews=" + previews + " finals=" + finals.size + " translations=" + settled.size
                File(root, engine.name + "-timing.txt").writeText(timing)
                Log.i("CaptionTest", timing)
                assertTrue(intervals.toString(), intervals.all { it >= 1000L })
                assertTrue(inputs.all { it.isNotBlank() && it in hypotheses })
                assertTrue(finals.all { it in inputs })
                assertTrue(timing, finals.size >= 2)
                assertEquals(timing, finals.indices.toSet(), settled.keys)
                settled.forEach { (i, caption) -> assertEquals(finals[i], caption.original) }
            }
        } finally {
            settings.setSenseVoiceModelPath(original.encoder, cpu)
            settings.setSenseVoiceTokensPath(original.tokens, cpu)
        }
    }
}
