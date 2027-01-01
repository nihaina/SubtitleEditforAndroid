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
            assertTrue(model.require16kHz)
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
    fun senseVoiceLanguageEmbeddingsMatchTheOfficialCheckpoint() {
        for ((label, id) in mapOf("中文" to 3, "英语" to 4, "粤语" to 7, "日语" to 11, "韩语" to 12, "自动检测" to 0)) {
            assertEquals(id, senseVoiceLanguageId(label))
        }
    }

    @Test fun controlFramesDoNotDelayLiveTextOrSwallowWordsWhenAMarkerIsMissing() {
        val vocab = SpeechVocabulary(listOf("<unk>", "<|zh|>", "字", "！", "▁hello"))
        val decoded = vocab.decode(intArrayOf(
            1, 0, 1, 1, 2, 1, 2, 4, 2, 3, 8, 1, 1, 9, 1, 4, 10, 2
        ), frameMs = 60, promptFrames = 4)
        assertEquals("字！ hello", decoded.text)
        assertArrayEquals(floatArrayOf(0f, 0.24f, 0.36f), decoded.timestamps, 0.0001f)
        assertArrayEquals(floatArrayOf(0.12f, 0.06f, 0.12f), decoded.durations, 0.0001f)
    }

    @Test fun haasByteFallbackFormsWholeUnicodeCharactersWithTheirOriginalSpan() {
        val vocab = SpeechVocabulary(listOf("<unk>", "<0xE6>", "<0x97>", "<0xA5>", "語"))
        val result = vocab.decode(intArrayOf(1, 2, 1, 2, 3, 1, 3, 3, 1, 4, 6, 1), 80)
        assertArrayEquals(arrayOf("日", "語"), result.tokens)
        assertArrayEquals(floatArrayOf(0.16f, 0.48f), result.timestamps, 0.0001f)
        assertArrayEquals(floatArrayOf(0.16f, 0.08f), result.durations, 0.0001f)
    }

    @Test fun hotwordSegmentationCanBacktrackAndSkipsUnknownWords() {
        val vocab = SpeechVocabulary(listOf("<unk>", "▁a", "▁ab", "bc", "▁c"))
        assertArrayEquals(intArrayOf(1, 3, -1, 4, -1), vocab.hotwords(listOf("abc", "abz", "c")))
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
        val dynamic = Qwen3AsrBudget.fromCacheLength(null)
        val exact = FloatArray(30 * Qwen3AsrBudget.SAMPLE_RATE)
        assertSame(exact, qwenInferenceAudio(exact, dynamic))
        assertThrows(IllegalStateException::class.java) { qwenInferenceAudio(exact.copyOf(exact.size + 1), dynamic) }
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
