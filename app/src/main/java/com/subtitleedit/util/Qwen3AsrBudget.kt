package com.subtitleedit.util

import kotlin.math.min

/** Audio and generated text share Qwen's decoder context. Keep both within the KV limit. */
internal class Qwen3AsrBudget private constructor(
    val totalTokens: Int,
    val outputTokens: Int,
    val hotwordTokens: Int,
) {
    val promptTokens: Int get() = PROMPT_TOKENS + hotwordTokens
    val audioTokens: Int get() = totalTokens - outputTokens - promptTokens - SAFETY_TOKENS

    val maxSamples: Int by lazy {
        var low = 0
        var high = Int.MAX_VALUE / FRAME_SHIFT
        while (low < high) {
            val mid = low + (high - low + 1) / 2
            if (audioTokensForFrames(mid) <= audioTokens) low = mid else high = mid - 1
        }
        low * FRAME_SHIFT
    }

    fun accepts(sampleCount: Int): Boolean = sampleCount >= 0 &&
        audioTokensForFrames(sampleCount / FRAME_SHIFT) <= audioTokens

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SHIFT = 160
        const val MIN_SAMPLES = SAMPLE_RATE / 2
        const val SAFETY_TOKENS = 8
        // sherpa's empty-system scaffold is 15 tokens; supported forced-language names
        // add a few tokens. Reserve 32 conservatively, plus room for Qwen hotwords.
        const val PROMPT_TOKENS = 32
        private const val MAX_HOTWORD_TOKENS = 128

        fun fromCacheLength(cacheLength: Int?, hasHotwords: Boolean = false): Qwen3AsrBudget {
            require(cacheLength == null || cacheLength > 0) { "Qwen KV cache 长度必须大于 0" }
            // A symbolic cache dimension is valid for sherpa's decoder; use its runtime
            // default rather than failing before recognition starts.
            val total = cacheLength ?: Qwen3AsrModelBudget.DEFAULT_DYNAMIC_CACHE_LENGTH
            require(total >= 128) { "Qwen decoder 上下文过小，无法预留音频及文本生成空间" }
            val output = min(256, maxOf(64, total / 2))
            val hotwords = if (hasHotwords) {
                val available = total - output - PROMPT_TOKENS - SAFETY_TOKENS
                // Preserve up to five seconds of audio without consuming more than half the room.
                val minimumAudio = min(available / 2, audioTokensForFrames(5 * SAMPLE_RATE / FRAME_SHIFT))
                min(MAX_HOTWORD_TOKENS, available - minimumAudio)
            } else 0
            return Qwen3AsrBudget(total, output, hotwords)
        }

        // Official processor / sherpa FeatToAudioTokensLen, with centered 10 ms STFT frames.
        fun audioTokensForFrames(frames: Int): Int {
            require(frames >= 0)
            return frames / 100 * 13 + (frames % 100 + 7) / 8
        }
    }
}
