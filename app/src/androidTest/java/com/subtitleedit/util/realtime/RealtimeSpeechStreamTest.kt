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
        val finals = mutableListOf<Long>()
        val previews = mutableSetOf<String>()
        val firstFinal = CompletableDeferred<Unit>()
        coroutineScope {
            launch(Dispatchers.Default) {
                stream.recognize(context, model, { "中文" }, stopping::get, onReady = {
                    Log.i("RealtimeReplay", "${model.label} ready")
                }) { text, segment, _ ->
                    assertTrue(text.isNotBlank())
                    if (segment == null) {
                        previews += text
                    } else {
                        finals += segment.start
                        firstFinal.complete(Unit)
                    }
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
            val length = RealtimeSpeechBuffer.SEGMENT_SAMPLES
            feed(audio.copyOf(length), realtime = false)
            firstFinal.await()
            feed(audio.copyOfRange(length / 3, length), realtime = true)
            stopping.set(true)
            stream.finish()
        }
        assertTrue(previews.size >= 2)
        assertEquals(listOf(0L, RealtimeSpeechBuffer.SEGMENT_SAMPLES.toLong()), finals)
    }
}
