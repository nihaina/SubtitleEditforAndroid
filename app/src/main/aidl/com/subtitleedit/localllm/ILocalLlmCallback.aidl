package com.subtitleedit.localllm;

/** Stream only deltas across Binder. Long final responses need no second transaction. */
interface ILocalLlmCallback {
    void onDelta(String text, String reasoning);
    void onComplete(int status, String error, int outputTokens, long generationMs);
}
