package com.subtitleedit.localllm

/** Gemma 4 E2B/E4B defaults from the Android Gallery allowlist. */
internal object GemmaDefaults {
    const val CONTEXT_SIZE = 4000
    const val TEMPERATURE = 1f
    const val TOP_K = 64
    const val TOP_P = 0.95f
    const val REPETITION_PENALTY = 1f
    const val PREFER_GPU = true
    // The speculative decoder needs extra memory, so keep it opt-in.
    const val ADAPTIVE_MTP = false
    const val AUTO_COMPACT = true

    const val MIN_TOP_K = 1
    const val MAX_TOP_K = 100
    const val MIN_CONTEXT = 1024
    const val MAX_CONTEXT = 32768
    const val MIN_BUDGET = 64
}
