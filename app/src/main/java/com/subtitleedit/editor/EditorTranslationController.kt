package com.subtitleedit.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.SystemClock
import android.widget.Toast
import com.subtitleedit.AiSettingsActivity
import com.subtitleedit.adapter.TranslationPreviewItem
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.repository.AiTranslationService
import com.subtitleedit.repository.DefaultAiTranslationService
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.AiTranslationConversation
import com.subtitleedit.util.OverwritingToast
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SubtitleParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

/** Manages AI translation confirmation, progress and result preview. */
internal class EditorTranslationController(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val previewDialog: EditorTextPreviewDialog,
    private val applyTexts: (List<TranslationPreviewItem>) -> Unit,
    private val saveDraft: (List<TranslationPreviewItem>) -> Unit,
    private val showMessage: (String) -> Unit,
    private val aiTranslationService: AiTranslationService = DefaultAiTranslationService(),
    private val subtitleFormatProvider: () -> SubtitleParser.SubtitleFormat = {
        SubtitleParser.SubtitleFormat.SRT
    }
) {
    private var translateJob: Job? = null
    private var isTranslating = false
    private var translateCancelled = false
    private var userCancelledTranslation = false
    private var activeTranslationConversation: AiTranslationConversation? = null
    private var activeTranslationDialog: AlertDialog? = null

    private data class TranslationSession(
        val selectedEntries: List<Pair<SubtitleEntry, Int>>,
        val translator: AiTranslationConversation,
        val translatedTexts: MutableList<String> = mutableListOf(),
        var completedCount: Int = 0
    )

    fun start(selectedEntries: List<Pair<SubtitleEntry, Int>>) {
        val settingsManager = SettingsManager.getInstance(activity)
        val provider = settingsManager.getAiTranslationProvider()
        val providerName = settingsManager.getAiProviderConfig(provider).displayName
        val apiKeys = settingsManager.getAiApiKeys(provider)
        if (settingsManager.isLocalAiProvider(provider) && settingsManager.getLlmModelPath().isBlank()) {
            showTranslationError("请先在模型管理中导入本地 LLM 模型")
            return
        }
        if (!settingsManager.isLocalAiProvider(provider) && apiKeys.values.isEmpty()) {
            OverwritingToast.makeText(
                activity,
                "请先在设置中配置 $providerName API Key",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val model = settingsManager.getAiModel(provider)
        val targetLanguage = settingsManager.getAiTargetLanguage()
        val customPrompt = settingsManager.getAiCustomPrompt()
        val subtitlesPerRequest = settingsManager.getAiSubtitlesPerRequest(provider)
        if (targetLanguage.isBlank()) {
            showTranslationError("请先设置目标语言")
            return
        }
        val baseUrl = settingsManager.getAiBaseUrl(provider)
        val reasoningLevel = settingsManager.getAiReasoningLevel(provider)
        if (!settingsManager.isLocalAiProvider(provider) && baseUrl.isBlank()) {
            showTranslationError("请先在设置中填写自定义 API 请求地址")
            return
        }

        AlertDialog.Builder(activity)
            .setTitle("AI 翻译")
            .setMessage(
                "将使用 $providerName / $model 翻译选中的 ${selectedEntries.size} 条字幕\n" +
                    "目标语言：$targetLanguage\n\n每 $subtitlesPerRequest 条字幕会作为一条对话消息发送，并按原时间轴格式处理。"
            )
            .setPositiveButton("开始翻译") { _, _ ->
                startTranslation(
                    selectedEntries,
                    provider,
                    apiKeys,
                    model,
                    targetLanguage,
                    customPrompt,
                    baseUrl,
                    reasoningLevel,
                    settingsManager.isAiLocalTranslationThinkingEnabled()
                )
            }
            .setNeutralButton("AI 设置") { _, _ ->
                activity.startActivity(Intent(activity, AiSettingsActivity::class.java))
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun release() {
        if (isTranslating) {
            userCancelledTranslation = false
            translateCancelled = true
            activeTranslationConversation?.cancel()
            translateJob?.cancel()
        }
    }

    private fun startTranslation(
        selectedEntries: List<Pair<SubtitleEntry, Int>>,
        provider: String,
        apiKeys: AiApiKeys,
        model: String,
        targetLanguage: String,
        customPrompt: String,
        baseUrl: String,
        reasoningLevel: AiProviderConfig.ReasoningLevel,
        thinkingEnabled: Boolean
    ) {
        // One editor action owns one history record; all subtitle batches and retries share it.
        val historySessionId = UUID.randomUUID().toString()
        val translator = aiTranslationService.createConversation(
            context = activity,
            provider = provider,
            apiKeys = apiKeys.forEditorSession(),
            model = model,
            targetLanguage = targetLanguage,
            customPrompt = customPrompt,
            baseUrl = baseUrl,
            subtitleFormat = subtitleFormatProvider(),
            reasoningLevel = reasoningLevel,
            thinkingEnabled = thinkingEnabled,
            historySessionId = historySessionId
        )
        continueTranslation(TranslationSession(selectedEntries, translator))
    }

    private fun continueTranslation(session: TranslationSession) {
        // Keep the retry cursor independent from the dialog lifecycle. A failed request
        // must resume at the first subtitle of the failed batch, not recreate the whole run.
        val completedBeforeRun = session.completedCount
            .coerceIn(0, session.selectedEntries.size)
        val totalCount = session.selectedEntries.size
        val dialog = createTranslationDialog(totalCount, completedBeforeRun)
        translateCancelled = false
        userCancelledTranslation = false
        isTranslating = true
        activeTranslationConversation = session.translator
        val subtitlesToTranslate = session.selectedEntries
            .drop(completedBeforeRun)
            .map { it.first }

        translateJob = scope.launch(Dispatchers.Main) {
            var lastStreamUpdateAt = 0L
            var streamingProgressCount = completedBeforeRun
            var latestStreamPreview = ""
            try {
                val result = session.translator.translateSubtitles(
                    subtitles = subtitlesToTranslate,
                    startPosition = completedBeforeRun + 1,
                    progressCallback = { current, _ ->
                        streamingProgressCount = completedBeforeRun + current
                        latestStreamPreview = ""
                        if (activeTranslationDialog === dialog && dialog.isShowing) {
                            dialog.setMessage(
                                translationProgressMessage(
                                    count = streamingProgressCount,
                                    total = totalCount,
                                    preview = latestStreamPreview
                                )
                            )
                        }
                    },
                    streamCallback = { content ->
                        latestStreamPreview = content.streamPreview()
                        val now = SystemClock.uptimeMillis()
                        if (now - lastStreamUpdateAt < STREAM_UI_UPDATE_INTERVAL_MS) return@translateSubtitles
                        lastStreamUpdateAt = now
                        if (latestStreamPreview.isBlank()) return@translateSubtitles
                        activity.runOnUiThread {
                            if (activeTranslationDialog === dialog && dialog.isShowing) {
                                dialog.setMessage(
                                    translationProgressMessage(
                                        count = streamingProgressCount,
                                        total = totalCount,
                                        preview = latestStreamPreview
                                    )
                                )
                            }
                        }
                    },
                    streamProgressCallback = { current, _ ->
                        streamingProgressCount = completedBeforeRun + current
                        activity.runOnUiThread {
                            if (activeTranslationDialog === dialog && dialog.isShowing) {
                                dialog.setMessage(
                                    translationProgressMessage(
                                        count = streamingProgressCount,
                                        total = totalCount,
                                        preview = latestStreamPreview
                                    )
                                )
                            }
                        }
                    },
                    isCancelled = { translateCancelled }
                )

                session.translatedTexts.addAll(result.translations)
                session.completedCount = session.translatedTexts.size
                if (translateCancelled) {
                    handleTranslationCancellation(session, dialog)
                    return@launch
                }
                finishTranslation(dialog)

                if (result.isComplete) {
                    showTranslationResult(session.selectedEntries, session.translatedTexts)
                } else {
                    showTranslationInterrupted(
                        session,
                        result.error?.message ?: "未知错误"
                    )
                }
            } catch (error: AiTranslationConversation.TranslationCancelledException) {
                session.translatedTexts.addAll(error.translations)
                session.completedCount = session.translatedTexts.size
                handleTranslationCancellation(session, dialog)
            } catch (_: CancellationException) {
                handleTranslationCancellation(session, dialog)
            } catch (error: Exception) {
                finishTranslation(dialog)
                showTranslationError(error.message ?: "未知错误")
            }
        }
    }

    private fun createTranslationDialog(totalCount: Int, completedCount: Int): AlertDialog =
        AlertDialog.Builder(activity)
            .setTitle("AI 翻译")
            .setMessage("正在翻译 $completedCount/$totalCount 条")
            .setNegativeButton("取消") { _, _ ->
                userCancelledTranslation = true
                translateCancelled = true
                activeTranslationConversation?.cancel()
            }
            .setCancelable(false)
            .create()
            .also { dialog ->
                activeTranslationDialog = dialog
                dialog.show()
            }

    private fun handleTranslationCancellation(
        session: TranslationSession,
        progressDialog: AlertDialog
    ) {
        val shouldShowPartialResult =
            userCancelledTranslation && session.translatedTexts.isNotEmpty()
        finishTranslation(progressDialog)
        userCancelledTranslation = false
        if (shouldShowPartialResult) {
            showTranslationResult(session.selectedEntries, session.translatedTexts)
        }
    }

    private fun showTranslationInterrupted(session: TranslationSession, errorMessage: String) {
        val completedCount = session.translatedTexts.size
        val totalCount = session.selectedEntries.size
        AlertDialog.Builder(activity)
            .setTitle("翻译中断")
            .setMessage(
                "已完成 $completedCount/$totalCount 条字幕。\n\n" +
                    "失败原因：$errorMessage\n\n" +
                    "可重试未完成部分，或点击「确定」预览并保留已完成结果。"
            )
            .setPositiveButton("确定") { _, _ ->
                showTranslationResult(session.selectedEntries, session.translatedTexts)
            }
            .setNegativeButton("重试") { _, _ -> continueTranslation(session) }
            .setCancelable(false)
            .show()
    }

    private fun showTranslationResult(
        selectedEntries: List<Pair<SubtitleEntry, Int>>,
        translatedTexts: List<String>
    ) {
        if (translatedTexts.size > selectedEntries.size) {
            showMessage("翻译结果数量不匹配")
            return
        }

        val previewItems = buildTranslationPreviewItems(selectedEntries, translatedTexts)
        previewDialog.show(
            title = "翻译结果预览",
            editTitle = "编辑翻译文本",
            previewItems = previewItems,
            onApply = applyTexts,
            neutralButtonText = "保存草稿",
            onNeutral = saveDraft,
            suspectedProblem = { it.suspectedProblem }
        )
    }

    private fun finishTranslation(progressDialog: AlertDialog) {
        if (progressDialog.isShowing) progressDialog.dismiss()
        if (activeTranslationDialog === progressDialog) activeTranslationDialog = null
        isTranslating = false
        translateJob = null
        activeTranslationConversation = null
    }

    private fun showTranslationError(message: String) {
        OverwritingToast.makeText(activity, "翻译失败：$message", Toast.LENGTH_LONG).show()
    }

    private fun String.streamPreview(): String {
        val normalized = replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        return if (normalized.length <= STREAM_PREVIEW_MAX_CHARS) {
            normalized
        } else {
            "…" + normalized.takeLast(STREAM_PREVIEW_MAX_CHARS)
        }
    }

    private fun translationProgressMessage(count: Int, total: Int, preview: String): String =
        if (preview.isBlank()) {
            "正在翻译 $count/$total 条"
        } else {
            "正在翻译 $count/$total 条\n\nAI 输出：$preview"
        }

    private companion object {
        const val STREAM_UI_UPDATE_INTERVAL_MS = 120L
        const val STREAM_PREVIEW_MAX_CHARS = 240
    }
}

internal fun buildTranslationPreviewItems(
    selectedEntries: List<Pair<SubtitleEntry, Int>>,
    translatedTexts: List<String>
): List<TranslationPreviewItem> = selectedEntries.mapIndexed { index, (entry, position) ->
    val translatedText = translatedTexts.getOrNull(index)
    TranslationPreviewItem(
        entryPosition = position,
        originalText = entry.text,
        translatedText = translatedText.orEmpty(),
        apply = translatedText != null,
        suspectedProblem = translatedText != null && translatedText.isBlank()
    )
}
