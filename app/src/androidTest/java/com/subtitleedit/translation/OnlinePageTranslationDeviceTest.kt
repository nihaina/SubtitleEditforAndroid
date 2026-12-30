package com.subtitleedit.translation

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.PageTranslationSettingsViewModel
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.realtime.CaptionTranslationRequest
import com.subtitleedit.util.realtime.RealtimeCaption
import com.subtitleedit.util.realtime.RealtimeCaptionTranslation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnlinePageTranslationDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test fun baiduConfigurationPersistsSeparatelyFromGeneralSettings() {
        assumeTrue(app.packageName.endsWith(".ci"))
        val settings = SettingsManager.getInstance(app)
        val original = settings.getPageTranslationOptions()
        val appId = settings.getPageTranslationBaiduAppId()
        val secretKey = settings.getPageTranslationBaiduSecretKey()
        try {
            val model = PageTranslationSettingsViewModel(app)
            model.selectEngine(PageTranslationEngine.BAIDU)
            model.setBaiduAppId(" demo-id ")
            model.setBaiduSecretKey(" demo-key ")
            val fresh = PageTranslationSettingsViewModel(app)
            assertEquals(PageTranslationEngine.BAIDU, fresh.state.value.options.engine)
            assertEquals("demo-id", fresh.state.value.baiduAppId)
            assertEquals("demo-key", fresh.state.value.baiduSecretKey)
            val snapshot = settings.exportSettingsSnapshot()
            assertEquals("baidu", snapshot["page_translation_engine"])
            assertFalse(snapshot.containsValue("demo-key"))
            fresh.selectEngine(PageTranslationEngine.GOOGLE)
            assertEquals("demo-key", settings.getPageTranslationBaiduSecretKey())
        } finally {
            settings.setPageTranslationBaiduCredentials(appId, secretKey)
            settings.setPageTranslationOptions(original)
        }
    }

    @Test fun googleTranslatesAnAutomaticCaptionWithoutRecordingAudio() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineTranslationSmoke") == "true")
        val result = CompletableDeferred<RealtimeCaption>()
        val stream = RealtimeCaptionTranslation(
            scope = this,
            translate = { text, options, _ ->
                OnlinePageTranslation.translateCaption(app, text,
                    PageTranslationOptions(options.source, options.target, options.engine as PageTranslationEngine))
            },
            publish = { _, line -> if (line.translated != null) result.complete(line) },
            report = { result.completeExceptionally(AssertionError(it.name)) },
        )
        val sample = "The train will arrive at the station in ten minutes."
        stream.accept(sample, true, CaptionTranslationRequest())
        val caption = withTimeout(8_000) { result.await() }
        assertEquals(sample, caption.original)
        assertTrue(caption.display(true, true).startsWith("$sample\n"))
        assertTrue(caption.display(true, false).any { it in '一'..'龥' })
    }

    @Test fun liveGooglePreviewTranslatesASampleName() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineTranslationSmoke") == "true")
        OnlinePageTranslation.openPreview(app, PageTranslationOptions(), Locale.ENGLISH).use { session ->
            val name = "The train arrives at the station every morning.txt"
            var preview: String? = null
            val result = DirectoryNamePreviewer().preview(
                listOf(DirectoryTranslationEntry("/example", name, false)), session.plan, session,
            ) { _, translated -> preview = translated }
            assertNull(result.issue)
            assertFalse(result.hasFailures)
            assertTrue(preview?.endsWith(".txt") == true && preview != name)
        }
    }
}
