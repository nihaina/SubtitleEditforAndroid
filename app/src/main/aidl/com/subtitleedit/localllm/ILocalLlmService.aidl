package com.subtitleedit.localllm;

import com.subtitleedit.localllm.ILocalLlmCallback;
import com.subtitleedit.localllm.ILocalLlmLoadCallback;

/** The service owns the model, SAF descriptor and a single active conversation. */
interface ILocalLlmService {
    int loadModel(String modelKey, int contextSize, boolean preferGpu, boolean enableMtp, boolean useNpu, boolean temporaryLoad, ILocalLlmLoadCallback callback);
    int generate(
        String modelKey, int contextSize, boolean preferGpu, boolean enableMtp, boolean useNpu, boolean temporaryLoad, String conversationId,
        float temperature, int topK, float topP, float repetitionPenalty, int thinkingBudget, boolean thinkingEnabled,
        int summaryMaxTokens,
        in String[] roles, in String[] contents,
        in String[] inputTypes, in String[] inputValues,
        ILocalLlmCallback callback
    );
    oneway void cancel(int requestId);
    /** Empty until the requested model and engine configuration are ready. */
    String loadedBackend(String modelKey, int contextSize, boolean preferGpu, boolean enableMtp, boolean useNpu);
    long memoryBytes();
    void unload();
    /** Release only a model loaded exclusively by quick translation. */
    void unloadTemporary();
}
