package com.subtitleedit.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import com.subtitleedit.R
import com.subtitleedit.util.SettingsManager

@Composable
internal fun ParakeetHotwordsSettings(settings: SettingsManager) {
    var enabled by remember(settings) { mutableStateOf(settings.isSpeechHotwordsEnabled()) }
    var draft by rememberSaveable { mutableStateOf(settings.getSpeechHotwords()) }
    var score by remember(settings) { mutableFloatStateOf(settings.getSpeechHotwordsScore()) }
    ModelSettingsGroup(title = stringResource(R.string.qwen3_asr_hotwords)) {
        SettingsTileSwitchRow(
            title = stringResource(R.string.qwen3_asr_use_hotwords),
            checked = enabled,
            onCheckedChange = {
                enabled = it
                settings.setSpeechHotwordsEnabled(it)
            },
        )
        SettingsTileCard(grouped = true) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text(stringResource(R.string.parakeet_hotwords_format_hint)) },
                minLines = 3,
                colors = settingsOutlinedTextFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                onClick = { settings.setSpeechHotwords(draft) },
                modifier = Modifier.align(Alignment.End),
            ) { Text(stringResource(R.string.parakeet_hotwords_save)) }
        }
        ModelSettingsSliderTile(
            title = stringResource(R.string.parakeet_hotwords_score),
            value = score,
            valueLabel = String.format(LocalLocale.current.platformLocale, "%.1f", score),
            onValueChange = {
                score = it
                settings.setSpeechHotwordsScore(it)
            },
            valueRange = 0.5f..5f,
            steps = 44,
        )
    }
}
