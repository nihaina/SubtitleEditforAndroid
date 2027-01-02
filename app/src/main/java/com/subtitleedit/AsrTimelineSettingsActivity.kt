package com.subtitleedit

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.subtitleedit.ui.settings.AsrTimelineSettingsScreen
import com.subtitleedit.ui.settings.ParakeetHotwordsSettings
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager

abstract class AsrTimelineSettingsActivity : AppComposeActivity() {

    protected abstract val defaultModel: AsrModelChoice
    private val model by lazy {
        val name = intent.getStringExtra(AsrSettingsNavigation.EXTRA_MODEL)
        AsrModelChoice.entries.firstOrNull { it.name == name } ?: defaultModel
    }
    protected abstract val modelName: String

    private val viewModel: AsrTimelineSettingsViewModel by viewModels {
        viewModelFactory {
            initializer { AsrTimelineSettingsViewModel(checkNotNull(this[APPLICATION_KEY]), model) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            val state by viewModel.state.collectAsState()
            SubtitleEditComposeTheme {
                AsrTimelineSettingsScreen(
                    title = stringResource(R.string.asr_timeline_settings_title, modelName),
                    state = state,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onOpenVadSettings = {
                        startActivity(Intent(this, VadModelSettingsActivity::class.java))
                    },
                    onUseVadTimestampChanged = viewModel::setUseVadTimestamp,
                    onDynamicPaddingEnabledChanged = viewModel::setDynamicPaddingEnabled,
                    onFixedSegmentSecondsChanged = viewModel::setFixedSegmentSeconds,
                    onFixedSegmentSecondsTextChanged = viewModel::setFixedSegmentSecondsText,
                    onFixedVadSegmentationChanged = viewModel::setFixedVadSegmentation,
                    onTokenTimestampEnabledChanged = viewModel::setTokenTimestampEnabled,
                    onTokenTimestampMergeChanged = viewModel::setTokenTimestampMerge,
                    onSmartMergeChanged = viewModel::setSmartMerge,
                    onFilterLongMergeChanged = viewModel::setFilterLongMerge,
                    onPunctuationSplitChanged = viewModel::setPunctuationSplit,
                    onSplitPunctuationChanged = viewModel::setSplitPunctuation,
                    onMergeMaxCharactersChanged = viewModel::setMergeMaxCharacters,
                    onMergeGapChanged = viewModel::setMergeGap,
                    onMergeGapTextChanged = viewModel::setMergeGapText,
                    onJapaneseHybridChanged = if (model == AsrModelChoice.PARAKEET_CTC) {
                        viewModel::setJapaneseHybrid
                    } else null,
                    onParallelRecognitionEnabledChanged = if (model.type == SettingsManager.ASR_MODEL_SENSEVOICE) {
                        viewModel::setParallelRecognitionEnabled
                    } else {
                        null
                    },
                    modelOptions = {
                        if (model == AsrModelChoice.PARAKEET_TDT) {
                            ParakeetHotwordsSettings(SettingsManager.getInstance(this))
                        }
                    },
                )
            }
        }
    }
}

class SenseVoiceSettingsActivity : AsrTimelineSettingsActivity() {
    override val defaultModel get() = AsrModelChoice.current(SettingsManager.getInstance(this), SettingsManager.ASR_MODEL_SENSEVOICE)
    override val modelName = "SenseVoice"
}

class HaasSettingsActivity : AsrTimelineSettingsActivity() {
    override val defaultModel = AsrModelChoice.HAAS
    override val modelName = "Haas-ja-v1.0"
}

class ParakeetSettingsActivity : AsrTimelineSettingsActivity() {
    override val defaultModel get() = if (SettingsManager.getInstance(this).getAsrModelType() == SettingsManager.ASR_MODEL_PARAKEET_CTC_JA) {
        AsrModelChoice.PARAKEET_CTC
    } else AsrModelChoice.PARAKEET_TDT
    override val modelName = "Parakeet"
}
