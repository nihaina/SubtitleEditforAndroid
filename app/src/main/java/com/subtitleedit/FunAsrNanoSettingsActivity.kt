package com.subtitleedit

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.subtitleedit.feature.ui.Qwen3AsrSettingsScreen
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.TokenTimestampGenerator

class FunAsrNanoSettingsActivity : AppComposeActivity() {
    private var refreshKey by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = SettingsManager.getInstance(this)
        val npu = intent.getStringExtra(AsrSettingsNavigation.EXTRA_MODEL)?.let {
            it == AsrModelChoice.FUNASR_NPU.name
        } ?: settings.isFunAsrNpuEnabled()
        setContent {
            SubtitleEditComposeTheme {
                Qwen3AsrSettingsScreen(
                    settingsManager = settings,
                    forcedAlignmentAvailable = true,
                    funAsrNpu = npu,
                    senseVoiceAvailable = remember(refreshKey) {
                        TokenTimestampGenerator.isSenseVoiceConfigured(this@FunAsrNanoSettingsActivity)
                    },
                    refreshKey = refreshKey,
                    onNavigateBack = { onBackPressedDispatcher.onBackPressed() },
                    onOpenVadSettings = { startActivity(Intent(this, VadModelSettingsActivity::class.java)) },
                    modelType = SettingsManager.ASR_MODEL_FUNASR_NANO,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshKey++
    }
}
