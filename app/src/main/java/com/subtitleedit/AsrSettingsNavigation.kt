package com.subtitleedit

import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.subtitleedit.util.OverwritingToast
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.SettingsManager

internal object AsrSettingsNavigation {
    const val EXTRA_MODEL = "asr_settings_model"

    fun open(context: Context, model: AsrModelChoice = AsrModelChoice.current(SettingsManager.getInstance(context))) {
        val destination = when (model.type) {
            SettingsManager.ASR_MODEL_SENSEVOICE -> SenseVoiceSettingsActivity::class.java
            SettingsManager.ASR_MODEL_HAAS -> HaasSettingsActivity::class.java
            SettingsManager.ASR_MODEL_PARAKEET_TDT,
            SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> ParakeetSettingsActivity::class.java
            SettingsManager.ASR_MODEL_QWEN3_ASR -> Qwen3AsrSettingsActivity::class.java
            SettingsManager.ASR_MODEL_FUNASR_NANO -> FunAsrNanoSettingsActivity::class.java
            SettingsManager.ASR_MODEL_WHISPER -> WhisperSettingsActivity::class.java
            else -> null
        }
        if (destination == null) {
            OverwritingToast.makeText(
                context,
                context.getString(R.string.asr_settings_no_configuration_page),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            context.startActivity(Intent(context, destination).putExtra(EXTRA_MODEL, model.name))
        }
    }
}
