package com.subtitleedit.util.realtime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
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
        val config = SileroVadModelConfig(model = "silero_vad.onnx", threshold = 0.3f, minSilenceDuration = 0.5f)
        val vad = Vad(context.assets, VadModelConfig(sileroVadModelConfig = config))
        val stream = RealtimeSpeechStream(vad)
        val stopping = AtomicBoolean()
        val finals = mutableListOf<Long>()
        val previews = mutableSetOf<String>()
        val firstFinal = CompletableDeferred<Unit>()
        try {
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
                // Queue an endpoint during cold start. Measure preview revisions only
                // after the model has opened, then stop during active speech.
                feed(audio + FloatArray(16000), realtime = false)
                firstFinal.await()
                feed(audio.copyOf(72000), realtime = true)
                assertTrue(vad.isSpeechDetected())
                stopping.set(true)
                stream.finish()
            }
            assertTrue(previews.size >= 2)
            assertEquals(2, finals.size)
            assertTrue(finals.last() > finals.first())
        } finally {
            vad.release()
        }
    }
}
