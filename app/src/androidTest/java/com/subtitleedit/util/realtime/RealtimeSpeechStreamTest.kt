package com.subtitleedit.util.realtime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.Pcm16WavReader
import com.subtitleedit.util.SettingsManager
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

/** Optional fixture directory contains model/, sense-ja/{model.int8.onnx,tokens.txt} and zh.wav. */
@RunWith(AndroidJUnit4::class)
class RealtimeSpeechStreamTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun languageChangeFlushesOnlyTheOldWindowBeforeReopeningTheSession() {
        val root = File(context.cacheDir, "realtime")
        assumeTrue(context.packageName.endsWith(".ci") && File(root, "comma.wav").isFile)
        val settings = SettingsManager.getInstance(context)
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val original = AsrModelChoice.SENSEVOICE.paths(settings)
        val length = RealtimeSpeechBuffer.SEGMENT_SAMPLES
        try {
            settings.setSenseVoiceModelPath(File(root, "sense-ja/model.int8.onnx").path, cpu)
            settings.setSenseVoiceTokensPath(File(root, "sense-ja/tokens.txt").path, cpu)
            val stream = RealtimeSpeechStream()
            var selected = "中文"
            val finals = mutableListOf<Pair<String, RealtimeSpeechSpan>>()
            runBlocking {
                withTimeout(30_000) {
                    for (name in listOf("zh.wav", "comma.wav")) {
                        stream.accept(Pcm16WavReader(File(root, name)).use { it.readRange(0, length) })
                    }
                    stream.finish()
                    stream.recognize(context, AsrModelChoice.SENSEVOICE, { selected }, { false }, {}) { _, span, lang ->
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

    @Test fun bothCpuModelsPreviewThenFinalizeSpeechAndFlushOnStop() {
        val path = InstrumentationRegistry.getArguments().getString("realtimeFixture")
        assumeNotNull(path)
        assumeTrue(context.packageName.endsWith(".ci"))
        val root = File(checkNotNull(path))
        val settings = SettingsManager.getInstance(context)
        val cpu = SettingsManager.SENSEVOICE_PROVIDER_CPU
        val previousSense = AsrModelChoice.SENSEVOICE.paths(settings)
        val previousFun = settings.getFunAsrNanoModelPath()
        val provider = settings.getSenseVoiceProvider()
        val npu = settings.isFunAsrNpuEnabled()
        try {
            settings.setSenseVoiceProvider(SettingsManager.SENSEVOICE_PROVIDER_NPU)
            settings.setFunAsrNpuEnabled(true)
            settings.setSenseVoiceModelPath(File(root, "sense-ja/model.int8.onnx").path, cpu)
            settings.setSenseVoiceTokensPath(File(root, "sense-ja/tokens.txt").path, cpu)
            settings.setFunAsrNanoModelPath(File(root, "model").path)
            val audio = Pcm16WavReader(File(root, "zh.wav")).use {
                check(it.sampleRate == 16000)
                it.readRange(0, it.totalSamples.toInt())
            }
            for (model in realtimeModels) {
                runBlocking { withTimeout(60_000) { replay(model, audio) } }
            }
        } finally {
            settings.setSenseVoiceModelPath(previousSense.encoder, cpu)
            settings.setSenseVoiceTokensPath(previousSense.tokens, cpu)
            settings.setFunAsrNanoModelPath(previousFun)
            settings.setSenseVoiceProvider(provider)
            settings.setFunAsrNpuEnabled(npu)
        }
    }

    private suspend fun replay(model: AsrModelChoice, audio: FloatArray) {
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
                stream.recognize(context, model, { "中文" }, stopping::get, onReady = {
                    Log.i("RealtimeReplay", "${model.label} ready")
                }) { text, segment, _ ->
                    assertTrue(text.isNotBlank())
                    if (segment == null) {
                        previews += text
                        if (previews.size == 2) twoPreviews.complete(Unit)
                    } else {
                        finals += segment
                    }
                    firstResult.complete(Unit)
                    Log.i("RealtimeReplay", "${model.label} ${segment?.start ?: "draft"} $text")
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
            // Two distinct audio snapshots may legitimately produce the same text.
            val continuation = if (audio.size >= length + tail) {
                audio.copyOfRange(length, length + tail)
            } else audio.copyOfRange(length - tail, length)
            feed(continuation, realtime = true)
            withTimeout(10_000) { twoPreviews.await() }
            stopping.set(true)
            stream.finish()
        }
        assertTrue("${model.label} previews=$previews", previews.size >= 2)
        assertEquals(0L, finals.first().start)
        finals.zipWithNext().forEach { (a, b) -> assertEquals(a.start + a.sampleCount, b.start) }
        assertEquals((length + tail).toLong(), finals.last().start + finals.last().sampleCount)
        if (model == AsrModelChoice.FUNASR) assertEquals(listOf(0L, length.toLong()), finals.map { it.start })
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
            settings.setSenseVoiceModelPath(File(root, "sense-ja/model.int8.onnx").path, cpu)
            settings.setSenseVoiceTokensPath(File(root, "sense-ja/tokens.txt").path, cpu)
            val audio = Pcm16WavReader(file).use { it.readRange(0, it.totalSamples.toInt()) }
            val stream = RealtimeSpeechStream()
            val lines = mutableListOf<String>()
            var end = 0L
            runBlocking {
                withTimeout(30_000) {
                    stream.accept(audio)
                    stream.finish()
                    stream.recognize(context, AsrModelChoice.SENSEVOICE, { "英语" }, { false }, {}) { text, span, _ ->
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
