package com.subtitleedit.util.realtime

import com.subtitleedit.util.asr.ASR_SAMPLE_RATE
import kotlin.math.roundToInt

internal data class SpeechToken(val text: String, val sample: Long)

internal fun List<SpeechToken>.captionText(): String =
    joinToString("") { it.text }.trim().takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()

internal enum class CutReason { SENTENCE, COMMA, ENERGY }

internal data class SpeechCut(val sample: Long, val tokenCount: Int, val reason: CutReason)

internal data class SenseVoiceText(val text: String, val tokens: List<SpeechToken> = emptyList()) {
    /** Only called on the 2 s sample clock. A cut moves the left edge, never the clock. */
    fun findCut(audio: RealtimeSpeechSegment): SpeechCut? {
        val end = audio.end
        val longWindow = audio.samples.size >= TARGET
        var comma: SpeechCut? = null
        var hasFollowingWord = false
        for (i in tokens.indices.reversed()) {
            val token = tokens[i]
            val age = end - token.sample
            // Keeping less than 8 s ensures that the next tick is still below 10 s.
            if (age >= TARGET) break
            if (hasFollowingWord && age >= LOOKAHEAD && token.sample > audio.start) {
                val mark = token.text.trimEnd().lastOrNull()
                val number = mark != null && mark in ".,，．" &&
                    tokens.getOrNull(i - 1)?.text?.lastOrNull()?.isDigit() == true &&
                    tokens.getOrNull(i + 1)?.text?.firstOrNull()?.isDigit() == true
                if (!number && mark != null) {
                    if (mark in "。！？.!?．｡؟") return SpeechCut(token.sample, i + 1, CutReason.SENTENCE)
                    if (mark in "，,،" && longWindow && comma == null && age <= SEARCH) {
                        comma = SpeechCut(token.sample, i + 1, CutReason.COMMA)
                    }
                }
            }
            // SenseVoice often appends a full stop to an incomplete utterance.
            if (token.text.any(Char::isLetterOrDigit)) hasFollowingWord = true
        }
        if (!longWindow) return null
        if (comma != null) return comma
        // A text-only result cannot safely be divided. Keep it intact for this tick.
        if (tokens.isEmpty()) return SpeechCut(end, 0, CutReason.SENTENCE)
        val cut = audio.start + quietPoint(audio.samples)
        val count = tokens.indexOfFirst { it.sample >= cut }.let { if (it < 0) tokens.size else it }
        return SpeechCut(cut, count, CutReason.ENERGY)
    }

    companion object {
        const val LOOKAHEAD = ASR_SAMPLE_RATE * 8 / 10
        private const val TARGET = ASR_SAMPLE_RATE * 8
        private const val SEARCH = ASR_SAMPLE_RATE * 4

        fun fromResult(audio: RealtimeSpeechSegment, raw: String, pieces: Array<String>, times: FloatArray): SenseVoiceText {
            val text = raw.trim().takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()
            if (text.isEmpty() || pieces.size != times.size) return SenseVoiceText(text)
            val result = ArrayList<SpeechToken>(pieces.size)
            for (i in times.indices) {
                val time = times[i]
                if (!time.isFinite() || time < 0 || (i > 0 && time < times[i - 1])) return SenseVoiceText(text)
                val offset = (time * ASR_SAMPLE_RATE).roundToInt()
                if (offset > audio.samples.size) return SenseVoiceText(text)
                val value = pieces[i].replace('▁', ' ').replace('Ġ', ' ')
                result += SpeechToken(value, audio.start + offset)
            }
            return SenseVoiceText(text, result)
        }

        // Compare 60 ms of PCM energy every 10 ms. No VAD or silence threshold.
        private fun quietPoint(samples: FloatArray): Int {
            val half = ASR_SAMPLE_RATE * 30 / 1000
            var best = samples.size - SEARCH
            var lowest = Double.POSITIVE_INFINITY
            for (center in best..samples.size - LOOKAHEAD step ASR_SAMPLE_RATE / 100) {
                var energy = 0.0
                for (i in center - half until center + half) energy += samples[i] * samples[i]
                if (energy < lowest) {
                    lowest = energy
                    best = center
                }
            }
            return best
        }
    }
}
