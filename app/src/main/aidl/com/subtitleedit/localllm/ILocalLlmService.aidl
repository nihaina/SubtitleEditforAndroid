package com.subtitleedit.localllm;

import com.subtitleedit.localllm.ILocalLlmCallback;
import com.subtitleedit.localllm.ILocalLlmLoadCallback;

/** The service owns the model, SAF descriptor and a single active conversation. */
interface ILocalLlmService {
    int loadModel(String modelKey, int contextSize, boolean preferGpu, ILocalLlmLoadCallback callback);
    int generate(
        String modelKey, int contextSize, boolean preferGpu, String conversationId,
        float temperature, float topP, float repetitionPenalty, int thinkingBudget, boolean thinkingEnabled,
        in String[] roles, in String[] contents,
        in String[] inputTypes, in String[] inputValues,
        ILocalLlmCallback callback
    );
    oneway void cancel(int requestId);
    /** Empty until the requested model and engine configuration are ready. */
    String loadedBackend(String modelKey, int contextSize, boolean preferGpu);
    long memoryBytes();
    void unload();
}
