package com.subtitleedit.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.subtitleedit.PageTranslationSettingsState
import com.subtitleedit.R
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.ui.components.AppOptionSelector
import com.subtitleedit.ui.components.AppToolScaffold

@Composable
private fun PageTranslationLanguage.displayName(): String = when (this) {
    PageTranslationLanguage.CHINESE -> stringResource(R.string.page_translation_chinese)
    PageTranslationLanguage.TRADITIONAL_CHINESE -> stringResource(R.string.page_translation_traditional_chinese)
    PageTranslationLanguage.JAPANESE -> stringResource(R.string.page_translation_japanese)
    PageTranslationLanguage.ENGLISH -> stringResource(R.string.page_translation_english)
    else -> toLocale().getDisplayLanguage(LocalConfiguration.current.locales[0])
}

@Composable
internal fun PageTranslationSettingsScreen(
    state: PageTranslationSettingsState,
    onEngineChanged: (PageTranslationEngine) -> Unit,
    onSourceChanged: (PageTranslationLanguage?) -> Unit,
    onTargetChanged: (PageTranslationLanguage) -> Unit,
    onBaiduAppIdChanged: (String) -> Unit,
    onBaiduSecretKeyChanged: (String) -> Unit,
    onBack: () -> Unit,
) {
    val engineOptions = listOf(
        AppOption(PageTranslationEngine.GOOGLE, stringResource(R.string.page_translation_engine_google)),
        AppOption(PageTranslationEngine.BAIDU, stringResource(R.string.page_translation_engine_baidu)),
    )
    val languages = state.options.engine.languages.map { AppOption(it, it.displayName()) }.sortedBy { it.label }
    val sourceOptions = listOf(AppOption<PageTranslationLanguage?>(null, stringResource(R.string.page_translation_auto))) +
        languages.map { AppOption<PageTranslationLanguage?>(it.id, it.label) }
    AppToolScaffold(
        title = stringResource(R.string.page_translation),
        onBack = onBack,
        imePadding = true,
        contentBackground = settingsPageBackground(),
        topBarContainerColor = settingsPageBackground(),
        topBarScrolledContainerColor = settingsPageBackground(),
    ) {
        SettingsTileSection(
            subtitle = stringResource(R.string.page_translation_description),
        ) {
            AppOptionSelector(
                label = stringResource(R.string.page_translation_engine),
                value = engineOptions.first { it.id == state.options.engine },
                options = engineOptions,
                onSelected = onEngineChanged,
            )
            AppOptionSelector(
                label = stringResource(R.string.page_translation_source),
                value = sourceOptions.firstOrNull { it.id == state.options.source },
                options = sourceOptions,
                onSelected = onSourceChanged,
            )
            AppOptionSelector(
                label = stringResource(R.string.page_translation_target),
                value = languages.firstOrNull { it.id == state.options.target },
                options = languages,
                onSelected = onTargetChanged,
            )
        }

        if (state.options.engine == PageTranslationEngine.BAIDU) {
            SettingsTileSection(
                title = stringResource(R.string.page_translation_baidu_settings),
                subtitle = stringResource(R.string.page_translation_baidu_description),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = state.baiduAppId,
                        onValueChange = onBaiduAppIdChanged,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(stringResource(R.string.page_translation_baidu_app_id)) },
                        colors = settingsOutlinedTextFieldColors(),
                    )
                    OutlinedTextField(
                        value = state.baiduSecretKey,
                        onValueChange = onBaiduSecretKeyChanged,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(stringResource(R.string.page_translation_baidu_secret_key)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(),
                        colors = settingsOutlinedTextFieldColors(),
                    )
                    if (state.baiduAppId.isBlank() || state.baiduSecretKey.isBlank()) {
                        Text(
                            stringResource(R.string.page_translation_baidu_credentials_required),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        Text(
            text = stringResource(
                if (state.options.engine == PageTranslationEngine.GOOGLE) {
                    R.string.page_translation_google_disclaimer
                } else R.string.page_translation_baidu_disclaimer
            ),
            modifier = Modifier.padding(horizontal = 4.dp),
            color = settingsSecondaryTextColor(),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
