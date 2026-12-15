package com.subtitleedit

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.feature.ui.SubtitleConversionDialogUi
import com.subtitleedit.feature.ui.SubtitleConversionResultUi
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.SubtitleConversionOptions
import com.subtitleedit.util.SubtitleFormatConverter
import com.subtitleedit.util.SubtitleOutputWriter
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 主界面的快速转换会话。对话框 ID 和源文件快照始终一起更新。 */
internal class MainSubtitleConversionController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val showShortToast: (String) -> Unit,
    private val onCompleted: () -> Unit,
) {
    var subtitleConversionDialog by mutableStateOf<SubtitleConversionDialogUi?>(null)
        private set
    var subtitleConversionResult by mutableStateOf<SubtitleConversionResultUi?>(null)
        private set
    private var pendingSubtitleConversionSources: List<SubtitleConversionSource>? = null
    private var nextSubtitleConversionDialogId = 0

    fun dismissResult() {
        subtitleConversionResult = null
    }

    fun show(files: List<File>, selectedCount: Int) {
        val sources = files.filter { it.isFile && FileUtils.isSubtitleFile(it) }
        if (sources.isEmpty() || sources.size != selectedCount) return

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    sources.map { source ->
                        SubtitleConversionSource(
                            file = source,
                            source = SubtitleFormatConverter.readFile(context, source)
                        )
                    }
                }
            }
            result.onFailure { error ->
                showShortToast(context.getString(R.string.dialog_subtitle_convert_failed, error.message ?: "未知错误"))
            }.onSuccess { conversionSources ->
                val targetFormats = SubtitleFormatConverter.supportedTargetFormats
                val unsupportedSource = conversionSources.firstOrNull {
                    it.source.format !in SubtitleFormatConverter.supportedSourceFormats
                }
                if (unsupportedSource != null) {
                    showShortToast(
                        context.getString(
                            R.string.dialog_subtitle_convert_unsupported_file,
                            unsupportedSource.file.name
                        )
                    )
                    return@onSuccess
                }

                val sourceFileText = if (conversionSources.size == 1) {
                    context.getString(
                        R.string.dialog_subtitle_convert_source_file,
                        conversionSources.first().file.name
                    )
                } else {
                    context.getString(R.string.dialog_subtitle_convert_source_files, conversionSources.size)
                }
                val sourceFormatText = if (conversionSources.size == 1) {
                    context.getString(
                        R.string.dialog_subtitle_convert_source_format,
                        SubtitleFormatConverter.displayName(conversionSources.first().source.format)
                    )
                } else {
                    context.getString(
                        R.string.dialog_subtitle_convert_source_formats,
                        conversionSources
                            .groupingBy { it.source.format }
                            .eachCount()
                            .entries
                            .joinToString("、") { (format, count) ->
                                "${SubtitleFormatConverter.displayName(format)} × $count"
                            }
                    )
                }
                val sourceFormats = conversionSources.map { it.source.format }.toSet()
                val defaultTargetIndex = targetFormats.indexOfFirst { it !in sourceFormats }
                    .takeIf { it >= 0 } ?: 0
                nextSubtitleConversionDialogId += 1
                pendingSubtitleConversionSources = conversionSources
                subtitleConversionResult = null
                subtitleConversionDialog = SubtitleConversionDialogUi(
                    id = nextSubtitleConversionDialogId,
                    sourceFileText = sourceFileText,
                    sourceFormatText = sourceFormatText,
                    targetFormats = targetFormats.mapIndexed { index, format ->
                        AppOption(index, SubtitleFormatConverter.displayName(format))
                    },
                    initialTargetIndex = defaultTargetIndex
                )
            }
        }
    }

    fun dismissSubtitleConversion(dialogId: Int) {
        if (subtitleConversionDialog?.id != dialogId) return
        subtitleConversionDialog = null
        pendingSubtitleConversionSources = null
    }

    fun convertSelectedSubtitles(
        dialogId: Int,
        targetIndex: Int,
        keepOriginal: Boolean,
        options: SubtitleConversionOptions
    ): Boolean {
        val dialog = subtitleConversionDialog?.takeIf { it.id == dialogId } ?: return false
        val conversionSources = pendingSubtitleConversionSources ?: return false
        val targetFormats = SubtitleFormatConverter.supportedTargetFormats
        if (targetFormats.isEmpty()) return false
        val targetFormat = targetFormats[targetIndex.coerceIn(targetFormats.indices)]
        val hasActiveOperations = options.activeOperations.isNotEmpty()
        val (filesToConvert, skippedSources) = conversionSources.partition {
            it.source.format != targetFormat || hasActiveOperations
        }
        if (filesToConvert.isEmpty()) {
            showShortToast(context.getString(R.string.dialog_subtitle_convert_same_format))
            return false
        }

        scope.launch {
            val conversionResult = withContext(Dispatchers.IO) {
                runCatching {
                    val successFiles = mutableListOf<String>()
                    val skippedFiles = skippedSources.map { it.file.name }
                    val failedFiles = mutableListOf<String>()
                    filesToConvert.forEach { conversionSource ->
                        runCatching {
                            val sourceFile = conversionSource.file
                            val extension = SubtitleFormatConverter.extension(targetFormat)
                            val parent = requireNotNull(sourceFile.parentFile)
                            val convertedContent = SubtitleFormatConverter.convert(
                                conversionSource.source,
                                targetFormat,
                                options
                            )
                            val targetFile = if (conversionSource.source.format == targetFormat) {
                                // Same-format processing needs a distinct output so the source stays
                                // available until the new copy has been written successfully.
                                val outputName = SubtitleOutputWriter.writeText(
                                    context,
                                    Uri.fromFile(parent),
                                    sourceFile.nameWithoutExtension,
                                    extension,
                                    convertedContent
                                )
                                File(parent, outputName)
                            } else {
                                val output = File(parent, "${sourceFile.nameWithoutExtension}.$extension")
                                if (output.exists()) {
                                    error(
                                        context.getString(
                                            R.string.dialog_subtitle_convert_target_exists,
                                            output.name
                                        )
                                    )
                                }
                                FileUtils.writeFile(output, convertedContent)
                                output
                            }
                            if (!keepOriginal && !sourceFile.delete()) {
                                targetFile.delete()
                                error("无法删除原文件")
                            }
                            successFiles += targetFile.name
                        }.onFailure {
                            failedFiles += "${conversionSource.file.name}: ${it.message ?: "未知错误"}"
                        }
                    }
                    SubtitleConversionResult(successFiles, skippedFiles, failedFiles)
                }
            }
            conversionResult.onSuccess { batchResult ->
                dismissSubtitleConversion(dialog.id)
                onCompleted()
                val message = buildString {
                    append(
                        context.getString(
                            R.string.dialog_subtitle_convert_batch_success,
                            batchResult.successFiles.size
                        )
                    )
                    if (batchResult.skippedFiles.isNotEmpty()) {
                        append(
                            context.getString(
                                R.string.dialog_subtitle_convert_batch_skipped,
                                batchResult.skippedFiles.size
                            )
                        )
                    }
                    if (batchResult.failedFiles.isNotEmpty()) {
                        append(
                            context.getString(
                                R.string.dialog_subtitle_convert_batch_failed,
                                batchResult.failedFiles.size
                            )
                        )
                    }
                }
                if (batchResult.failedFiles.isEmpty()) {
                    showShortToast(message)
                } else {
                    subtitleConversionResult = SubtitleConversionResultUi(
                        title = context.getString(R.string.dialog_subtitle_convert_title),
                        message = message + "\n\n" + batchResult.failedFiles.joinToString("\n")
                    )
                }
            }.onFailure { error ->
                dismissSubtitleConversion(dialog.id)
                showShortToast(
                    context.getString(
                        R.string.dialog_subtitle_convert_failed,
                        error.message ?: "未知错误"
                    )
                )
            }
        }
        return true
    }

    private data class SubtitleConversionSource(
        val file: File,
        val source: SubtitleFormatConverter.Source
    )

    private data class SubtitleConversionResult(
        val successFiles: List<String>,
        val skippedFiles: List<String>,
        val failedFiles: List<String>
    )
}
