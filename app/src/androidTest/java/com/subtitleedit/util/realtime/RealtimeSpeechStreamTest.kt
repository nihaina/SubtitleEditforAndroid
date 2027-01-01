package com.subtitleedit.util.realtime

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.Pcm16WavReader
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.AsrReleases
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional cache/realtime fixture contains the complete SenseVoice INT8 release directory, zh.wav and comma.wav. */
@RunWith(AndroidJUnit4::class)
class RealtimeSpeechStreamTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun englishPreviewsAdvanceAcrossBlocks() = checkPreviewGrowth("comma.wav", "英语")

    @Test fun chinesePreviewsAdvanceAcrossBlocks() = checkPreviewGrowth("zh.wav", "中文")

    private fun checkPreviewGrowth(name: String, language: String) {
        val root = File(context.cacheDir, "realtime")
        assumeTrue(context.packageName.endsWith(".ci") && File(root, name).isFile)
        val settings = SettingsManager.getInstance(context)
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val original = realtimeModel.paths(settings)
        try {
            settings.setSenseVoiceModelPath(File(root, "${AsrReleases.sv.name}/model.int8.onnx").path, cpu)
            settings.setSenseVoiceTokensPath(File(root, "${AsrReleases.sv.name}/tokens.txt").path, cpu)
            val audio = Pcm16WavReader(File(root, name)).use { it.readRange(0, it.totalSamples.toInt()) }
            val stream = RealtimeSpeechStream()
            val ready = CompletableDeferred<Unit>()
            val updates = mutableListOf<Long>()
            var lastLength = 0
            var committed = 0L
            runBlocking {
                withTimeout(40_000) {
                    launch(Dispatchers.Default) {
                        stream.recognize(context, { language }, { false }, { ready.complete(Unit) }) { text, span, _ ->
                            if (span != null) {
                                assertEquals(committed, span.start)
                                committed += span.sampleCount
                                lastLength = 0
                            } else {
                                val length = text.trimEnd { it in "。！？.!?．｡؟" }.length
                                assertTrue("Preview retracted at $length from $lastLength", length >= lastLength)
                                if (length > lastLength) {
                                    updates += SystemClock.elapsedRealtime()
                                    Log.i("RealtimeReplay", "$name preview chars=$length")
                                }
                                lastLength = length
                            }
                        }
                    }
                    ready.await()
                    for (offset in audio.indices step 512) {
                        stream.accept(audio.copyOfRange(offset, minOf(offset + 512, audio.size)))
                        delay(32)
                    }
                    stream.finish()
                }
            }
            assertEquals(audio.size.toLong(), committed)
            assertTrue("Too few previews for $name", updates.size > 3)
            val gaps = updates.zipWithNext { a, b -> b - a }
            File(root, "$name-refresh.txt").writeText("updates=${updates.size} gapsMs=$gaps")
        } finally {
            settings.setSenseVoiceModelPath(original.encoder, cpu)
            settings.setSenseVoiceTokensPath(original.tokens, cpu)
        }
    }

    @Test fun languageChangeFlushesOnlyTheOldWindowBeforeReopeningTheSession() {
        val root = File(context.cacheDir, "realtime")
        assumeTrue(context.packageName.endsWith(".ci") && File(root, "comma.wav").isFile)
        val settings = SettingsManager.getInstance(context)
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val original = AsrModelChoice.SENSEVOICE.paths(settings)
        val length = RealtimeSpeechBuffer.SEGMENT_SAMPLES
        try {
            settings.setSenseVoiceModelPath(File(root, "${AsrReleases.sv.name}/model.int8.onnx").path, cpu)
            settings.setSenseVoiceTokensPath(File(root, "${AsrReleases.sv.name}/tokens.txt").path, cpu)
            val stream = RealtimeSpeechStream()
            var selected = "中文"
            val finals = mutableListOf<Pair<String, RealtimeSpeechSpan>>()
            runBlocking {
                withTimeout(30_000) {
                    for (name in listOf("zh.wav", "comma.wav")) {
                        stream.accept(Pcm16WavReader(File(root, name)).use { it.readRange(0, length) })
                    }
                    stream.finish()
                    stream.recognize(context, { selected }, { false }, {}) { _, span, lang ->
                        if (span != null) finals += lang to span
                        selected = "英语"
                    }
                }
            }
            assertEquals(listOf("中文" to RealtimeSpeechSpan(0, length),
                "英语" to RealtimeSpeechSpan(length.toLong(), length)), finals)
        } finally {
            settings.setSenseVoiceModelPath(original.encoder, cpu)
            settings.setSenseVoiceTokensPath(original.tokens, cpu)
        }
    }

    @Test fun senseVoicePreviewsThenFinalizesSpeechAndFlushesOnStop() {
        val path = InstrumentationRegistry.getArguments().getString("realtimeFixture")
        assumeNotNull(path)
        assumeTrue(context.packageName.endsWith(".ci"))
        val root = File(checkNotNull(path))
        val settings = SettingsManager.getInstance(context)
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val previousSense = AsrModelChoice.SENSEVOICE.paths(settings)
        val provider = settings.getSenseVoiceProvider()
        try {
            settings.setSenseVoiceProvider(SettingsManager.SENSEVOICE_PROVIDER_NPU)
            settings.setSenseVoiceModelPath(File(root, "${AsrReleases.sv.name}/model.int8.onnx").path, cpu)
            settings.setSenseVoiceTokensPath(File(root, "${AsrReleases.sv.name}/tokens.txt").path, cpu)
            val audio = Pcm16WavReader(File(root, "zh.wav")).use {
                check(it.sampleRate == 16000)
                it.readRange(0, it.totalSamples.toInt())
            }
            runBlocking { withTimeout(60_000) { replay(audio) } }
        } finally {
            settings.setSenseVoiceModelPath(previousSense.encoder, cpu)
            settings.setSenseVoiceTokensPath(previousSense.tokens, cpu)
            settings.setSenseVoiceProvider(provider)
        }
    }

    private suspend fun replay(audio: FloatArray) {
        val stream = RealtimeSpeechStream()
        val stopping = AtomicBoolean()
        val finals = mutableListOf<RealtimeSpeechSpan>()
        val previews = mutableListOf<String>()
        val firstResult = CompletableDeferred<Unit>()
        val twoPreviews = CompletableDeferred<Unit>()
        val length = RealtimeSpeechBuffer.SEGMENT_SAMPLES
        val tail = length * 9 / 10
        coroutineScope {
            launch(Dispatchers.Default) {
                stream.recognize(context, { "中文" }, stopping::get, onReady = {
                    Log.i("RealtimeReplay", "${realtimeModel.label} ready")
                }) { text, segment, _ ->
                    assertTrue(text.isNotBlank())
                    if (segment == null) {
                        previews += text
                        if (previews.size == 2) twoPreviews.complete(Unit)
                    } else {
                        finals += segment
                    }
                    firstResult.complete(Unit)
                    Log.i("RealtimeReplay", "${realtimeModel.label} ${segment?.start ?: "draft"} $text")
                }
            }
            val frame = RealtimeSpeechBuffer.WINDOW_SIZE
            suspend fun feed(input: FloatArray, realtime: Boolean) {
                for (offset in input.indices step frame) {
                    stream.accept(input.copyOfRange(offset, minOf(offset + frame, input.size)))
                    if (realtime) delay(32)
                }
            }
            // Queue a complete window during cold start, then stop mid-window.
            feed(audio.copyOf(length), realtime = false)
            firstResult.await()
            // Let a slow CPU finish its second draft before stop cancels pending previews.
            val continuation = if (audio.size >= length + tail) {
                audio.copyOfRange(length, length + tail)
            } else audio.copyOfRange(length - tail, length)
            feed(continuation, realtime = true)
            withTimeout(10_000) { twoPreviews.await() }
            stopping.set(true)
            stream.finish()
        }
        assertTrue("${realtimeModel.label} previews=$previews", previews.size >= 2)
        assertEquals(0L, finals.first().start)
        finals.zipWithNext().forEach { (a, b) -> assertEquals(a.start + a.sampleCount, b.start) }
        assertEquals((length + tail).toLong(), finals.last().start + finals.last().sampleCount)
    }

    /** 12 s English fixture beginning at 97 s in the continuous FLEURS test replay. */
    @Test fun commaCutKeepsWordsFromThePreviousTickAndDoesNotRepeatTheTail() {
        val root = File(context.cacheDir, "realtime")
        val file = File(root, "comma.wav")
        assumeTrue(context.packageName.endsWith(".ci") && file.isFile)
        val settings = SettingsManager.getInstance(context)
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val original = AsrModelChoice.SENSEVOICE.paths(settings)
        try {
            settings.setSenseVoiceModelPath(File(root, "${AsrReleases.sv.name}/model.int8.onnx").path, cpu)
            settings.setSenseVoiceTokensPath(File(root, "${AsrReleases.sv.name}/tokens.txt").path, cpu)
            val audio = Pcm16WavReader(file).use { it.readRange(0, it.totalSamples.toInt()) }
            val stream = RealtimeSpeechStream()
            val lines = mutableListOf<String>()
            var end = 0L
            runBlocking {
                withTimeout(30_000) {
                    stream.accept(audio)
                    stream.finish()
                    stream.recognize(context, { "英语" }, { false }, {}) { text, span, _ ->
                        Log.i("RealtimeReplay", "comma ${span?.start ?: "draft"} $text")
                        if (span != null) {
                            assertEquals(end, span.start)
                            end += span.sampleCount
                            lines += text
                        }
                    }
                }
            }
            assertEquals(audio.size.toLong(), end)
            val result = lines.joinToString(" ").lowercase()
            assertEquals(result, 1, Regex("but not other big cats in behavior").findAll(result).count())
            assertEquals(result, 1, Regex("their prey").findAll(result).count())
        } finally {
            settings.setSenseVoiceModelPath(original.encoder, cpu)
            settings.setSenseVoiceTokensPath(original.tokens, cpu)
        }
    }
}
