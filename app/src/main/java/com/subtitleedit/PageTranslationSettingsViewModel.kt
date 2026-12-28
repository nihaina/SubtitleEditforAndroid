package com.subtitleedit

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.util.SettingsManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class PageTranslationSettingsState(
    val options: PageTranslationOptions,
    val baiduAppId: String = "",
    val baiduSecretKey: String = "",
)

internal class PageTranslationSettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = SettingsManager.getInstance(application)
    private val mutableState = MutableStateFlow(
        PageTranslationSettingsState(
            options = settings.getPageTranslationOptions(),
            baiduAppId = settings.getPageTranslationBaiduAppId(),
            baiduSecretKey = settings.getPageTranslationBaiduSecretKey(),
        )
    )
    val state = mutableState.asStateFlow()

    fun selectEngine(engine: PageTranslationEngine) = saveOptions(state.value.options.copy(engine = engine))

    fun selectSource(language: PageTranslationLanguage?) = saveOptions(state.value.options.copy(source = language))

    fun selectTarget(language: PageTranslationLanguage) = saveOptions(state.value.options.copy(target = language))

    fun setBaiduAppId(value: String) {
        settings.setPageTranslationBaiduCredentials(value, state.value.baiduSecretKey)
        mutableState.update { it.copy(baiduAppId = value) }
    }

    fun setBaiduSecretKey(value: String) {
        settings.setPageTranslationBaiduCredentials(state.value.baiduAppId, value)
        mutableState.update { it.copy(baiduSecretKey = value) }
    }

    private fun saveOptions(options: PageTranslationOptions) {
        val selection = options.normalized()
        settings.setPageTranslationOptions(selection)
        mutableState.update { it.copy(options = selection) }
    }
}
