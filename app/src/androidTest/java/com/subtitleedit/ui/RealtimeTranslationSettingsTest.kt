package com.subtitleedit.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.R
import com.subtitleedit.RealtimeSubtitleActivity
import com.subtitleedit.player.RealtimeSubtitlePreferences
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.util.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealtimeTranslationSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<RealtimeSubtitleActivity>()

    @Test fun switchesEnginesWithoutChangingQuickTranslationSettings() {
        val activity = compose.activity
        assumeTrue(activity.packageName.endsWith(".ci"))
        val settings = SettingsManager.getInstance(activity)
        val prefs = RealtimeSubtitlePreferences(activity)
        val original = prefs.translation
        val quick = settings.getPageTranslationOptions()
        fun node(id: Int) = compose.onNodeWithText(activity.getString(id))
        try {
            val follow = activity.getString(R.string.realtime_subtitle_follow_engine, activity.getString(quick.engine.label))
            compose.onNodeWithText(follow).performScrollTo().performClick()
            node(R.string.page_translation_engine_baidu).performClick()
            node(R.string.realtime_subtitle_translate).performScrollTo().assertIsOff().performClick()
            node(R.string.page_translation_baidu_credentials_required).performScrollTo().assertIsDisplayed()
            node(R.string.realtime_subtitle_bilingual).performScrollTo().assertIsOn().performClick()
            assertEquals(false, prefs.translation.bilingual)
            assertEquals(PageTranslationEngine.BAIDU, prefs.translation.engine)
            node(R.string.page_translation_engine_baidu).performScrollTo().performClick()
            node(R.string.page_translation_engine_google_name).performClick()
            node(R.string.page_translation_baidu_credentials_required).assertDoesNotExist()
            node(R.string.page_translation).performScrollTo().assertIsDisplayed()
            assertEquals("快速翻译设置", activity.getString(R.string.page_translation))
            assertEquals(quick, settings.getPageTranslationOptions())
        } finally {
            prefs.translation = original
        }
    }
}
