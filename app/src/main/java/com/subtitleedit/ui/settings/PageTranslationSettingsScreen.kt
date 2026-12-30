package com.subtitleedit.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.subtitleedit.PageTranslationSettingsState
import com.subtitleedit.R
import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.translation.TranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.ui.components.AppOption
import com.subtitleedit.ui.components.AppOptionSelector
import com.subtitleedit.ui.components.AppToolScaffold
import com.subtitleedit.util.realtime.GemmaCaptionTranslator
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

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
    onEngineChanged: (TranslationEngine) -> Unit,
    onSourceChanged: (PageTranslationLanguage?) -> Unit,
    onTargetChanged: (PageTranslationLanguage) -> Unit,
    onBaiduAppIdChanged: (String) -> Unit,
    onBaiduSecretKeyChanged: (String) -> Unit,
    onBack: () -> Unit,
    onOpenModels: () -> Unit = {},
) {
    val engineOptions = TranslationEngine.entries.map { engine ->
        AppOption(engine, stringResource(if (engine == PageTranslationEngine.GOOGLE) {
            R.string.page_translation_engine_google
        } else engine.label))
    }
    val selected = engineOptions.first { it.id == state.options.engine }
    val gemma = selected.id as? GemmaCaptionEngine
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
                value = if (gemma == null) selected else selected.copy(
                    label = stringResource(R.string.realtime_subtitle_gemma_selected, gemma.name),
                ),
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

        if (gemma != null) {
            // Checking local file availability never opens the inference engine.
            val app = LocalContext.current.applicationContext
            val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
            val issue by produceState<Int?>(null, gemma, lifecycle) {
                if (lifecycle == androidx.lifecycle.Lifecycle.State.RESUMED) {
                    value = GemmaCaptionTranslator(app).issue(gemma)
                }
            }
            issue?.let { message ->
                Text(stringResource(message), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 4.dp))
            }
            TextButton(onClick = onOpenModels, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.realtime_subtitle_open_model_management))
            }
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
                when (state.options.engine) {
                    PageTranslationEngine.GOOGLE -> R.string.page_translation_google_disclaimer
                    PageTranslationEngine.BAIDU -> R.string.page_translation_baidu_disclaimer
                    is GemmaCaptionEngine -> R.string.page_translation_gemma_notice
                }
            ),
            modifier = Modifier.padding(horizontal = 4.dp),
            color = settingsSecondaryTextColor(),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
