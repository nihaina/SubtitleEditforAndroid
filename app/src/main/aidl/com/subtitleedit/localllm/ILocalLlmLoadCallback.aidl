package com.subtitleedit.localllm;

interface ILocalLlmLoadCallback {
    void onProgress(float progress);
    void onComplete(String backend, long memoryBytes, String error);
}
