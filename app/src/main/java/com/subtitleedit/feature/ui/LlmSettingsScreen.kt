package com.subtitleedit.feature.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.subtitleedit.R
import com.subtitleedit.localllm.GemmaDefaults
import com.subtitleedit.localllm.GemmaDefaults.MIN_BUDGET
import com.subtitleedit.localllm.GemmaDefaults.MIN_CONTEXT
import com.subtitleedit.ui.settings.ModelSettingsGroup
import com.subtitleedit.ui.settings.ModelSettingsHint
import com.subtitleedit.ui.settings.ModelSettingsScaffold
import com.subtitleedit.ui.settings.ModelSettingsSliderTile
import com.subtitleedit.ui.settings.SettingsTileCard
import com.subtitleedit.ui.settings.SettingsTileSwitchRow
import com.subtitleedit.ui.settings.settingsOutlinedTextFieldColors
import com.subtitleedit.util.SettingsManager
import kotlin.math.roundToInt

@Composable
fun LlmSettingsScreen(
    settingsManager: SettingsManager,
    onNavigateBack: () -> Unit
) {
    val useNpu = settingsManager.isLlmNpuEnabled()
    val maxContext = settingsManager.getLlmMaxContextSize()
    var preferGpu by remember { mutableStateOf(settingsManager.isLlmGpuPreferred()) }
    var enableMtp by remember { mutableStateOf(settingsManager.isLlmMtpEnabled()) }
    var autoCompact by remember { mutableStateOf(settingsManager.isLlmAutoCompactEnabled()) }
    var contextSize by remember { mutableIntStateOf(settingsManager.getLlmContextSize()) }
    var thinkingBudget by remember { mutableIntStateOf(settingsManager.getLlmThinkingBudget()) }
    var temperature by remember { mutableFloatStateOf(settingsManager.getLlmTemperature()) }
    var topK by remember { mutableIntStateOf(settingsManager.getLlmTopK()) }
    var topP by remember { mutableFloatStateOf(settingsManager.getLlmTopP()) }
    var repetitionPenalty by remember {
        mutableFloatStateOf(settingsManager.getLlmRepetitionPenalty())
    }
    var contextText by remember(contextSize) { mutableStateOf(contextSize.toString()) }
    var budgetText by remember(thinkingBudget) { mutableStateOf(thinkingBudget.toString()) }

    ModelSettingsScaffold(
        title = stringResource(R.string.llm_settings_title),
        onBack = onNavigateBack,
    ) {
        ModelSettingsGroup(title = stringResource(R.string.llm_settings_section)) {
            if (!useNpu) {
                SettingsTileSwitchRow(
                    title = stringResource(R.string.llm_settings_gpu_title),
                    description = stringResource(R.string.llm_settings_gpu_hint),
                    checked = preferGpu,
                    onCheckedChange = {
                        preferGpu = it
                        settingsManager.setLlmGpuPreferred(it)
                    },
                )
                SettingsTileSwitchRow(
                    title = stringResource(R.string.llm_settings_mtp_title),
                    description = stringResource(R.string.llm_settings_mtp_hint),
                    enabled = preferGpu,
                    checked = preferGpu && enableMtp,
                    onCheckedChange = {
                        enableMtp = it
                        settingsManager.setLlmMtpEnabled(it)
                    },
                )
            }
            SettingsTileCard(grouped = true) {
                OutlinedTextField(
                    value = contextText,
                    onValueChange = { value ->
                        val digits = value.filter(Char::isDigit)
                        contextText = digits
                        digits.toIntOrNull()?.takeIf { it in MIN_CONTEXT..maxContext }?.let { newSize ->
                            val oldSize = contextSize
                            val scaledBudget = if (oldSize > 0) {
                                (thinkingBudget.toLong() * newSize / oldSize).toInt()
                            } else {
                                newSize / 4
                            }
                            contextSize = newSize
                            thinkingBudget = scaledBudget.coerceIn(MIN_BUDGET, newSize)
                            budgetText = thinkingBudget.toString()
                            settingsManager.setLlmContextSize(newSize)
                            settingsManager.setLlmThinkingBudget(thinkingBudget)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.llm_settings_context_size)) },
                    isError = useNpu && (contextText.toIntOrNull() ?: 0) !in MIN_CONTEXT..maxContext,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = settingsOutlinedTextFieldColors(),
                )
                ModelSettingsHint(
                    if (useNpu) stringResource(R.string.llm_settings_npu_context_hint, maxContext)
                    else stringResource(R.string.llm_settings_context_size_hint)
                )
            }

            SettingsTileSwitchRow(
                title = stringResource(R.string.llm_settings_auto_compact_title),
                description = stringResource(R.string.llm_settings_auto_compact_hint),
                checked = autoCompact,
                onCheckedChange = {
                    autoCompact = it
                    settingsManager.setLlmAutoCompactEnabled(it)
                },
            )

            SettingsTileCard(grouped = true) {
                OutlinedTextField(
                    value = budgetText,
                    onValueChange = { value ->
                        val digits = value.filter(Char::isDigit)
                        budgetText = digits
                        digits.toIntOrNull()?.let { newBudget ->
                            val bounded = newBudget.coerceIn(MIN_BUDGET, contextSize)
                            thinkingBudget = bounded
                            budgetText = bounded.toString()
                            settingsManager.setLlmThinkingBudget(bounded)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.llm_settings_thinking_budget)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = settingsOutlinedTextFieldColors(),
                )
                ModelSettingsHint(stringResource(R.string.llm_settings_thinking_budget_hint))
            }

            ModelSettingsSliderTile(
                title = stringResource(R.string.llm_settings_temperature),
                value = temperature,
                valueRange = 0f..2f,
                valueLabel = "%.2f".format(temperature),
                onValueChange = {
                    temperature = (it * 100).roundToInt() / 100f
                    settingsManager.setLlmTemperature(temperature)
                }
            )
            ModelSettingsSliderTile(
                title = stringResource(R.string.llm_settings_top_k),
                value = topK.toFloat(),
                valueRange = GemmaDefaults.MIN_TOP_K.toFloat()..GemmaDefaults.MAX_TOP_K.toFloat(),
                valueLabel = topK.toString(),
                onValueChange = {
                    topK = it.roundToInt()
                    settingsManager.setLlmTopK(topK)
                },
            )
            ModelSettingsSliderTile(
                title = stringResource(R.string.llm_settings_top_p),
                value = topP,
                valueRange = 0f..1f,
                valueLabel = "%.2f".format(topP),
                onValueChange = {
                    topP = (it * 100).roundToInt() / 100f
                    settingsManager.setLlmTopP(topP)
                },
                description = if (topP >= 1f) stringResource(R.string.llm_settings_disabled) else null
            )
            ModelSettingsSliderTile(
                title = stringResource(R.string.llm_settings_repetition_penalty),
                value = repetitionPenalty,
                valueRange = 1f..2f,
                valueLabel = "%.2f".format(repetitionPenalty),
                onValueChange = {
                    repetitionPenalty = (it * 100).roundToInt() / 100f
                    settingsManager.setLlmRepetitionPenalty(repetitionPenalty)
                },
                description = if (repetitionPenalty <= 1f) {
                    stringResource(R.string.llm_settings_disabled)
                } else null
            )
        }
        TextButton(onClick = {
            settingsManager.resetLlmGenerationSettings()
            preferGpu = settingsManager.isLlmGpuPreferred()
            enableMtp = settingsManager.isLlmMtpEnabled()
            autoCompact = settingsManager.isLlmAutoCompactEnabled()
            contextSize = settingsManager.getLlmContextSize()
            contextText = contextSize.toString()
            thinkingBudget = settingsManager.getLlmThinkingBudget()
            budgetText = thinkingBudget.toString()
            temperature = settingsManager.getLlmTemperature()
            topK = settingsManager.getLlmTopK()
            topP = settingsManager.getLlmTopP()
            repetitionPenalty = settingsManager.getLlmRepetitionPenalty()
        }) {
            Text(stringResource(R.string.llm_settings_restore_defaults))
        }
    }
}
