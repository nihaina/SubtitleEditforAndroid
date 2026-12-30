package com.subtitleedit

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import com.subtitleedit.localllm.GemmaDefaults
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.localllm.LocalLlmInput
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Opt-in, foreground, fixed-workload GPU comparison. Supply -e gemmaBenchmark FILE.litertlm
 * (already in the .ci app cache), -e modes plain,service,plain and -e rounds 3.
 * "plain" and "service" are the app's GPU paths without and with adaptive MTP.
 * "npu" uses a matching Qualcomm AOT model and "cpu" uses the standard model.
 * "off", "on" and "adaptive" call the engine directly for comparison.
 * The direct runs use Gallery's message options with this APK's LiteRT-LM dependency.
 */
@OptIn(ExperimentalApi::class)
@RunWith(AndroidJUnit4::class)
class GemmaGpuBenchmarkTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val args = InstrumentationRegistry.getArguments()
    private val temperature get() = args.getString("temperature")?.toFloat() ?: GemmaDefaults.TEMPERATURE
    private val tokens get() = args.getString("tokens")?.toInt() ?: GemmaDefaults.CONTEXT_SIZE
    private val topK get() = args.getString("topK")?.toInt() ?: GemmaDefaults.TOP_K
    private val rounds get() = args.getString("rounds")?.toInt() ?: 3

    @Test fun compare() = runBlocking<Unit> {
        val name = args.getString("gemmaBenchmark")
        assumeTrue(app.packageName.endsWith(".ci") && name != null)
        require(name != null && name == File(name).name && name.endsWith(".litertlm"))
        val file = File(app.cacheDir, name)
        check(file.isFile)
        ActivityScenario.launch(LlmSettingsActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val path = file.absolutePath
            for (mode in args.getString("modes", "service").split(",")) {
                report("start mode=$mode ctx=$tokens temp=$temperature")
                if (mode in listOf("service", "plain", "npu", "cpu")) benchmarkService(path, mode) else benchmarkDirect(path, mode)
            }
        }
    }

    private fun report(text: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("gemma", text) })
    }

    private suspend fun benchmarkService(path: String, mode: String) {
        val mtp = mode == "service"
        val npu = mode == "npu"
        val gpu = mtp || mode == "plain"
        try {
            val load = withTimeout(240_000) { LocalLlmEngine.load(app, path, tokens, gpu, mtp, useNpu = npu) }
            val expected = when {
                npu -> "NPU"
                mtp -> "GPU + MTP"
                gpu -> "GPU"
                else -> "CPU"
            }
            assertEquals(load.error, expected, load.backend)
            if (npu) {
                assertEquals("NPU", LocalLlmEngine.loadedBackend(app, path, tokens, false, useNpu = true))
                assertEquals("", LocalLlmEngine.loadedBackend(app, path, tokens, false))
            }
            report("backend=${load.backend} pss=${load.memoryBytes} topK=$topK")
            workload { name, prompt ->
                val timing = Timing()
                val result = withTimeout(120_000) {
                    LocalLlmEngine.generate(
                        context = app, modelPath = path, preferGpu = gpu, useNpu = npu, contextSize = tokens,
                        thinkingBudget = tokens / 4, temperature = temperature, topP = GemmaDefaults.TOP_P,
                        repetitionPenalty = 1f, thinkingEnabled = false, conversation = emptyList(),
                        conversationId = name, inputs = listOf(LocalLlmInput.Text(prompt)),
                        onDelta = timing::accept, onReasoningDelta = timing::accept, isCancelled = { false },
                        enableMtp = mtp, topK = topK,
                    )
                }
                check(timing.output.toString() == result.text)
                if (npu) {
                    check(result.text.isNotBlank())
                    report("output $name=${result.text.take(240)}")
                }
                report(timing.summary(mode, name, result.outputTokens, result.generationMs) + " nativeFirst=${result.firstTokenMs}")
            }
        } finally {
            LocalLlmEngine.unload()
        }
    }

    private suspend fun benchmarkDirect(path: String, mode: String) {
        val support = ModelInfo.from(path).use { it is ModelInfo.Llm && it.hasSpeculativeDecodingSupport() }
        report("metadataMtp=$support")
        val engine = Engine(EngineConfig(
            modelPath = path, backend = Backend.GPU(), visionBackend = Backend.GPU(),
            audioBackend = Backend.CPU(), maxNumTokens = tokens,
            cacheDir = File(app.cacheDir, "litertlm").apply { mkdirs() }.absolutePath,
            speculativeDecodingConfig = SpeculativeDecodingConfig(
                when (mode) {
                    "off" -> SpeculativeDecodingMode.OFF
                    "on" -> SpeculativeDecodingMode.ON
                    "adaptive" -> SpeculativeDecodingMode.ADAPTIVE
                    else -> error("Unknown benchmark mode: $mode")
                }
            ),
        ))
        try {
            // MTP batches multiple decoded tokens in one callback. Count native tokens in every mode.
            ExperimentalFlags.enableBenchmark = true
            engine.initialize()
        } finally {
            ExperimentalFlags.enableBenchmark = false
        }
        engine.use {
            workload { name, prompt ->
                val timing = Timing()
                val config = ConversationConfig(
                    samplerConfig = SamplerConfig(topK, GemmaDefaults.TOP_P.toDouble(), temperature.toDouble())
                )
                engine.createConversation(config).use { conversation ->
                    val done = CountDownLatch(1)
                    var failure: Throwable? = null
                    var metrics: Map<String, Double>? = null
                    val start = SystemClock.elapsedRealtime()
                    conversation.sendMessageStream(
                        Contents.of(Content.Text(prompt)),
                        object : MessageCallback {
                            override fun onMessage(message: Message) {
                                timing.accept(message.toString())
                                message.executorStats?.let { metrics = it.metrics }
                            }

                            override fun onDone() { done.countDown() }

                            override fun onError(throwable: Throwable) {
                                failure = throwable
                                done.countDown()
                            }
                        },
                        extraContext = mapOf("enable_thinking" to false),
                    )
                    check(done.await(120, TimeUnit.SECONDS))
                    val elapsed = SystemClock.elapsedRealtime() - start
                    failure?.let { throw it }
                    val benchmark = conversation.getBenchmarkInfo()
                    val count = benchmark.lastDecodeTokenCount
                    report(timing.summary(mode, name, count, elapsed) + " native=${benchmark.lastDecodeTokensPerSecond} stats=$metrics")
                }
            }
        }
    }

    private suspend fun workload(run: suspend (String, String) -> Unit) {
        run("warm", "Reply with the number 42 only.")
        repeat(rounds) { round ->
            run("sub$round", """翻译成简体中文，保留每行编号，只输出译文。
                |[1]The last train leaves at half past ten.
                |[2]How long does it take to get to the station?
                |[3]About twenty minutes, if we walk fast.
                |[4]Do you have the tickets?
                |[5]I left them in the blue bag by the window.
                |[6]I'll go back and get them.
                |[7]Don't worry, we have enough time.
                |[8]Let's meet at the south entrance.""".trimMargin())
            run("text$round", "Explain in one paragraph of about 100 words how rain forms. Use simple English. No headings.")
        }
    }

    private class Timing {
        val output = StringBuilder()
        val start = SystemClock.elapsedRealtimeNanos()
        var first = 0L
        var chunks = 0
        fun accept(delta: String) {
            if (delta.isEmpty()) return
            if (first == 0L) first = SystemClock.elapsedRealtimeNanos()
            chunks++
            output.append(delta)
        }

        fun summary(mode: String, prompt: String, tokens: Int, totalMs: Long): String {
            val end = SystemClock.elapsedRealtimeNanos()
            check(first > 0 && tokens > 0)
            return String.format(
                Locale.US,
                "mode=%s prompt=%s n=%d events=%d hash=%08x first_ms=%.1f wall_ms=%.1f send_ms=%d decode_tps=%.2f wall_tps=%.2f",
                mode, prompt, tokens, chunks, output.toString().hashCode(),
                (first - start) / 1e6, (end - start) / 1e6, totalMs,
                if (chunks > 1 && end > first) (tokens - 1) * 1e9 / (end - first) else Double.NaN,
                tokens * 1e9 / (end - start),
            )
        }
    }
}
