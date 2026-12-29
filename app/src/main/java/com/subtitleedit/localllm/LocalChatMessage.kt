package com.subtitleedit.localllm

/** Reasoning is deliberately excluded from the prompt when reconstructing the KV cache. */
data class LocalChatMessage(val role: String, val content: String)

/** Encoded media stays out of Binder transactions. Files must be readable by the app. */
sealed interface LocalLlmInput {
    data class Text(val value: String) : LocalLlmInput
    data class ImageBytes(val value: ByteArray) : LocalLlmInput
    data class AudioBytes(val value: ByteArray) : LocalLlmInput
    data class ImageFile(val absolutePath: String) : LocalLlmInput
    data class AudioFile(val absolutePath: String) : LocalLlmInput
}

internal fun localPrompt(text: String, inputs: List<LocalLlmInput>): List<LocalLlmInput> = buildList {
    addAll(inputs.filterNot { it is LocalLlmInput.Text })
    val prompt = inputs.filterIsInstance<LocalLlmInput.Text>().map { it.value }.toMutableList()
    if (text.isNotBlank() && text !in prompt) prompt += text
    prompt.filter(String::isNotBlank).forEach { add(LocalLlmInput.Text(it)) }
    require(isNotEmpty()) { "请输入消息或添加图片、音频" }
}

/** Conservative preflight keeps old turns out of Binder and leaves room for the answer.
 * LiteRT-LM checks actual tokenizer/encoder usage when it prefills the request. */
internal fun localHistory(
    messages: List<LocalChatMessage>,
    contextSize: Int,
    prompt: String,
    measuredTokens: Int = 0,
): List<LocalChatMessage> {
    val budget = localHistoryBudget(contextSize, prompt)
    // Do not clip an already measured conversation just because the text estimate is higher.
    return if (measuredTokens in 1..budget) messages else fitLocalHistory(messages, budget)
}

internal fun localHistoryBudget(contextSize: Int, prompt: String): Int =
    contextSize - contextSize / 4 - estimateLocalTokens(prompt)

internal fun estimateLocalTokens(text: String): Int {
    val ascii = text.count { it.code < 128 }
    return 8 + text.length - ascii + (ascii + 2) / 3
}

/** Never split an exchange or discard the system instruction to make a request fit. */
internal fun fitLocalHistory(messages: List<LocalChatMessage>, budget: Int): List<LocalChatMessage> {
    val system = messages.filter { it.role == "system" }
    var remaining = budget - system.sumOf { estimateLocalTokens(it.content) }
    val dialog = messages.filter { it.role == "user" || it.role == "assistant" }
    var start = dialog.size
    while (start >= 2 && dialog[start - 2].role == "user" && dialog[start - 1].role == "assistant") {
        remaining -= estimateLocalTokens(dialog[start - 2].content) + estimateLocalTokens(dialog[start - 1].content)
        if (remaining < 0) break
        start -= 2
    }
    return system + dialog.subList(start, dialog.size)
}
