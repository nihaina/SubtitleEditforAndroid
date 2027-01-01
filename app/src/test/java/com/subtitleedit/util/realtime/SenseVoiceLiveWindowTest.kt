package com.subtitleedit.util.realtime

import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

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
        val window = SenseVoiceLiveWindow({ pcm, _ ->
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
    @Test fun onlyTheNormalTicksRunEvenWhenTheNextWindowLosesWords() = runTest {
        val calls = mutableListOf<Pair<Long, Long>>()
        val finals = mutableListOf<Pair<String, RealtimeSpeechSpan>>()
        val window = SenseVoiceLiveWindow({ pcm, _ ->
            calls += pcm.start to pcm.end
            when {
                pcm.end < sample(8000) -> text(800 to "Yes")
                pcm.end == sample(8000) -> comma
                pcm.end == sample(10000) -> text(5620 to "But", 5980 to " not", 6260 to " other",
                    6520 to " cats", 7190 to " and", 7560 to " more")
                else -> missing
            }
        }, { value, span -> if (span != null) finals += value to span })
        repeat(6) { window.accept(audio(it * 2000)) }
        window.finish()
        assertEquals(listOf(2000, 4000, 6000, 8000, 10000, 12000).map(::sample), calls.map { it.second })
        assertEquals(listOf(0, 0, 0, 0, 5500, 5500).map(::sample), calls.map { it.first })
        assertEquals("Yes, But not other cats and more", finals.single().first)
        assertEquals(RealtimeSpeechSpan(0, sample(12000).toInt()), finals.single().second)
    }

    @Test fun onePreviousTailCannotConfirmItselfOrOverwriteDifferentText() {
        val overlap = SenseVoiceOverlap(comma.findCut(audio(0, 8000))!!, sample(8000), comma.tokens)
        assertSame(missing.tokens, overlap.repair(missing.tokens, sample(8200), null))
        val conflict = text(5600 to "But", 6150 to " new", 6600 to " ideas", 7200 to " and")
        assertSame(missing.tokens, overlap.repair(missing.tokens, sample(8200), conflict.tokens))
    }

    @Test fun commaCutRestoresWordsWhoseDistantSubwordsWereJoined() {
        val first = text(5520 to ",", 5640 to " but", 5820 to " not", 5940 to " other",
            6300 to " big", 6480 to " cat", 6660 to "s", 6840 to " and", 7020 to " behavior")
        val overlap = SenseVoiceOverlap(SpeechCut(sample(5520), 1, CutReason.COMMA), sample(8000), first.tokens)
        val second = text(5640 to "But", 5820 to " not", 6000 to " other", 6300 to " big",
            6480 to " cat", 6600 to "s", 6780 to " in", 7020 to " behavior", 7620 to " and")
        val last = text(5640 to "But", 6000 to " other", 6660 to "s", 6780 to " in", 7620 to " and")
        val fixed = overlap.repair(last.tokens, sample(12000), second.tokens)
        assertEquals("But not other big cats in behavior and", fixed.captionText())
        assertTrue(fixed.zipWithNext().all { (a, b) -> a.sample <= b.sample })
        assertSame(last.tokens, overlap.repair(last.tokens, sample(12000), null))
        assertSame(second.tokens, overlap.repair(second.tokens, sample(12000), second.tokens))
    }

    @Test fun commaCutDoesNotOverwriteNewWordsBasedOnLengthOrOnePreviousHypothesis() {
        val cut = SpeechCut(sample(5500), 2, CutReason.COMMA)
        val overlap = SenseVoiceOverlap(cut, sample(8000), comma.tokens)
        val third = text(5600 to "But", 6280 to " other", 6640 to "s", 7180 to " and", 7550 to " more")
        val alternate = text(5600 to "But", 5970 to " some", 6280 to " other",
            6510 to " cat", 6640 to "s", 7180 to " and", 7550 to " more")
        assertSame(third.tokens, overlap.repair(third.tokens, sample(12000), alternate.tokens))
        val different = text(5600 to "But", 6280 to " friend", 6640 to "s", 7180 to " and", 7550 to " more")
        assertSame(different.tokens, overlap.repair(different.tokens, sample(12000), comma.tokens.drop(2)))
        val noAnchor = text(5600 to "But", 6280 to " other", 6640 to "s")
        assertSame(noAnchor.tokens, overlap.repair(noAnchor.tokens, sample(12000), comma.tokens.drop(2)))
    }

    @Test fun previewsNeverRetractOrToggleBetweenAlternativesAndFinalAlwaysWins() = runTest {
        val drafts = mutableListOf<String>()
        val finals = mutableListOf<String>()
        var read = ""
        val window = SenseVoiceLiveWindow({ _, _ -> SenseVoiceText(read) }) { value, span ->
            if (span == null) drafts += value else finals += value
        }
        val sequence = listOf("宇宙。", "宇宙。", "宇宙", "宇", "宇宙中的", "宇宙中得",
            "宇宙中的", "一段错误的内容", "宇宙中的一切")
        sequence.forEachIndexed { i, value ->
            read = value
            window.preview(audio(0, 400 + i * 150)) { false }
        }
        read = "宇宙中的一切都由物质构成"
        window.preview(audio(0, 1800)) { true }
        read = "宇宙万物。"
        window.accept(audio(0))
        window.finish()
        assertEquals(listOf("宇宙。", "宇宙中的", "宇宙中的一切"), drafts)
        assertEquals(listOf("宇宙万物。"), finals)
    }

    @Test fun earlierCorrectionsNeedAgreementBeforeResumingGrowth() = runTest {
        val values = mutableListOf<String>()
        var value = ""
        val window = SenseVoiceLiveWindow({ _, _ -> SenseVoiceText(value) }) { s, _ -> values += s }
        listOf("Their", "There are", "There are two", "There are two cats").forEachIndexed { i, s ->
            value = s
            window.preview(audio(0, 400 + i * 200)) { false }
        }
        assertEquals(listOf("Their", "There are two", "There are two cats"), values)
    }

    @Test fun changingPrefixCannotSuppressGrowthPastEightHundredMsOfAudio() = runTest {
        val shown = mutableListOf<String>()
        var value = ""
        val window = SenseVoiceLiveWindow({ _, _ -> SenseVoiceText(value) }) { s, _ -> shown += s }
        suspend fun read(ms: Int, hypothesis: String) {
            value = hypothesis
            window.preview(audio(0, ms)) { false }
        }
        read(400, "今天")
        read(600, "今天。") // Punctuation alone does not reset the growth deadline.
        read(800, "昨天是")
        read(1199, "明天是个")
        assertEquals(listOf("今天", "今天。"), shown)
        read(1200, "后天是晴天")
        read(1600, "今天是晴天啊")
        read(2400, "今")
        read(2600, "后天是晴天")
        assertEquals(listOf("今天", "今天。", "后天是晴天"), shown)
    }

    @Test fun alignedGrowthProtectsWordsAlreadyReadButFinalUsesTheOriginalDecode() = runTest {
        val drafts = mutableListOf<String>()
        val finals = mutableListOf<String>()
        var result = text(100 to "We", 300 to " like", 500 to " cat")
        val window = SenseVoiceLiveWindow({ _, _ -> result }) { s, span ->
            if (span == null) drafts += s else finals += s
        }
        window.preview(audio(0, 600)) { false }
        result = text(310 to "Like", 510 to " cats", 710 to " and", 880 to " dogs")
        window.preview(audio(0, 1000)) { false }
        assertEquals(listOf("We like cat", "We like cats and dogs"), drafts)
        result = text(80 to "I", 310 to " like", 510 to " cats", 710 to " and", 880 to " dogs")
        window.accept(audio(0))
        window.finish()
        assertEquals(listOf("I like cats and dogs"), finals)
    }

    @Test fun alignOnlyAtTheSameMomentAndKeepWordsBeforeAPause() {
        val before = text(100 to "in", 300 to " modern", 580 to " times")
        val continuation = text(320 to "Modern", 1600 to " the", 1800 to " next")
        val aligned = checkNotNull(alignPreviewTail(before.tokens, continuation.tokens))
        assertEquals("in modern times the next", aligned.captionText())
        assertTrue(aligned.zipWithNext().all { (a, b) -> a.sample <= b.sample })
        val repeated = text(1200 to "Modern", 1600 to " art")
        assertNull(alignPreviewTail(before.tokens, repeated.tokens))
    }

    @Test fun finishingOneSentenceResetsTheHoldForTheNextPreview() = runTest {
        val shown = mutableListOf<String>()
        var result = text(200 to "The", 510 to " first", 710 to " sentence", 1050 to ".")
        val window = SenseVoiceLiveWindow({ _, _ -> result }) { value, _ -> shown += value }
        window.preview(audio(0, 1200)) { false }
        result = text(200 to "The", 510 to " first", 710 to " sentence", 1050 to ".", 1460 to " Then")
        window.accept(audio(0))
        assertTrue(window.hasRetainedAudio)
        assertEquals("Then", shown.last())
        result = text(1460 to "Then", 2100 to " go")
        window.preview(audio(2000, 200)) { false }
        assertEquals("Then go", shown.last())
        window.finish()
        assertFalse(window.hasRetainedAudio)
    }

    @Test fun newSpeechAfterAPauseCanContinueEvenIfTheOldSentenceDisappears() = runTest {
        val shown = mutableListOf<String>()
        var result = text(100 to "Come", 400 to " here", 580 to ".")
        val window = SenseVoiceLiveWindow({ _, _ -> result }) { value, _ -> shown += value }
        window.preview(audio(0, 600)) { false }
        result = text(410 to "There")
        window.preview(audio(0, 1400)) { false }
        result = text(1470 to "Now", 1750 to " go")
        window.preview(audio(0, 1900)) { false }
        window.preview(audio(0, 1980)) { false }
        assertEquals(listOf("Come here.", "Come here. Now go"), shown)
    }

    @Test fun newlyAppendedPauseCanTriggerTranslationWithoutPunctuationFlicker() = runTest {
        val values = mutableListOf<String>()
        var value = ""
        val window = SenseVoiceLiveWindow({ _, _ -> SenseVoiceText(value) }) { s, _ -> values += s }
        listOf("明天", "明天。", "明天", "明天！", "明天。", "明天见！").forEachIndexed { i, s ->
            value = s
            window.preview(audio(0, 400 + i * 200)) { false }
        }
        assertEquals(listOf("明天", "明天。", "明天见！"), values)
    }

    @Test fun forcedCutsKeepAllPcmAndNeverMoveTheTickSchedule() = runTest {
        val spans = mutableListOf<RealtimeSpeechSpan>()
        val inputs = mutableListOf<RealtimeSpeechSegment>()
        val window = SenseVoiceLiveWindow({ pcm, _ ->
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
