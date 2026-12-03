package com.subtitleedit

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity

abstract class AppComposeActivity : AppCompatActivity() {
    private var nightMode = Configuration.UI_MODE_NIGHT_UNDEFINED

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_SubtitleEditforAndroid_Compose)
        super.onCreate(savedInstanceState)
        nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        enableEdgeToEdge()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val updatedNightMode = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (updatedNightMode != nightMode) {
            nightMode = updatedNightMode
            // AppCompat can update Activity resources without dispatching to the Compose view.
            window.decorView.dispatchConfigurationChanged(newConfig)
        }
    }

    protected fun navigateBack() {
        onBackPressedDispatcher.onBackPressed()
    }
}
