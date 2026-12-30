package com.subtitleedit

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.subtitleedit.ui.settings.PageTranslationSettingsScreen
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme

class PageTranslationSettingsActivity : AppComposeActivity() {
    private val viewModel: PageTranslationSettingsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            val state by viewModel.state.collectAsState()
            SubtitleEditComposeTheme {
                PageTranslationSettingsScreen(
                    state = state,
                    onEngineChanged = viewModel::selectEngine,
                    onSourceChanged = viewModel::selectSource,
                    onTargetChanged = viewModel::selectTarget,
                    onBaiduAppIdChanged = viewModel::setBaiduAppId,
                    onBaiduSecretKeyChanged = viewModel::setBaiduSecretKey,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onOpenModels = { startActivity(Intent(this, ModelManagementActivity::class.java)) },
                )
            }
        }
    }
}
