package com.subtitleedit.localllm;

/** Ordered one-way calls keep the decoder independent of UI and subtitle processing time. */
oneway interface ILocalLlmCallback {
    void onDelta(String text, String reasoning);
    void onComplete(int status, String error, int outputTokens, long generationMs, long firstTokenMs, int contextTokens);
}
