package com.subtitleedit.localllm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Adapt the API prompt for Gemma, asking for actual name mappings when translating subtitles. */
internal const val CONTEXT_SUMMARY_PROMPT =
    "用一小段纯文本概括此前对话中对后续任务有用的具体事实、约束、进展和待办。若涉及字幕翻译，只概括剧情，文中出现的专名写成“原名（译名）”。不要逐条复述字幕，不带编号或标题。"

private const val SUMMARY_REQUEST = "请回顾此前对话的要点，供后续回答参考。"
private const val SUMMARY_PREFIX = "此前对话上下文摘要："
private const val MIN_SUMMARY_TOKENS = 64
private const val MAX_SUMMARY_TOKENS = 1350

/**
 * Run just before the next turn, while the previous native conversation can still summarize
 * itself. The pending prompt affects the budget but is never part of the summary.
 * A null result leaves the original history and KV cache untouched.
 */
internal suspend fun compactLocalContext(
    history: List<LocalChatMessage>,
    contextSize: Int,
    previousTokens: Int,
    prompt: String,
    summarize: suspend (instruction: String, maxTokens: Int) -> String,
): List<LocalChatMessage>? {
    if (history.none { it.role == "assistant" }) return null
    val budget = localHistoryBudget(contextSize, prompt)
    val target = minOf(contextSize / 2, budget)
    fun truncate() = fitLocalHistory(history, target)

    // Leave at least half the 1 MiB Binder buffer for the new prompt and parcel overhead,
    // even if a very long repeated string was encoded as surprisingly few tokens.
    if (history.sumOf { it.content.length.toLong() } > 256 * 1024) return truncate()
    // A live count includes media and thinking. Estimate text only when restoring history.
    val used = previousTokens.takeIf { it > 0 } ?: history.sumOf { estimateLocalTokens(it.content) }
    if (used <= budget) return null
    if (previousTokens <= 0 && used > contextSize * 9 / 10) return truncate()

    val system = history.filter { it.role == "system" }
    val systemCost = system.sumOf { estimateLocalTokens(it.content) }
    val available = target - systemCost - estimateLocalTokens(SUMMARY_REQUEST) - estimateLocalTokens(SUMMARY_PREFIX)
    val limit = minOf(
        MAX_SUMMARY_TOKENS, contextSize / 4, available,
        contextSize - used - maxOf(64, estimateLocalTokens(CONTEXT_SUMMARY_PROMPT)),
    )
    if (limit < MIN_SUMMARY_TOKENS) return truncate()
    currentCoroutineContext().ensureActive()
    val summary = try {
        summarize(CONTEXT_SUMMARY_PROMPT, limit).trim().replace(Regex("\\s+"), " ")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        return truncate()
    }
    currentCoroutineContext().ensureActive()
    if (summary.isBlank()) return truncate()

    val seed = listOf(
        LocalChatMessage("user", SUMMARY_REQUEST),
        LocalChatMessage("assistant", SUMMARY_PREFIX + summary),
    )
    val seedCost = seed.sumOf { estimateLocalTokens(it.content) }
    if (seedCost + systemCost > target || seedCost + systemCost >= used) return truncate()

    // Keep the most recent complete exchange verbatim when it fits alongside the summary.
    val recent = history.takeLast(2)
    val keepRecent = recent.size == 2 && recent[0].role == "user" && recent[1].role == "assistant" &&
        recent[0].content != SUMMARY_REQUEST && history.size > system.size + 2 &&
        recent.sumOf { estimateLocalTokens(it.content) } + seedCost + systemCost <= target
    return system + seed + if (keepRecent) recent else emptyList()
}
