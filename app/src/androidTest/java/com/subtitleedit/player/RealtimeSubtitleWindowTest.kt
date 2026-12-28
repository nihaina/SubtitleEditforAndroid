package com.subtitleedit.player

import android.content.Context
import android.graphics.Bitmap
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.descendants
import androidx.core.view.drawToBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.subtitleedit.R
import com.subtitleedit.ToolsActivity
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.realtime.RealtimeTranscript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RealtimeSubtitleWindowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun flushedVadBoundsCanBeExportedToTheSelectedSoftwareDirectory() {
        val settings = SettingsManager.getInstance(context)
        val original = settings.getSoftwareDirectory()
        val directory = File(context.cacheDir, "字幕测试-${System.nanoTime()}")
        // Use a low threshold to hold a synthetic signal open until stop, without a microphone.
        val config = SileroVadModelConfig(model = "silero_vad.onnx", threshold = 0.000001f)
        val vad = Vad(context.assets, VadModelConfig(sileroVadModelConfig = config))
        try {
            ModelDirectoryManager.setSoftwareDirectory(directory)
            repeat(8) {
                vad.acceptWaveform(FloatArray(2048) { (it % 128 - 64) / 128f })
            }
            assertTrue(vad.empty())
            vad.flush()
            assertFalse(vad.empty())
            val segment = vad.front()
            val transcript = RealtimeTranscript()
            transcript.append(segment.start, segment.samples.size, "最后一段")
            val output = transcript.save(settings.getSoftwareDirectory(), includeTimes = true)
            assertEquals(File(directory, "streaming"), output.parentFile)
            assertEquals("txt", output.extension)
            val line = output.readLines().single()
            assertTrue(line, line.startsWith("[00:00:00.") && line.endsWith("] 最后一段"))
            val plain = transcript.save(settings.getSoftwareDirectory(), includeTimes = false)
            assertEquals(listOf("最后一段"), plain.readLines())
            assertEquals(line, output.readLines().single())
        } finally {
            ModelDirectoryManager.setSoftwareDirectory(original)
            vad.release()
            directory.deleteRecursively()
        }
    }

    @Test fun appearanceAndLanguageAreDraftsUntilConfirmed() {
        val initial = RealtimeSubtitleOptions()
        var saved = initial
        var cancelled = false
        instrumentation.runOnMainSync {
            fun sheet(page: RealtimeSubtitleSettingsPage) =
                RealtimeSubtitleSettingsSheet(context, page, saved, { cancelled = true }) { saved = it }

            val appearance = sheet(RealtimeSubtitleSettingsPage.APPEARANCE)
            val sliders = appearance.descendants.filterIsInstance<SeekBar>().toList()
            val preview = appearance.label(R.string.realtime_subtitle_preview)
            val oldSize = preview.textSize
            sliders.first().progress = sliders.first().max
            sliders.last().progress = 35
            assertTrue(preview.textSize > oldSize)
            assertEquals(initial, saved)
            appearance.label(R.string.cancel).performClick()
            assertTrue(cancelled)
            assertEquals(initial, saved)
            val edit = sheet(RealtimeSubtitleSettingsPage.APPEARANCE)
            edit.descendants.filterIsInstance<SeekBar>().last().progress = 70
            edit.label(R.string.realtime_subtitle_ok).performClick()
            assertEquals(initial.copy(opacity = 70), saved)

            val languages = sheet(RealtimeSubtitleSettingsPage.LANGUAGE)
            val rows = languages.descendants.filterIsInstance<RadioButton>().toList()
            assertEquals(AsrLanguageCatalog.senseVoiceOptions.map { it.label }, rows.map { it.text.toString() })
            rows.single { it.text == "日语" }.performClick()
            assertEquals("auto", saved.language.id)
            languages.label(R.string.realtime_subtitle_ok).performClick()
            assertEquals("ja", saved.language.id)
            assertEquals(70, saved.opacity)
            val reopen = sheet(RealtimeSubtitleSettingsPage.LANGUAGE)
            assertEquals("日语", reopen.descendants.filterIsInstance<RadioButton>().single { it.isChecked }.text)
        }
    }

    @Test fun preferencesRoundTripAndRejectUnsupportedLanguage() {
        val file = "realtime-test-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(file, 0)
        try {
            val store = RealtimeSubtitlePreferences(prefs)
            val options = RealtimeSubtitleOptions(19, 65, AsrLanguageCatalog.senseVoiceOptions.last(), includeTimes = true)
            store.options = options
            val placement = RealtimeWindowPlacement(0.3f, 0.4f, 245, 178)
            store.placement = placement
            assertEquals(options, RealtimeSubtitlePreferences(prefs).options)
            assertEquals(placement, RealtimeSubtitlePreferences(prefs).placement)
            prefs.edit().putString("language", "fr").putInt("font_size", -1).putInt("opacity", 500).apply()
            assertEquals(RealtimeSubtitleOptions(opacity = 100, includeTimes = true), store.options)
        } finally {
            context.deleteSharedPreferences(file)
        }
    }

    @Test fun longUtteranceKeepsTheLatestLinesVisible() {
        instrumentation.runOnMainSync {
            val caption = PlayerOverlayCaptionView(context, compact = true, followLatest = true)
            caption.applyStyle(PlayerFloatingSubtitleStyle(fontSize = 16, leftMarginPercent = 0))
            fun draw(text: String): Bitmap {
                caption.setCaption(text, null)
                caption.measure(
                    View.MeasureSpec.makeMeasureSpec(context.captionPixels(240), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(context.captionPixels(55), View.MeasureSpec.AT_MOST),
                )
                caption.layout(0, 0, caption.measuredWidth, caption.measuredHeight)
                return caption.drawToBitmap()
            }
            val original = draw("第一行\n第二行\n第三行\n第四行\n第五行")
            val earlier = draw("已过去\n第二行\n第三行\n第四行\n第五行")
            val latest = draw("已过去\n第二行\n第三行\n第四行\n新内容")
            assertTrue(original.sameAs(earlier))
            assertFalse(original.sameAs(latest))
            listOf(original, earlier, latest).forEach { it.recycle() }
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun overlayFoldsToDraggableCaptionAndClosesDialogsWithWindow() {
        ActivityScenario.launch(ToolsActivity::class.java).use { scenario ->
            lateinit var host: Context
            scenario.onActivity { host = if (Settings.canDrawOverlays(context)) context else it }
            exerciseWindow(host)
        }
    }

    @androidx.annotation.RequiresApi(29)
    private fun exerciseWindow(host: Context) {
        val text = context.getString(R.string.realtime_subtitle_listening_system)
        var options = RealtimeSubtitleOptions()
        var stopped = false
        var placement = RealtimeWindowPlacement(centerY = 0.55f)
        var savedTimes: Boolean? = null
        var discarded = false
        var resizedWidth = 0
        var resizedHeight = 0
        lateinit var window: RealtimeSubtitleFloatingWindow
        fun root() = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
            .single { it.descendants.any { child -> child is PlayerOverlayCaptionView } }
        fun sheet() = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
            .flatMap { it.descendants.filterIsInstance<RealtimeSubtitleSettingsSheet>().toList() }.single()
        fun step(action: () -> Unit) {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync(action)
        }
        try {
            step {
                window = RealtimeSubtitleFloatingWindow(host, placement, { placement = it }, { stopped = true }) {
                    options = it
                    window.render(text, options, listening = true)
                }
                window.render(text, options, listening = true)
            }
            step {
                val panel = root()
                savePreview(panel, "expanded")
                val delta = context.captionPixels(32)
                resizedWidth = panel.width - delta
                resizedHeight = panel.height - delta
                val edge = context.captionPixels(9)
                swipe(panel, panel.width - edge, panel.height - edge, -delta, -delta)
            }
            step {
                val panel = root()
                assertEquals(resizedWidth, panel.width)
                assertEquals(resizedHeight, panel.height)
                assertEquals(196, placement.heightDp)
                savePreview(panel, "resized")
                val delta = context.captionPixels(18)
                swipe(panel, context.captionPixels(5), panel.height / 2, delta, 0)
                resizedWidth -= delta
            }
            step {
                val panel = root()
                assertEquals(resizedWidth, panel.width)
                assertEquals(resizedHeight, panel.height)
                panel.button(R.string.realtime_subtitle_collapse).performClick()
            }
            step {
                val panel = root()
                assertFalse(panel.button(R.string.realtime_subtitle_preferences).isShown)
                assertFalse(panel.button(R.string.realtime_subtitle_stop).isShown)
                assertTrue(panel.height < context.captionPixels(48))
                savePreview(panel, "collapsed")
                val bar = panel.descendants.filterIsInstance<PlayerOverlayCaptionView>().single()
                fun touch(action: Int, y: Float) {
                    val event = MotionEvent.obtain(0, 0, action, 20f, y, 0)
                    try { bar.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                val previousY = placement.centerY
                touch(MotionEvent.ACTION_DOWN, 10f)
                touch(MotionEvent.ACTION_MOVE, 200f)
                touch(MotionEvent.ACTION_UP, 200f)
                assertTrue(placement.centerY > previousY)
                assertFalse(panel.button(R.string.realtime_subtitle_stop).isShown)
                touch(MotionEvent.ACTION_DOWN, 10f)
                touch(MotionEvent.ACTION_UP, 10f)
            }
            step {
                assertTrue(root().button(R.string.realtime_subtitle_stop).isShown)
                assertTrue(kotlin.math.abs(resizedWidth - root().width) <= 2)
                assertTrue(kotlin.math.abs(resizedHeight - root().height) <= 2)
                root().button(R.string.realtime_subtitle_preferences).performClick()
            }
            step {
                savePreview(sheet(), "preferences")
                sheet().descendants.filterIsInstance<SeekBar>().first().progress = 3
                sheet().label(R.string.realtime_subtitle_ok).performClick()
                assertEquals(22, options.fontSize)
            }
            step { root().button(R.string.realtime_subtitle_language_settings).performClick() }
            step {
                sheet().descendants.filterIsInstance<RadioButton>().single { it.text == "日语" }.performClick()
                window.render("识别中更新的字幕", options)
            }
            step {
                val page = sheet()
                page.jumpDrawablesToCurrentState()
                savePreview(page, "language")
                page.label(R.string.realtime_subtitle_ok).performClick()
                assertEquals("ja", options.language.id)
                assertEquals("日语", (root().button(R.string.realtime_subtitle_language_settings) as TextView).text)
            }
            step {
                root().button(R.string.realtime_subtitle_stop).performClick()
                assertTrue(stopped)
                root().button(R.string.realtime_subtitle_preferences).performClick()
            }
            step {
                window.beginFinishing()
                assertTrue(window.askToSave(null, { discarded = true }, { savedTimes = it }))
            }
            step {
                val page = sheet()
                val times = page.descendants.filterIsInstance<Switch>().single()
                assertFalse(times.isChecked)
                times.performClick()
                assertTrue(times.isChecked)
                assertEquals(null, savedTimes)
            }
            step {
                sheet().jumpDrawablesToCurrentState()
                savePreview(sheet(), "save")
                sheet().label(R.string.realtime_subtitle_save).performClick()
                assertEquals(true, savedTimes)
                assertFalse(discarded)
            }
            step {
                assertTrue(window.askToSave("无法写入", { discarded = true }, { savedTimes = it }))
            }
            step {
                assertTrue(sheet().descendants.filterIsInstance<Switch>().single().isChecked)
                assertTrue(sheet().label(R.string.realtime_subtitle_retry).isShown)
                sheet().label(R.string.realtime_subtitle_discard).performClick()
                assertTrue(discarded)
            }
            step { window.hide() }
            step {
                assertFalse(WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>().any {
                    it.descendants.any { child -> child is RealtimeSubtitleSettingsSheet || child is PlayerOverlayCaptionView }
                })
            }
        } finally {
            instrumentation.runOnMainSync { window.hide() }
        }
    }

    private fun swipe(view: View, x: Int, y: Int, dx: Int, dy: Int) {
        fun touch(action: Int, x: Int, y: Int) {
            val event = MotionEvent.obtain(0, 0, action, x.toFloat(), y.toFloat(), 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_MOVE, x + dx, y + dy)
        touch(MotionEvent.ACTION_UP, x + dx, y + dy)
    }

    private fun ViewGroup.button(res: Int) = descendants.first { it.contentDescription == context.getString(res) }

    private fun ViewGroup.label(res: Int) = descendants.filterIsInstance<TextView>().first { it.text == context.getString(res) }

    private fun savePreview(view: View, name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureRealtime") != "true") return
        val bitmap = view.drawToBitmap()
        File(context.cacheDir, "realtime-$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}
