package com.subtitleedit

import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import com.subtitleedit.online.BrowserScreen
import com.subtitleedit.online.BrowserTheme
import com.subtitleedit.online.OnlineBrowser
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme

class OnlineBrowserActivity : AppComposeActivity() {
    internal lateinit var browser: OnlineBrowser
        private set
    private val file = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        browser.completePicker(listOfNotNull(it))
    }
    private val files = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        browser.completePicker(it)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        browser = OnlineBrowser(this)
        browser.pickFiles = { multiple, types ->
            try {
                if (multiple) files.launch(types) else file.launch(types)
            } catch (_: android.content.ActivityNotFoundException) {
                browser.completePicker(emptyList())
            }
        }
        browser.start()
        setContent {
            val privateTab = browser.isPrivate
            val dark = privateTab || when (browser.options.theme) {
                BrowserTheme.SYSTEM -> isSystemInDarkTheme()
                BrowserTheme.LIGHT -> false
                BrowserTheme.DARK -> true
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            SubtitleEditComposeTheme(darkTheme = dark) { BrowserScreen(this, browser) }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (::browser.isInitialized && browser.volume.handle(event)) || super.dispatchKeyEvent(event)

    override fun onStop() {
        browser.tabs.save()
        super.onStop()
    }

    override fun onDestroy() {
        browser.dispose()
        super.onDestroy()
    }
}
