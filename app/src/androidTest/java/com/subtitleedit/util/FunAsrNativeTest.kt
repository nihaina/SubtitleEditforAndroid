package com.subtitleedit.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in offline test. Supply the fixture directory via -e funAsrFixture <path>. */
@RunWith(AndroidJUnit4::class)
class FunAsrNativeTest {
    @Test
    fun comparePinnedGraphAndKotlinIncludingRecoveryAndCancellation() {
        val path = InstrumentationRegistry.getArguments().getString("funAsrFixture")
        assumeNotNull(path)
        val root = File(checkNotNull(path))
        val model = File(root, "model")
        check(FunAsrNanoModel.isComplete(model))
        val samples = listOf("far_2", "lyrics", "vietnamese").map { name ->
            Pcm16WavReader(File(root, "$name.wav")).use { wav ->
                check(wav.sampleRate == 16000)
                wav.readRange(0, wav.totalSamples.toInt())
            }
        } + listOf(FloatArray(32_000), FloatArray(320), FloatArray(0))
        val words = (1..90).joinToString(", ") { "语音识别$it" }
        fun collect(mode: FunAsrMode): List<Pair<FunAsrNanoRecognizer.Result, List<List<Int>>>> {
            val asr = FunAsrNanoRecognizer(model, 4, "auto", words, mode)
            asr.use {
                assertTrue(asr.hotwordUsage.limited && asr.hotwordUsage.tokens > 200)
                val engine = asr.nativeEngine
                if (mode == FunAsrMode.FULL) {
                    checkNotNull(engine)
                    assertTrue(engine.patched && engine.prepareSecondLane())
                    val trace = FunAsrTrace()
                    var checks = 0
                    // Enter the native alignment loop, cancel, then reuse this lane.
                    var aligning = false
                    val error = runCatching {
                        asr.recognizeLane(0, samples.first(), true, { aligning = true; "好" }, { throw it },
                            { aligning && ++checks == 3 }, trace)
                    }.exceptionOrNull()
                    assertTrue(error is CancellationException)
                    assertTrue(trace.generated.isNotEmpty())
                    val fbank = FunAsrNanoFeatures.extract(samples.first())
                    val features = FloatArray(fbank.size * 560)
                    fbank.forEachIndexed { index, row -> row.copyInto(features, index * 560) }
                    engine.withSegment(0, features, FunAsrCancellation { false }) { segment ->
                        val ids = LongArray((fbank.size + 7) / 8 + 1)
                        val cancelled = runCatching {
                            FunAsrNative.generate(segment, ids, 0, FunAsrCancellation { true }, null)
                        }.exceptionOrNull()
                        assertTrue(cancelled is CancellationException)
                    }
                }
                val results = samples.mapIndexed { i, audio ->
                    val trace = FunAsrTrace()
                    val output = asr.recognizeLane(
                        if (engine != null) i % 2 else 0, audio, true, { initial ->
                            if (i == 0) {
                                // Force both the numeric recovery and the padded retry code paths.
                                FunAsrNanoRecovery.recoverText("重复".repeat(15), retry = {
                                    asr.recognize(audio, alignTokens = false).text + " 123"
                                }, onFailure = { throw it })
                            } else initial
                        }, { throw it }, { false }, trace,
                    )
                    output to trace.generated.map { it.toList() }
                }
                assertTrue(results.first().second.size > 1)
                if (engine != null) assertTrue(engine.reusing(0) && engine.reusing(1))
                return results
            }
        }
        val reference = collect(FunAsrMode.KOTLIN)
        assertEquals(reference, collect(FunAsrMode.FULL))
    }
}
