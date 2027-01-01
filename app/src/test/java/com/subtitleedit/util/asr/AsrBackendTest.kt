package com.subtitleedit.util.asr

import com.subtitleedit.util.Qwen3AsrBudget
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SpeechRecognizer.SubtitleSegment
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class AsrBackendTest {
    private fun backend(type: String, tokens: Boolean = true) =
        createAsrBackend(type, "自动检测", tokens, "", null, null)

    @Test
    fun modelSelectionKeepsTimingAndLengthPoliciesSeparate() {
        for (type in listOf("whisper", "legacy")) {
            assertTrue(runCatching { backend(type) }.exceptionOrNull() is IllegalArgumentException)
        }

        val senseVoice = backend(SettingsManager.ASR_MODEL_SENSEVOICE)
        assertTrue(senseVoice is SenseVoiceBackend)
        assertFalse(senseVoice.useSegmentBounds)
        assertTrue(backend(SettingsManager.ASR_MODEL_SENSEVOICE, tokens = false).useSegmentBounds)

        val haas = backend(SettingsManager.ASR_MODEL_HAAS)
        val tdt = backend(SettingsManager.ASR_MODEL_PARAKEET_TDT)
        val ctc = backend(SettingsManager.ASR_MODEL_PARAKEET_CTC_JA)
        assertTrue(haas is NemoTransducerBackend && tdt is NemoTransducerBackend)
        assertTrue(ctc is ParakeetCtcBackend)
        assertEquals(SettingsManager.HAAS_MAX_SEGMENT_SECONDS * 16000, haas.maxSamples)
        assertNull(tdt.maxSamples)
        assertNull(ctc.maxSamples)
        for (model in listOf(haas, tdt, ctc)) {
            assertTrue(model.tokenTimestamps)
            assertTrue(model.useSegmentBounds)
            assertFalse(model.require16kHz)
        }

        val nano = backend(SettingsManager.ASR_MODEL_FUNASR_NANO)
        assertTrue(nano is FunAsrNanoBackend)
        assertTrue(nano.require16kHz)
        assertEquals(30 * 16000, nano.maxSamples)
        assertFalse(nano.useSegmentBounds)
        assertTrue(backend(SettingsManager.ASR_MODEL_FUNASR_NANO, tokens = false).useSegmentBounds)

        val qwen = backend(SettingsManager.ASR_MODEL_QWEN3_ASR, tokens = false)
        assertTrue(qwen is Qwen3AsrBackend)
        assertTrue(qwen.require16kHz)
        assertTrue(qwen.useSegmentBounds)
        assertFalse(qwen.tokenTimestamps)
    }

    @Test
    fun senseVoiceKeepsCpuAndQnnRuntimeOptionsSeparate() {
        val cpu = senseVoiceConfig("model.onnx", "tokens", "粤语")
        assertEquals("cpu", cpu.provider)
        assertEquals(4, cpu.numThreads)
        assertEquals("yue", cpu.senseVoice.language)
        assertTrue(cpu.senseVoice.useInverseTextNormalization)
        assertEquals("", cpu.senseVoice.qnnConfig.contextBinary)

        val qnn = senseVoiceConfig("", "tokens", "自动检测", "model.bin")
        assertEquals("qnn", qnn.provider)
        assertEquals(1, qnn.numThreads)
        assertEquals("", qnn.senseVoice.model)
        assertEquals("auto", qnn.senseVoice.language)
        assertEquals("model.bin", qnn.senseVoice.qnnConfig.contextBinary)
        assertEquals("libQnnHtp.so", qnn.senseVoice.qnnConfig.backendLib)
        assertEquals("libQnnSystem.so", qnn.senseVoice.qnnConfig.systemLib)
        assertEquals("libmodel.so", senseVoiceConfig("libmodel.so", "tokens", "英语", "model.bin").senseVoice.model)
    }

    @Test
    fun qwenPadsShortTailsForInferenceOnlyAndRejectsOverBudgetInput() {
        val budget = Qwen3AsrBudget.fromCacheLength(256).withHotwords(2)
        val audio = floatArrayOf(1f, 2f)
        val padded = qwenInferenceAudio(audio, budget)
        assertEquals(8000, padded.size)
        assertArrayEquals(floatArrayOf(1f, 2f, 0f), padded.copyOf(3), 0f)
        assertEquals(2, audio.size)
        assertSame(padded, qwenInferenceAudio(padded, budget))
        val invalid = FloatArray(budget.maxSamples + Qwen3AsrBudget.FRAME_SHIFT)
        assertThrows(IllegalStateException::class.java) { qwenInferenceAudio(invalid, budget) }
    }

    @Test
    fun splittingDropsPaddingOnlyChunksAndClipsResultsToSpeech() {
        val input = RecognitionInput(FloatArray(56000), 500, SegmentTimeRange(1600, 3700))
        val chunks = input.split(16000).toList()
        assertEquals(listOf(1500L, 2500L, 3500L), chunks.map { it.startTimeMs })
        assertEquals(listOf(16000, 16000, 8000), chunks.map { it.audioData.size })
        assertEquals(listOf(
            SegmentTimeRange(1600, 2500), SegmentTimeRange(2500, 3500), SegmentTimeRange(3500, 3700),
        ), chunks.map { it.bounds })
        assertSame(input, input.split(56000).single())
    }

    private class TestBackend : AsrBackend("test", tokenTimestamps = false) {
        override val maxSamples = 16000
        override fun open(files: AsrModelFiles, onHotwordsPrepared: HotwordsPrepared?, initializeVad: () -> Unit) = Unit
        override fun close() = Unit
        override fun decode(input: RecognitionInput, isCancelled: () -> Boolean, retry: ((LongRange) -> String)?) =
            listOf(SubtitleSegment(input.startTimeMs, input.audioEndTimeMs, "ok"))
    }

    @Test
    fun serialProcessingReportsExactlyOneResultPerWindowIncludingEmptyWindows() {
        val events = mutableListOf<String>()
        TestBackend().processInputs(
            count = 3,
            isCancelled = { false },
            onStart = { events += "start $it" },
            readInput = { if (it == 1) null else RecognitionInput(FloatArray(24000), 0) },
            onResult = { index, segments -> events += "end $index ${segments.map { it.endTime }}" },
            retry = null,
        )
        assertEquals(listOf("start 0", "end 0 [1000, 1500]", "start 1", "end 1 []",
            "start 2", "end 2 [1000, 1500]"), events)
    }

    @Test
    fun cancellingDuringReadStopsBeforeDecodeAndResult() {
        var cancelled = false
        assertThrows(CancellationException::class.java) {
            TestBackend().processInputs(
                count = 2,
                isCancelled = { cancelled },
                onStart = {},
                readInput = {
                    cancelled = true
                    RecognitionInput(FloatArray(1600), 0)
                },
                onResult = { _, _ -> fail("Cancelled window should have no result") },
                retry = null,
            )
        }
    }
}
