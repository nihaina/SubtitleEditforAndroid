package com.subtitleedit.feature.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.ui.components.AppAlertDialog
import com.subtitleedit.ui.components.AppToolScaffold
import com.subtitleedit.ui.settings.AsrMergeGapTile
import com.subtitleedit.ui.settings.AsrMergeMaxCharactersTile
import com.subtitleedit.ui.settings.AsrPunctuationSplitSettings
import com.subtitleedit.ui.settings.ModelSettingsGroup
import com.subtitleedit.ui.settings.SettingsTileCard
import com.subtitleedit.ui.settings.SettingsTileGroup
import com.subtitleedit.ui.settings.SettingsTileRow
import com.subtitleedit.ui.settings.SettingsTileSwitchRow
import com.subtitleedit.ui.settings.settingsOutlinedTextFieldColors
import com.subtitleedit.ui.settings.settingsPageBackground
import com.subtitleedit.ui.theme.AppSpacing
import com.subtitleedit.util.SettingsManager
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Qwen3AsrSettingsScreen(
    settingsManager: SettingsManager,
    forcedAlignmentAvailable: Boolean,
    refreshKey: Int,
    onNavigateBack: () -> Unit,
    onOpenVadSettings: () -> Unit,
    senseVoiceAvailable: Boolean = false,
) {
    val pager = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    val background = settingsPageBackground()
    AppToolScaffold(
        title = stringResource(R.string.qwen3_asr_settings_title),
        onBack = onNavigateBack,
        scrollable = false,
        imePadding = true,
        imePaddingContent = false,
        contentPadding = PaddingValues(0.dp),
        contentBackground = background,
        topBarContainerColor = background,
        topBarScrolledContainerColor = background,
    ) {
        PrimaryTabRow(selectedTabIndex = pager.currentPage, containerColor = background) {
            listOf(R.string.qwen3_asr_transcription_tab, R.string.qwen3_asr_hotwords).forEachIndexed { page, label ->
                Tab(
                    selected = pager.currentPage == page,
                    onClick = { scope.launch { pager.animateScrollToPage(page) } },
                    text = { Text(stringResource(label)) },
                )
            }
        }
        HorizontalPager(
            state = pager,
            beyondViewportPageCount = 1,
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth().weight(1f).testTag("qwen3-asr-settings-pager"),
        ) { page ->
            Column(
                modifier = Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(AppSpacing.Page),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.CardGap),
            ) {
                if (page == 0) {
                    Qwen3AsrTimelineSettings(
                        settingsManager = settingsManager,
                        forcedAlignmentAvailable = forcedAlignmentAvailable,
                        senseVoiceAvailable = senseVoiceAvailable,
                        refreshKey = refreshKey,
                        onOpenVadSettings = onOpenVadSettings,
                    )
                } else {
                    Qwen3AsrHotwordsSettings(settingsManager, refreshKey)
                }
            }
        }
    }
}

@Composable
private fun Qwen3AsrHotwordsSettings(settingsManager: SettingsManager, refreshKey: Int) {
    var enabled by remember(settingsManager, refreshKey) { mutableStateOf(settingsManager.isQwen3AsrHotwordsEnabled()) }
    var hotwords by remember(settingsManager, refreshKey) { mutableStateOf(settingsManager.getQwen3AsrHotwordsText()) }
    var showHelp by rememberSaveable { mutableStateOf(false) }

    SettingsTileGroup {
        SettingsTileSwitchRow(
            title = stringResource(R.string.qwen3_asr_use_hotwords),
            checked = enabled,
            onCheckedChange = {
                enabled = it
                settingsManager.setQwen3AsrHotwordsEnabled(it)
            },
        )
        SettingsTileCard(grouped = true) {
            OutlinedTextField(
                value = hotwords,
                onValueChange = {
                    hotwords = it
                    settingsManager.setQwen3AsrHotwordsText(it)
                },
                label = { Text(stringResource(R.string.qwen3_asr_hotwords)) },
                minLines = 4,
                maxLines = 8,
                colors = settingsOutlinedTextFieldColors(),
                modifier = Modifier.fillMaxWidth().testTag("qwen3-asr-hotwords-input"),
            )
            TextButton(onClick = { showHelp = true }, modifier = Modifier.align(Alignment.End)) {
                Text(
                    text = stringResource(R.string.qwen3_asr_hotwords_help),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
    if (showHelp) {
        AppAlertDialog(
            title = stringResource(R.string.qwen3_asr_hotwords_help_title),
            message = stringResource(R.string.qwen3_asr_hotwords_help_message),
            onConfirm = { showHelp = false },
            onDismiss = { showHelp = false },
        )
    }
}

@Composable
private fun Qwen3AsrTimelineSettings(
    settingsManager: SettingsManager,
    forcedAlignmentAvailable: Boolean,
    senseVoiceAvailable: Boolean,
    refreshKey: Int,
    onOpenVadSettings: () -> Unit,
) {
    val initial = remember(refreshKey) {
        val gap = ((settingsManager.getSpeechTokenTimestampMergeGapMs(SettingsManager.ASR_MODEL_QWEN3_ASR) + 25) / 50) * 50
        Qwen3AsrSettingsValues(
            useVadTimestamp = settingsManager.isAsrVadTimestampEnabled(SettingsManager.ASR_MODEL_QWEN3_ASR),
            dynamicPaddingEnabled = settingsManager.isSpeechVadDynamicPaddingEnabled(
                SettingsManager.ASR_MODEL_QWEN3_ASR
            ),
            forcedAlignment = forcedAlignmentAvailable && settingsManager.isSpeechTokenTimestampEnabled(
                SettingsManager.ASR_MODEL_QWEN3_ASR
            ),
            senseVoiceTimeline = settingsManager.isQwen3AsrSenseVoiceTimelineEnabled(),
            mergeSegments = settingsManager.isSpeechTokenTimestampMergeEnabled(
                SettingsManager.ASR_MODEL_QWEN3_ASR
            ),
            smartMerge = settingsManager.isSpeechTokenTimestampSmartMergeEnabled(
                SettingsManager.ASR_MODEL_QWEN3_ASR
            ),
            filterLongMerge = settingsManager.isSpeechTokenTimestampLongSegmentFilterEnabled(
                SettingsManager.ASR_MODEL_QWEN3_ASR
            ),
            punctuationSplit = settingsManager.isSpeechTokenTimestampPunctuationSplitEnabled(
                SettingsManager.ASR_MODEL_QWEN3_ASR
            ),
            splitPunctuation = settingsManager.getSpeechTokenTimestampSplitPunctuation(
                SettingsManager.ASR_MODEL_QWEN3_ASR
            ),
            maxCharacters = settingsManager.getSpeechTokenTimestampMergeMaxCharacters(
                SettingsManager.ASR_MODEL_QWEN3_ASR
            ),
            mergeGapMs = gap
        )
    }

    var useVadTimestamp by rememberSaveable(refreshKey) { mutableStateOf(initial.useVadTimestamp) }
    var dynamicPaddingEnabled by rememberSaveable(refreshKey) { mutableStateOf(initial.dynamicPaddingEnabled) }
    var forcedAlignment by rememberSaveable(refreshKey) { mutableStateOf(initial.forcedAlignment) }
    var senseVoiceTimeline by rememberSaveable(refreshKey) { mutableStateOf(initial.senseVoiceTimeline) }
    var mergeSegments by rememberSaveable(refreshKey) { mutableStateOf(initial.mergeSegments) }
    var smartMerge by rememberSaveable(refreshKey) { mutableStateOf(initial.smartMerge) }
    var filterLongMerge by rememberSaveable(refreshKey) { mutableStateOf(initial.filterLongMerge) }
    var punctuationSplit by rememberSaveable(refreshKey) { mutableStateOf(initial.punctuationSplit) }
    var splitPunctuation by rememberSaveable(refreshKey) { mutableStateOf(initial.splitPunctuation) }
    var maxCharacters by rememberSaveable(refreshKey) { mutableIntStateOf(initial.maxCharacters) }
    var mergeGapMs by rememberSaveable(refreshKey) { mutableIntStateOf(initial.mergeGapMs) }
    var mergeGapText by rememberSaveable(refreshKey) { mutableStateOf(initial.mergeGapMs.toString()) }

    val alignerEnabled = forcedAlignmentAvailable && forcedAlignment
    val mergeEnabled = alignerEnabled && mergeSegments
    val smartOptionsEnabled = mergeEnabled && smartMerge
    val maxCharactersEnabled = smartOptionsEnabled && filterLongMerge

    ModelSettingsGroup(
        title = stringResource(R.string.qwen3_asr_vad_title),
        description = stringResource(R.string.qwen3_asr_vad_hint),
    ) {
        SettingsTileSwitchRow(
            title = stringResource(R.string.qwen3_asr_vad_switch),
            checked = useVadTimestamp,
            onCheckedChange = { enabled ->
                useVadTimestamp = enabled
                settingsManager.setAsrVadTimestampEnabled(SettingsManager.ASR_MODEL_QWEN3_ASR, enabled)
                if (!enabled) {
                    forcedAlignment = forcedAlignmentAvailable &&
                        settingsManager.isSpeechTokenTimestampEnabled(SettingsManager.ASR_MODEL_QWEN3_ASR)
                    senseVoiceTimeline = settingsManager.isQwen3AsrSenseVoiceTimelineEnabled()
                }
            },
        )
        SettingsTileSwitchRow(
            title = stringResource(R.string.activity_speech_to_subtitle_settings_text_14),
            description = stringResource(R.string.activity_speech_to_subtitle_settings_text_15),
            checked = dynamicPaddingEnabled,
            onCheckedChange = { enabled ->
                dynamicPaddingEnabled = enabled
                settingsManager.setSpeechVadDynamicPaddingEnabled(enabled, SettingsManager.ASR_MODEL_QWEN3_ASR)
            },
        )
        if (useVadTimestamp) {
            SettingsTileRow(title = stringResource(R.string.asr_vad_settings_entry), onClick = onOpenVadSettings)
        }
    }

    if (!useVadTimestamp) {
        ModelSettingsGroup(title = stringResource(R.string.activity_speech_to_subtitle_settings_text_55)) {
            SettingsTileSwitchRow(
                title = stringResource(R.string.qwen3_asr_forced_alignment_switch),
                description = stringResource(R.string.qwen3_asr_forced_alignment_hint),
                checked = forcedAlignment,
                enabled = forcedAlignmentAvailable,
                onCheckedChange = { enabled ->
                    forcedAlignment = enabled
                    if (enabled) senseVoiceTimeline = false
                    settingsManager.setSpeechTokenTimestampEnabled(enabled, SettingsManager.ASR_MODEL_QWEN3_ASR)
                },
            )
            SettingsTileSwitchRow(
                title = stringResource(R.string.qwen3_asr_sensevoice_timeline_switch),
                description = stringResource(R.string.qwen3_asr_sensevoice_timeline_hint),
                checked = senseVoiceTimeline,
                enabled = senseVoiceAvailable || senseVoiceTimeline,
                onCheckedChange = { enabled ->
                    senseVoiceTimeline = enabled
                    if (enabled) forcedAlignment = false
                    settingsManager.setQwen3AsrSenseVoiceTimelineEnabled(enabled)
                },
            )
            if (!senseVoiceAvailable) {
                SettingsTileCard(grouped = true) {
                    Text(
                        text = stringResource(R.string.qwen3_asr_sensevoice_timeline_missing),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (!senseVoiceTimeline && !forcedAlignmentAvailable) {
                SettingsTileCard(grouped = true) {
                    Text(
                        text = stringResource(R.string.qwen3_asr_forced_alignment_missing),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (!senseVoiceTimeline) {
                SettingsTileSwitchRow(
                    title = stringResource(R.string.activity_speech_to_subtitle_settings_text_50),
                    description = stringResource(R.string.qwen3_asr_merge_hint),
                    checked = mergeSegments,
                    enabled = alignerEnabled,
                    onCheckedChange = { enabled ->
                        mergeSegments = enabled
                        settingsManager.setSpeechTokenTimestampMergeEnabled(enabled, SettingsManager.ASR_MODEL_QWEN3_ASR)
                    },
                )
                AsrMergeGapTile(
                    value = mergeGapMs,
                    valueText = mergeGapText,
                    enabled = mergeEnabled,
                    onValueChange = { value ->
                        val gap = ((value.roundToInt().coerceIn(0, 5000) + 25) / 50) * 50
                        mergeGapMs = gap
                        mergeGapText = gap.toString()
                        settingsManager.setSpeechTokenTimestampMergeGapMs(gap, SettingsManager.ASR_MODEL_QWEN3_ASR)
                    },
                    onTextChange = { input ->
                        mergeGapText = input
                        input.toIntOrNull()?.let { value ->
                            val snapped = ((value.coerceIn(0, 5000) + 25) / 50) * 50
                            mergeGapMs = snapped
                            if (input != snapped.toString()) {
                                mergeGapText = snapped.toString()
                            }
                            settingsManager.setSpeechTokenTimestampMergeGapMs(snapped, SettingsManager.ASR_MODEL_QWEN3_ASR)
                        }
                    },
                )
                SettingsTileSwitchRow(
                    title = stringResource(R.string.speech_merge_smart),
                    description = stringResource(R.string.speech_merge_smart_hint),
                    checked = smartMerge,
                    enabled = mergeEnabled,
                    onCheckedChange = { enabled ->
                        smartMerge = enabled
                        settingsManager.setSpeechTokenTimestampSmartMergeEnabled(enabled, SettingsManager.ASR_MODEL_QWEN3_ASR)
                    },
                )
                SettingsTileSwitchRow(
                    title = stringResource(R.string.speech_merge_filter_long),
                    checked = filterLongMerge,
                    enabled = smartOptionsEnabled,
                    onCheckedChange = { enabled ->
                        filterLongMerge = enabled
                        settingsManager.setSpeechTokenTimestampLongSegmentFilterEnabled(enabled, SettingsManager.ASR_MODEL_QWEN3_ASR)
                    },
                )
                AsrMergeMaxCharactersTile(
                    value = maxCharacters,
                    enabled = maxCharactersEnabled,
                    onValueChange = { value ->
                        val count = value.roundToInt().coerceIn(15, 50)
                        maxCharacters = count
                        settingsManager.setSpeechTokenTimestampMergeMaxCharacters(count, SettingsManager.ASR_MODEL_QWEN3_ASR)
                    },
                )
                AsrPunctuationSplitSettings(
                    checked = punctuationSplit,
                    selectedPunctuation = splitPunctuation,
                    enabled = smartOptionsEnabled,
                    onCheckedChange = { enabled ->
                        punctuationSplit = enabled
                        settingsManager.setSpeechTokenTimestampPunctuationSplitEnabled(enabled, SettingsManager.ASR_MODEL_QWEN3_ASR)
                    },
                    onPunctuationChange = { punctuation ->
                        splitPunctuation = punctuation
                        settingsManager.setSpeechTokenTimestampSplitPunctuation(punctuation, SettingsManager.ASR_MODEL_QWEN3_ASR)
                    },
                )
            }
        }
    }
}

private data class Qwen3AsrSettingsValues(
    val useVadTimestamp: Boolean,
    val dynamicPaddingEnabled: Boolean,
    val forcedAlignment: Boolean,
    val senseVoiceTimeline: Boolean,
    val mergeSegments: Boolean,
    val smartMerge: Boolean,
    val filterLongMerge: Boolean,
    val punctuationSplit: Boolean,
    val splitPunctuation: List<String>,
    val maxCharacters: Int,
    val mergeGapMs: Int
)
