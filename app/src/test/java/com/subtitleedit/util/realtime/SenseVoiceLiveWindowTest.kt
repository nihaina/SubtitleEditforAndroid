package com.subtitleedit.util.realtime

import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SenseVoiceLiveWindowTest {
    private val rate = ASR_SAMPLE_RATE
    private fun sample(ms: Int) = ms * rate.toLong() / 1000
    private fun audio(start: Int, duration: Int = 2000) =
        RealtimeSpeechSegment(sample(start), FloatArray(sample(duration).toInt()) { 1f })

    private fun text(vararg raw: Pair<Int, String>): SenseVoiceText {
        val tokens = raw.map { (ms, token) -> SpeechToken(token, sample(ms)) }
        return SenseVoiceText(tokens.captionText(), tokens)
    }

    @Test fun terminalPunctuationAndNumbersDoNotAdvanceTheWindow() {
        val segment = audio(0, 6000)
        assertNull(text(500 to "Hello", 1000 to ".").findCut(segment))
        assertNull(text(500 to "3", 700 to ".", 780 to "14", 1100 to "元").findCut(segment))
        assertNull(text(500 to "我", 5300 to "！", 5700 to "你").findCut(segment))
        assertNull(text(500 to "我", 3000 to "，", 5700 to "你").findCut(segment))
    }

    @Test fun latestConfirmedSentenceWinsEvenWhenThereIsALaterComma() {
        val result = text(100 to "甲", 1000 to "。", 2000 to "乙", 4000 to "！",
            5000 to "丙", 6000 to "，", 7100 to "丁", 7950 to "。")
        assertEquals(SpeechCut(sample(4000), 4, CutReason.SENTENCE), result.findCut(audio(0, 8000)))
    }

    @Test fun onlyRecentCommasAreUsedBeforeTheLowestEnergyFallback() {
        val frame = audio(2000, 9300)
        frame.samples.fill(0f, 0, rate)
        frame.samples.fill(0f, sample(6970).toInt(), sample(7030).toInt())
        frame.samples.fill(0f, rate * 9)
        val old = text(2100 to "长", 6000 to "，", 7500 to "句", 10500 to "子")
        assertEquals(SpeechCut(sample(9000), 3, CutReason.ENERGY), old.findCut(frame))
        val recent = text(2100 to "好", 7500 to "，", 8000 to "好", 9400 to ",", 10100 to "了")
        assertEquals(SpeechCut(sample(9400), 4, CutReason.COMMA), recent.findCut(frame))
    }

    @Test fun rawTokensUseAbsoluteSamplePositionsAndMalformedResultsRemainWhole() {
        val frame = audio(2000, 8000)
        val pieces = arrayOf("Hello", "▁world", "!")
        val result = SenseVoiceText.fromResult(frame, "Hello world!", pieces, floatArrayOf(.5f, 2f, 3f))
        assertEquals("Hello world!", result.tokens.captionText())
        assertEquals(sample(2500), result.tokens.first().sample)
        for (bad in listOf(floatArrayOf(0f), floatArrayOf(1f, Float.NaN, 3f), floatArrayOf(2f, 1f, 3f))) {
            val fallback = SenseVoiceText.fromResult(frame, "Hello world!", pieces, bad)
            assertTrue(fallback.tokens.isEmpty())
            assertEquals("Hello world!", fallback.text)
            assertEquals(frame.end, fallback.findCut(frame)?.sample)
        }
    }

    @Test fun hardCutKeepsItsPcmTailAndDoesNotResetTheTwoSecondClock() = runTest {
        val starts = mutableListOf<Long>()
        val ends = mutableListOf<Long>()
        val finals = mutableListOf<Pair<String, RealtimeSpeechSpan>>()
        val window = SenseVoiceLiveWindow(this, { pcm, _ ->
            starts += pcm.start
            ends += pcm.end
            when (pcm.end) {
                sample(2000) -> text(500 to "Hello", 1900 to ".")
                sample(4000) -> text(500 to "Hello", 1800 to " world", 2500 to ".", 3100 to "Again")
                else -> text(3100 to "Again", 5200 to " please")
            }
        }, { value, span -> if (span != null) finals += value to span })
        repeat(3) { window.accept(audio(it * 2000)) }
        window.finish()
        window.finish()
        assertEquals(listOf(0L, 0L, sample(2500)), starts)
        assertEquals(listOf(2000, 4000, 6000).map(::sample), ends)
        assertEquals(listOf("Hello world.", "Again please"), finals.map { it.first })
        assertEquals(RealtimeSpeechSpan(0, sample(2500).toInt()), finals.first().second)
        assertEquals(RealtimeSpeechSpan(sample(2500), sample(3500).toInt()), finals.last().second)
    }

    @Test fun energyCutCanRecoverMissingChineseWithoutRevivingASingleCorrection() {
        val old = text(100 to "制", 300 to "作", 800 to "指", 1200 to "示", 1400 to "剂", 2100 to "。")
        val previous = SenseVoiceOverlap(SpeechCut(sample(600), 2, CutReason.ENERGY), sample(2200), old.tokens)
        val next = text(2600 to "在", 3130 to "这")
        assertFalse(previous.needsCheck(next.tokens))
        assertEquals("指示剂。在这", previous.repair(next.tokens, sample(4000), null).captionText())
        val mistake = text(800 to "被", 1100 to "传", 1460 to "转")
        val overlap = SenseVoiceOverlap(SpeechCut(0, 0, CutReason.ENERGY), sample(2000), mistake.tokens)
        val correct = text(800 to "被", 1460 to "转")
        assertSame(correct.tokens, overlap.repair(correct.tokens, sample(3000), null))
    }

    @Test fun energyCutTrimsOneShiftedSyllableButKeepsSpokenRepetitions() {
        val old = text(4740 to "质", 5100 to "都", 5280 to "由", 5400 to "被")
        val cut = SpeechCut(sample(5180), 2, CutReason.ENERGY)
        val overlap = SenseVoiceOverlap(cut, sample(8000), old.tokens)
        val next = text(5240 to "都", 5360 to "由", 5480 to "被")
        assertEquals("由被", overlap.repair(next.tokens, sample(10000), null).captionText())
        val repeat = text(4740 to "我", 5100 to "看", 5280 to "看", 5400 to "他")
        val repeated = SenseVoiceOverlap(cut, sample(8000), repeat.tokens)
        val genuine = text(5240 to "看", 5360 to "他")
        assertSame(genuine.tokens, repeated.repair(genuine.tokens, sample(10000), null))
    }

    private val comma = text(800 to "Yes", 5500 to ",", 5600 to " but", 5970 to " not",
        6280 to " other", 6510 to " cat", 6640 to "s", 7180 to " and", 7550 to " more")
    private val missing = text(5600 to "But", 7180 to " and", 7550 to " more")
    private val probe = text(5300 to "Yes", 5500 to ",", 5620 to " but", 5980 to " not",
        6260 to " other", 6520 to " cats", 7190 to " and", 7560 to " more")

    @Test fun commaRequiresMultipleMissingWordsAndIndependentAgreement() {
        val overlap = SenseVoiceOverlap(comma.findCut(audio(0, 8000))!!, sample(8000), comma.tokens)
        assertTrue(overlap.needsCheck(missing.tokens))
        assertFalse(overlap.needsCheck(probe.tokens))
        assertSame(missing.tokens, overlap.repair(missing.tokens, sample(8200), null))
        val conflict = text(5600 to "But", 6150 to " new", 6600 to " ideas", 7200 to " and")
        assertSame(missing.tokens, overlap.repair(missing.tokens, sample(8200), conflict.tokens))
        val fixed = overlap.repair(missing.tokens, sample(8200), probe.tokens)
        assertEquals("But not other cats and more", fixed.captionText())
        assertTrue(fixed.zipWithNext().all { (a, b) -> a.sample <= b.sample })
        assertSame(fixed, overlap.repair(fixed, sample(8200), probe.tokens))
    }

    @Test fun oneProbeChecksOnlyAvailablePcmAndKeepsTheOriginalTimeline() = runTest {
        var probes = 0
        val finals = mutableListOf<Pair<String, RealtimeSpeechSpan>>()
        val window = SenseVoiceLiveWindow(this, { pcm, _ ->
            when {
                pcm.start == sample(4700) -> {
                    probes++
                    assertEquals(sample(8800), pcm.end)
                    probe
                }
                pcm.end < sample(8000) -> text(800 to "Yes")
                pcm.end == sample(8000) -> comma
                else -> missing
            }
        }, { value, span -> if (span != null) finals += value to span }, StandardTestDispatcher(testScheduler))
        repeat(6) { window.accept(audio(it * 2000)) }
        window.accept(audio(12000, 310))
        window.finish()
        window.close()
        assertEquals(1, probes)
        assertEquals("Yes, But not other cats and more", finals.single().first)
        assertEquals(RealtimeSpeechSpan(0, sample(12310).toInt()), finals.single().second)
    }

    @Test fun failedCheckCannotInvalidatePrimaryRecognition() = runTest {
        val finals = mutableListOf<String>()
        val window = SenseVoiceLiveWindow(this, { pcm, _ ->
            when {
                pcm.start == sample(4700) -> error("probe failed")
                pcm.end < sample(8000) -> SenseVoiceText("")
                pcm.end == sample(8000) -> comma
                else -> missing
            }
        }, { value, span -> if (span != null) finals += value }, StandardTestDispatcher(testScheduler))
        repeat(5) { window.accept(audio(it * 2000)) }
        window.finish()
        window.close()
        assertEquals(listOf("Yes, But and more"), finals)
    }

    @Test fun stalledCheckExpiresAndCannotPublishIntoALaterSentence() = runTest {
        val pending = mutableListOf<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pending += block
            }
        }
        val finals = mutableListOf<String>()
        val window = SenseVoiceLiveWindow(this, { pcm, _ ->
            when {
                pcm.start == sample(4700) -> probe
                pcm.end < sample(8000) -> text(1000 to "Yes")
                pcm.end == sample(8000) -> comma
                pcm.end == sample(10000) -> text(5600 to "But", 7180 to " and", 7550 to " more",
                    8000 to ".", 9100 to "Next")
                else -> text(9100 to "Next", 10200 to " sentence")
            }
        }, { value, span -> if (span != null) finals += value }, dispatcher)
        repeat(5) { window.accept(audio(it * 2000)) }
        assertEquals(250L, currentTime)
        assertEquals(listOf("Yes, But and more."), finals)
        pending.single().run()
        window.accept(audio(10000))
        window.finish()
        window.close()
        assertEquals(listOf("Yes, But and more.", "Next sentence"), finals)
    }

    @Test fun forcedCutsKeepAllPcmAndNeverMoveTheTickSchedule() = runTest {
        val spans = mutableListOf<RealtimeSpeechSpan>()
        val inputs = mutableListOf<RealtimeSpeechSegment>()
        val window = SenseVoiceLiveWindow(this, { pcm, _ ->
            inputs += pcm
            val tokens = (pcm.start until pcm.end step rate.toLong()).map { SpeechToken("字", it) }
            SenseVoiceText(tokens.captionText(), tokens)
        }, { _, span -> if (span != null) spans += span })
        repeat(16) { tick ->
            val block = audio(tick * 2000)
            block.samples.indices.forEach { i -> block.samples[i] = (block.start + i).toFloat() }
            window.accept(block)
        }
        window.finish()
        assertEquals(16, inputs.size)
        inputs.forEachIndexed { tick, pcm ->
            assertEquals(sample((tick + 1) * 2000), pcm.end)
            assertTrue(pcm.samples.size <= rate * 8)
            assertTrue(pcm.samples.indices.all { pcm.samples[it] == (pcm.start + it).toFloat() })
        }
        assertEquals(0L, spans.first().start)
        assertEquals(rate * 32, spans.sumOf { it.sampleCount })
        assertTrue(spans.zipWithNext().all { (a, b) -> a.start + a.sampleCount == b.start })
    }
}
