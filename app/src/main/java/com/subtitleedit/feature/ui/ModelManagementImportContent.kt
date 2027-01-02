package com.subtitleedit.feature.ui

import android.os.Process
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.ui.components.SectionHeader
import com.subtitleedit.ui.settings.SettingsTileCard
import com.subtitleedit.ui.settings.settingsChipColor
import com.subtitleedit.ui.settings.settingsChoiceSelectedColor
import com.subtitleedit.ui.settings.settingsChoiceSelectedTextColor
import com.subtitleedit.ui.settings.settingsPrimaryTextColor
import com.subtitleedit.ui.settings.settingsSecondaryTextColor
import androidx.compose.foundation.layout.RowScope

data class AsrModelImportUiState(
    val modelTitleRes: Int = R.string.model_import_sensevoice_model,
    val encoderLabelRes: Int = R.string.model_import_sensevoice_cpu_model,
    val encoderValue: String = "",
    val encoderDurationSeconds: Int? = null,
    val encoderButtonLabelRes: Int = R.string.model_import_select_model,
    val decoderValue: String? = null,
    val joinerValue: String? = null,
    val tokensValue: String? = "",
    val tokensIsDirectory: Boolean = false,
    val showLocalImport: Boolean = true,
    val selectionHint: String? = null,
    val showForcedAligner: Boolean = false,
    val forcedAlignerComplete: Boolean = false,
    val forcedAlignerTokenizerReady: Boolean = false,
    val forcedAlignerStatus: ForcedAlignerImportStatus = ForcedAlignerImportStatus.NOT_CONFIGURED,
    val forcedAlignerGraphName: String? = null,
    val forcedAlignerDataName: String? = null,
    val showModelDownload: Boolean = true,
    val showModelReset: Boolean = false,
    val showAsrProvider: Boolean = false,
    val useAsrNpu: Boolean = false,
    val funAsrBase: String? = null,
    val npuAvailable: Boolean = true,
    val qwenLargeSelected: Boolean = false,
    val showParakeetVariant: Boolean = false,
    val parakeetCtcSelected: Boolean = false,
    val vadModelFileName: String? = null,
    val useBuiltInVad: Boolean = true,
    val actionsEnabled: Boolean = true
)

data class DemucsModelImportUiState(
    val useFtModels: Boolean = false,
    val generalModelValue: String? = null,
    val hasGeneralModel: Boolean = false,
    val ftModelValues: Map<String, String?> = emptyMap(),
    val actionsEnabled: Boolean = true
)

data class LlmModelImportUiState(
    val modelValue: String = "",
    val hasModel: Boolean = false,
    val useNpu: Boolean = false,
    val npuAvailable: Boolean = false,
    val deviceSoc: String? = null,
    val actionsEnabled: Boolean = true
)

enum class ForcedAlignerImportStatus {
    NOT_CONFIGURED,
    LOCAL_MODEL_AVAILABLE,
    INCOMPLETE,
    CONFIGURED
}

enum class AsrModelImportAction {
    SelectModelType,
    SelectEncoder,
    SelectDecoder,
    SelectJoiner,
    SelectTokens,
    SelectDirectory,
    SelectArchive,
    DownloadModel,
    ResetModel,
    ConfigureModel,
    SelectForcedAligner,
    DownloadForcedAligner,
    ResetForcedAligner,
    ConfigureVad,
    SelectVad,
    SelectAsrCpu,
    SelectAsrNpu,
    SelectFunAsrBase,
    SelectQwenSmall,
    SelectQwenLarge,
    SelectParakeetTdt,
    SelectParakeetCtc,
    ShowGuide
}

private data class ModelChoiceOption<T>(
    val id: T,
    val label: String,
    val selected: Boolean
)

enum class DemucsModelImportAction {
    Configure,
    SelectModelType,
    SelectGeneralModel,
    DownloadGeneralModel,
    ResetGeneralModel,
    SelectVocalsModel,
    SelectDrumsModel,
    SelectBassModel,
    SelectOtherModel,
    ShowGuide
}

enum class LlmModelImportAction {
    SelectCpu,
    SelectNpu,
    Configure,
    SelectModel,
    SelectDocument,
    DownloadModel,
    ResetModel,
    ShowGuide
}

@Composable
fun ModelManagementImportContent(
    asr: AsrModelImportUiState,
    llm: LlmModelImportUiState,
    demucs: DemucsModelImportUiState,
    onAsrAction: (AsrModelImportAction) -> Unit,
    onBuiltInVadChanged: (Boolean) -> Unit,
    onLlmAction: (LlmModelImportAction) -> Unit,
    onDemucsAction: (DemucsModelImportAction) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        AsrModelImportCard(
            asr,
            onAsrAction,
            onBuiltInVadChanged,
            llm,
            onLlmAction,
            modifier = Modifier.padding(top = 16.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ModelSectionLabel(R.string.model_mgmt_demucs_section_label)
            DemucsModelImportCard(demucs, onDemucsAction)
        }
    }
}

@Composable
private fun AsrModelImportCard(
    state: AsrModelImportUiState,
    onAction: (AsrModelImportAction) -> Unit,
    onBuiltInVadChanged: (Boolean) -> Unit,
    llm: LlmModelImportUiState,
    onLlmAction: (LlmModelImportAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ModelSectionLabel(R.string.model_mgmt_asr_section_label)
            ModelImportCard {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(state.modelTitleRes),
                        style = MaterialTheme.typography.titleMedium
                    )
                    ModelFileControl(
                        label = stringResource(state.encoderLabelRes),
                        value = when {
                            state.encoderValue.isBlank() -> stringResource(R.string.model_import_not_selected)
                            state.encoderDurationSeconds != null -> stringResource(
                                R.string.model_import_npu_duration,
                                state.encoderValue,
                                state.encoderDurationSeconds
                            )
                            else -> state.encoderValue
                        },
                        selectLabel = stringResource(state.encoderButtonLabelRes),
                        onSelect = { onAction(AsrModelImportAction.SelectEncoder) },
                        enabled = state.actionsEnabled,
                        fillSelectButton = true,
                        showDownload = state.showModelDownload,
                        showReset = state.showModelReset,
                        downloadDescription = stringResource(
                            R.string.model_import_download_and_import_model,
                            stringResource(state.modelTitleRes)
                        ),
                        onDownload = { onAction(AsrModelImportAction.DownloadModel) },
                        onReset = { onAction(AsrModelImportAction.ResetModel) },
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
                Column(
                    modifier = Modifier.padding(start = 12.dp),
                    horizontalAlignment = Alignment.End
                ) {
                    TextButton(
                        onClick = { onAction(AsrModelImportAction.ConfigureModel) },
                        modifier = Modifier.height(36.dp)
                    ) { Text(stringResource(R.string.activity_model_settings_text_08)) }
                    TonalPillButton(
                        onClick = { onAction(AsrModelImportAction.SelectModelType) },
                        enabled = state.actionsEnabled,
                        modifier = Modifier.height(36.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp)
                    ) {
                        Text(
                            stringResource(R.string.activity_model_settings_text_09),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    if (state.showAsrProvider) {
                        ChoiceOptions(
                            options = listOf(
                                ModelChoiceOption(AsrModelImportAction.SelectAsrCpu, "CPU", !state.useAsrNpu),
                                ModelChoiceOption(AsrModelImportAction.SelectAsrNpu, "NPU", state.useAsrNpu)
                            ),
                            enabled = state.actionsEnabled,
                            secondOptionAvailable = state.npuAvailable,
                            secondDescription = stringResource(when {
                                state.modelTitleRes == R.string.model_import_funasr_model -> R.string.model_import_funasr_npu_description
                                state.npuAvailable -> R.string.model_import_sensevoice_npu_content_description
                                else -> R.string.model_import_sensevoice_npu_unavailable
                            }),
                            onSelected = onAction,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                    }
                    if (state.showForcedAligner) {
                        ChoiceOptions(
                            options = listOf(
                                ModelChoiceOption(AsrModelImportAction.SelectQwenSmall, "0.6B", !state.qwenLargeSelected),
                                ModelChoiceOption(AsrModelImportAction.SelectQwenLarge, "1.7B", state.qwenLargeSelected)
                            ),
                            enabled = state.actionsEnabled,
                            onSelected = onAction,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                    }
                    if (state.showParakeetVariant) {
                        ChoiceOptions(
                            options = listOf(
                                ModelChoiceOption(AsrModelImportAction.SelectParakeetTdt, "TDT", !state.parakeetCtcSelected),
                                ModelChoiceOption(AsrModelImportAction.SelectParakeetCtc, "CTC", state.parakeetCtcSelected)
                            ),
                            enabled = state.actionsEnabled,
                            onSelected = onAction,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                    }
                }
            }

            state.funAsrBase?.let { name ->
                ModelFileControl(
                    label = stringResource(R.string.model_import_funasr_base),
                    value = name.ifBlank { stringResource(R.string.model_import_not_selected) },
                    selectLabel = stringResource(R.string.model_import_funasr_select_directory),
                    onSelect = { onAction(AsrModelImportAction.SelectFunAsrBase) },
                    enabled = state.actionsEnabled,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
            state.decoderValue?.let { name ->
                ModelFileControl(
                    label = stringResource(R.string.model_import_decoder_model),
                    value = name.ifBlank { stringResource(R.string.model_import_not_selected) },
                    selectLabel = stringResource(R.string.model_import_select_decoder),
                    onSelect = { onAction(AsrModelImportAction.SelectDecoder) },
                    enabled = state.actionsEnabled,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
            state.joinerValue?.let { name ->
                val (label, button) = when {
                    state.tokensIsDirectory -> R.string.model_import_conv_frontend_model to R.string.model_import_select_conv_frontend
                    state.useAsrNpu -> R.string.model_import_sensevoice_frontend to R.string.model_import_select_frontend
                    else -> R.string.model_import_joiner_model to R.string.model_import_select_joiner
                }
                ModelFileControl(
                    label = stringResource(label),
                    value = name.ifBlank { stringResource(R.string.model_import_not_selected) },
                    selectLabel = stringResource(button),
                    onSelect = { onAction(AsrModelImportAction.SelectJoiner) },
                    enabled = state.actionsEnabled,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
            state.tokensValue?.let { name ->
                ModelFileControl(
                    label = stringResource(
                        if (state.tokensIsDirectory) R.string.model_import_tokenizer_folder else R.string.model_import_tokens_file
                    ),
                    value = name.ifBlank { stringResource(R.string.model_import_not_selected) },
                    selectLabel = stringResource(
                        if (state.tokensIsDirectory) R.string.model_import_select_tokenizer_folder else R.string.model_import_select_tokens
                    ),
                    onSelect = { onAction(AsrModelImportAction.SelectTokens) },
                    enabled = state.actionsEnabled,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
            state.selectionHint?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
            if (state.showLocalImport) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = { onAction(AsrModelImportAction.SelectDirectory) },
                        enabled = state.actionsEnabled,
                    ) { Text(stringResource(R.string.model_import_select_folder)) }
                    TextButton(
                        onClick = { onAction(AsrModelImportAction.SelectArchive) },
                        enabled = state.actionsEnabled,
                    ) { Text(stringResource(R.string.model_import_archive_select)) }
                }
            }
            if (state.showForcedAligner) {
                Column(modifier = Modifier.padding(top = 16.dp)) {
                    Text(
                        text = stringResource(R.string.activity_model_management_qwen_aligner_title),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.activity_model_management_qwen_aligner_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = settingsSecondaryTextColor(),
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TonalPillButton(
                            onClick = { onAction(AsrModelImportAction.SelectForcedAligner) },
                            enabled = state.actionsEnabled,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) {
                            Text(
                                stringResource(R.string.activity_model_management_qwen_aligner_select),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (!state.forcedAlignerComplete || !state.forcedAlignerTokenizerReady) {
                            ModelDownloadButton(
                                onClick = { onAction(AsrModelImportAction.DownloadForcedAligner) },
                                enabled = state.actionsEnabled,
                                description = stringResource(
                                    if (state.forcedAlignerComplete) R.string.activity_model_management_qwen_aligner_download_tokenizer
                                    else R.string.activity_model_management_qwen_aligner_download,
                                ),
                            )
                        }
                        if (state.forcedAlignerComplete) {
                            ModelResetButton(
                                onClick = { onAction(AsrModelImportAction.ResetForcedAligner) },
                                enabled = state.actionsEnabled
                            )
                        }
                    }
                    Text(
                        text = forcedAlignerStatusText(state),
                        color = if (state.forcedAlignerComplete) settingsSecondaryTextColor()
                        else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            HelpLink(onClick = { onAction(AsrModelImportAction.ShowGuide) })
            }
        }

        if (Process.is64Bit()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ModelSectionLabel(R.string.model_mgmt_llm_section_label)
                LlmModelImportCard(llm, onLlmAction)
            }
        }

        ModelImportCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.activity_model_settings_text_14),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium
                )
                TextButton(onClick = { onAction(AsrModelImportAction.ConfigureVad) }) {
                    Text(stringResource(R.string.activity_model_settings_text_08))
                }
            }
            Text(
                text = when {
                    state.useBuiltInVad -> stringResource(R.string.model_import_builtin_vad_value)
                    state.vadModelFileName.isNullOrBlank() -> stringResource(R.string.model_import_vad_not_selected)
                    else -> state.vadModelFileName.orEmpty()
                },
                style = MaterialTheme.typography.bodySmall,
                color = settingsSecondaryTextColor(),
                modifier = Modifier.padding(top = 8.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TonalPillButton(onClick = { onAction(AsrModelImportAction.SelectVad) }) {
                    Text(stringResource(R.string.model_import_select_vad))
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                        .toggleable(
                            value = state.useBuiltInVad,
                            role = Role.Checkbox,
                            onValueChange = onBuiltInVadChanged
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = state.useBuiltInVad, onCheckedChange = null)
                    Text(stringResource(R.string.model_import_use_builtin_vad), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun ModelSectionLabel(labelRes: Int) {
    SectionHeader(stringResource(labelRes), Modifier.padding(start = 12.dp))
}

@Composable
private fun LlmModelImportCard(
    state: LlmModelImportUiState,
    onAction: (LlmModelImportAction) -> Unit
) {
    ModelImportCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.model_mgmt_llm_title_gemma4),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.model_mgmt_llm_file_label),
                    modifier = Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                ValueField(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(
                        text = state.modelValue.ifBlank { stringResource(R.string.model_import_not_selected) },
                        style = MaterialTheme.typography.bodySmall,
                        color = settingsSecondaryTextColor(),
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis
                    )
                }
            }
            Column(
                modifier = Modifier.padding(start = 12.dp),
                horizontalAlignment = Alignment.End
            ) {
                TextButton(
                    onClick = { onAction(LlmModelImportAction.Configure) },
                    enabled = state.actionsEnabled,
                    modifier = Modifier.height(36.dp)
                ) { Text(stringResource(R.string.activity_model_settings_text_08)) }
                ChoiceOptions(
                    options = listOf(
                        ModelChoiceOption(LlmModelImportAction.SelectCpu, "CPU", !state.useNpu),
                        ModelChoiceOption(LlmModelImportAction.SelectNpu, "NPU", state.useNpu),
                    ),
                    enabled = state.actionsEnabled,
                    secondOptionAvailable = state.npuAvailable,
                    secondDescription = stringResource(
                        if (state.npuAvailable) R.string.model_mgmt_llm_npu_description
                        else R.string.model_mgmt_llm_npu_unavailable
                    ),
                    onSelected = onAction,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
        }
        ModelSelectRow(
            selectLabel = stringResource(R.string.model_mgmt_llm_select_file),
            onSelect = { onAction(LlmModelImportAction.SelectModel) },
            enabled = state.actionsEnabled,
            fillSelectButton = true,
            showDownload = !state.hasModel,
            showReset = state.hasModel,
            downloadDescription = stringResource(R.string.model_mgmt_llm_download_title),
            onDownload = { onAction(LlmModelImportAction.DownloadModel) },
            onReset = { onAction(LlmModelImportAction.ResetModel) },
            modifier = Modifier.padding(top = 8.dp)
        )
        Text(
            text = if (state.useNpu) {
                stringResource(R.string.model_mgmt_llm_npu_hint, state.deviceSoc.orEmpty())
            } else stringResource(R.string.model_mgmt_llm_hint),
            style = MaterialTheme.typography.bodySmall,
            color = settingsSecondaryTextColor(),
            modifier = Modifier.padding(top = 8.dp)
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                enabled = state.actionsEnabled,
                onClick = { onAction(LlmModelImportAction.SelectDocument) }
            ) { Text(stringResource(R.string.model_mgmt_llm_system_document)) }
            HelpLink(onClick = { onAction(LlmModelImportAction.ShowGuide) })
        }
    }
}

@Composable
private fun DemucsModelImportCard(
    state: DemucsModelImportUiState,
    onAction: (DemucsModelImportAction) -> Unit
) {
    ModelImportCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        if (state.useFtModels) R.string.model_import_demucs_ft
                        else R.string.model_import_demucs_general
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!state.useFtModels) {
                    Text(
                        text = stringResource(R.string.model_mgmt_llm_file_label),
                        modifier = Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    ValueField(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        SelectionContainer {
                            Text(
                                text = (state.generalModelValue
                                    ?: stringResource(R.string.model_import_general_not_selected))
                                    .substringBefore('\n'),
                                style = MaterialTheme.typography.bodySmall,
                                color = settingsSecondaryTextColor(),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.MiddleEllipsis
                            )
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.model_import_demucs_ft_subtitle),
                        modifier = Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = settingsSecondaryTextColor()
                    )
                }
            }
            Column(
                modifier = Modifier.padding(start = 12.dp),
                horizontalAlignment = Alignment.End
            ) {
                TextButton(
                    onClick = { onAction(DemucsModelImportAction.Configure) },
                    modifier = Modifier.height(36.dp)
                ) {
                    Text(
                        stringResource(R.string.activity_model_settings_text_08),
                        maxLines = 1,
                        softWrap = false
                    )
                }
                TonalPillButton(
                    onClick = { onAction(DemucsModelImportAction.SelectModelType) },
                    enabled = state.actionsEnabled,
                    modifier = Modifier.height(36.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp)
                ) {
                    Text(
                        stringResource(R.string.activity_model_settings_text_09),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        if (!state.useFtModels) {
            ModelSelectRow(
                selectLabel = stringResource(R.string.activity_vocal_separation_settings_text_03),
                onSelect = { onAction(DemucsModelImportAction.SelectGeneralModel) },
                enabled = state.actionsEnabled,
                fillSelectButton = true,
                showDownload = !state.hasGeneralModel,
                showReset = state.hasGeneralModel,
                downloadDescription = stringResource(R.string.activity_vocal_separation_settings_contentdescription_01),
                onDownload = { onAction(DemucsModelImportAction.DownloadGeneralModel) },
                onReset = { onAction(DemucsModelImportAction.ResetGeneralModel) },
                modifier = Modifier.padding(top = 8.dp)
            )
            Text(
                text = stringResource(R.string.activity_vocal_separation_settings_text_04),
                style = MaterialTheme.typography.bodySmall,
                color = settingsSecondaryTextColor(),
                modifier = Modifier.padding(top = 8.dp)
            )
        } else {
            HorizontalDivider(
                modifier = Modifier.padding(top = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            Column(
                modifier = Modifier.padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                listOf(
                    Triple("vocals", R.string.activity_vocal_separation_settings_text_06, DemucsModelImportAction.SelectVocalsModel),
                    Triple("drums", R.string.activity_vocal_separation_settings_text_08, DemucsModelImportAction.SelectDrumsModel),
                    Triple("bass", R.string.activity_vocal_separation_settings_text_10, DemucsModelImportAction.SelectBassModel),
                    Triple("other", R.string.activity_vocal_separation_settings_text_12, DemucsModelImportAction.SelectOtherModel)
                ).forEach { (key, labelRes, action) ->
                    val stemTitle = key.replaceFirstChar(Char::uppercase)
                    DemucsFtStemControl(
                        stemLabel = stemTitle,
                        value = state.ftModelValues[key]
                            ?: stringResource(R.string.model_import_ft_not_selected, stemTitle),
                        selectLabel = stringResource(labelRes),
                        enabled = state.actionsEnabled,
                        onSelect = { onAction(action) }
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.activity_vocal_separation_settings_text_13),
            style = MaterialTheme.typography.bodySmall,
            color = settingsSecondaryTextColor(),
            modifier = Modifier.padding(top = 12.dp)
        )
        HelpLink(onClick = { onAction(DemucsModelImportAction.ShowGuide) })
    }
}

@Composable
private fun forcedAlignerStatusText(state: AsrModelImportUiState): String = when (state.forcedAlignerStatus) {
    ForcedAlignerImportStatus.NOT_CONFIGURED ->
        stringResource(R.string.model_import_forced_aligner_not_configured)
    ForcedAlignerImportStatus.LOCAL_MODEL_AVAILABLE ->
        stringResource(R.string.model_import_forced_aligner_detected)
    ForcedAlignerImportStatus.INCOMPLETE ->
        stringResource(R.string.model_import_forced_aligner_incomplete)
    ForcedAlignerImportStatus.CONFIGURED -> stringResource(
        R.string.model_import_forced_aligner_configured,
        state.forcedAlignerGraphName.orEmpty(),
        state.forcedAlignerDataName.orEmpty()
    )
}

@Composable
private fun ModelImportCard(content: @Composable () -> Unit) {
    SettingsTileCard {
        CompositionLocalProvider(LocalContentColor provides settingsPrimaryTextColor()) { content() }
    }
}

/** Pill shaped tonal button matching the settings page backup / restore actions. */
@Composable
private fun TonalPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
    content: @Composable RowScope.() -> Unit
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.filledTonalButtonColors(),
        contentPadding = contentPadding,
        content = content
    )
}

/** Plain path / file name text on the tile; no inset box so long names get the full width. */
@Composable
private fun ValueField(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier = modifier.padding(vertical = 4.dp)) { content() }
}

@Composable
private fun <T> ChoiceOptions(
    options: List<ModelChoiceOption<T>>,
    enabled: Boolean,
    secondOptionAvailable: Boolean = true,
    secondDescription: String? = null,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .selectableGroup()
            .clip(CircleShape)
            .background(settingsChipColor())
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEachIndexed { index, option ->
            Box(
                modifier = Modifier
                    .widthIn(min = 44.dp)
                    .height(32.dp)
                    .clip(CircleShape)
                    .background(if (option.selected) settingsChoiceSelectedColor() else Color.Transparent)
                    .selectable(selected = option.selected, enabled = enabled, role = Role.RadioButton) {
                        onSelected(option.id)
                    }
                    .alpha(if (index == 1 && !secondOptionAvailable) 0.55f else 1f)
                    .then(
                        if (index == 1 && secondDescription != null) Modifier.semantics {
                            contentDescription = secondDescription
                        } else Modifier
                    )
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = option.label,
                    textAlign = TextAlign.Center,
                    style = if (option.selected) MaterialTheme.typography.labelLarge
                    else MaterialTheme.typography.bodySmall,
                    color = if (option.selected) settingsChoiceSelectedTextColor()
                    else settingsSecondaryTextColor()
                )
            }
        }
    }
}

@Composable
private fun ModelFileControl(
    label: String,
    value: String,
    selectLabel: String,
    onSelect: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    fillSelectButton: Boolean = false,
    showDownload: Boolean = false,
    showReset: Boolean = false,
    downloadDescription: String? = null,
    onDownload: () -> Unit = {},
    onReset: () -> Unit = {}
) {
    Column(modifier = modifier) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        ValueField(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = settingsSecondaryTextColor(),
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis
            )
        }
        ModelSelectRow(
            selectLabel = selectLabel,
            onSelect = onSelect,
            enabled = enabled,
            fillSelectButton = fillSelectButton,
            showDownload = showDownload,
            showReset = showReset,
            downloadDescription = downloadDescription
                ?: stringResource(R.string.activity_model_settings_contentdescription_01),
            onDownload = onDownload,
            onReset = onReset,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun ModelSelectRow(
    selectLabel: String,
    onSelect: () -> Unit,
    enabled: Boolean,
    fillSelectButton: Boolean = false,
    showDownload: Boolean = false,
    showReset: Boolean = false,
    downloadDescription: String,
    onDownload: () -> Unit = {},
    onReset: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TonalPillButton(
            onClick = onSelect,
            enabled = enabled,
            modifier = (if (fillSelectButton) Modifier.weight(1f) else Modifier)
                .height(36.dp),
            contentPadding = PaddingValues(horizontal = 14.dp)
        ) {
            Text(selectLabel, maxLines = 1, softWrap = false)
        }
        if (showDownload) {
            ModelDownloadButton(onClick = onDownload, enabled = enabled, description = downloadDescription)
        }
        if (showReset) {
            ModelResetButton(onClick = onReset, enabled = enabled)
        }
    }
}

@Composable
private fun ModelDownloadButton(onClick: () -> Unit, enabled: Boolean, description: String) {
    Box(
        modifier = Modifier
            .padding(start = 8.dp)
            .size(36.dp)
            .clip(CircleShape)
            .background(
                if (enabled) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_download),
            contentDescription = null,
            tint = if (enabled) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            },
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun ModelResetButton(onClick: () -> Unit, enabled: Boolean) {
    Box(
        modifier = Modifier
            .padding(start = 8.dp)
            .widthIn(min = 52.dp)
            .height(28.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = stringResource(R.string.activity_model_settings_text_07),
            color = if (enabled) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun DemucsFtStemControl(
    stemLabel: String,
    value: String,
    selectLabel: String,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stemLabel,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = settingsPrimaryTextColor(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            TonalPillButton(
                onClick = onSelect,
                enabled = enabled,
                modifier = Modifier.padding(start = 12.dp).height(36.dp),
                contentPadding = PaddingValues(horizontal = 14.dp)
            ) {
                Text(selectLabel, maxLines = 1, softWrap = false)
            }
        }
        ValueField(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            SelectionContainer {
                Text(
                    text = value.substringBefore('\n'),
                    style = MaterialTheme.typography.bodySmall,
                    color = settingsSecondaryTextColor(),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.MiddleEllipsis
                )
            }
        }
    }
}

@Composable
private fun HelpLink(onClick: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
        Text(
            text = stringResource(R.string.tts_help),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.clickable(onClick = onClick)
        )
    }
}
