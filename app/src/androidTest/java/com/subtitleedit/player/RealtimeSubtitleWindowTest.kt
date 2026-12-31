package com.subtitleedit.player

import android.content.Context
import android.graphics.Bitmap
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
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
import com.subtitleedit.R
import com.subtitleedit.ToolsActivity
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.translation.PageTranslationOptions
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.realtime.RealtimeCaption
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.realtime.RealtimeSpeechBuffer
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

    @Test fun flushedWindowBoundsCanBeExportedToTheSelectedSoftwareDirectory() {
        val settings = SettingsManager.getInstance(context)
        val original = settings.getSoftwareDirectory()
        val directory = File(context.cacheDir, "字幕测试-${System.nanoTime()}")
        val buffer = RealtimeSpeechBuffer()
        try {
            ModelDirectoryManager.setSoftwareDirectory(directory)
            val length = RealtimeSpeechBuffer.SEGMENT_SAMPLES
            val first = checkNotNull(buffer.append(FloatArray(length), 0, length))
            assertEquals(0L, first.start)
            buffer.append(FloatArray(8000), 0, 8000)
            val segment = checkNotNull(buffer.flush())
            val transcript = RealtimeTranscript()
            transcript.append(segment.start, segment.samples.size, "最后一段")
            val output = transcript.save(settings.getSoftwareDirectory(), includeTimes = true, fileName = "最后一段.txt")
            assertEquals(File(directory, "streaming"), output.parentFile)
            assertEquals("最后一段.txt", output.name)
            val lines = listOf("[00:00:02.0 - 00:00:02.5]", "最后一段")
            assertEquals(lines, output.readLines())
            val plain = transcript.save(settings.getSoftwareDirectory(), includeTimes = false)
            assertEquals(listOf("最后一段"), plain.readLines())
            assertEquals(lines, output.readLines())
        } finally {
            ModelDirectoryManager.setSoftwareDirectory(original)
            directory.deleteRecursively()
        }
    }

    @Test fun untranslatedSessionOnlyOffersTimestamps() {
        instrumentation.runOnMainSync {
            var saved: RealtimeSubtitleOptions? = null
            val page = RealtimeSubtitleSettingsSheet(
                context, RealtimeSubtitleSettingsPage.SAVE, RealtimeSubtitleOptions(saveFileName = "默认名称"), {},
            ) { saved = it }
            val only = page.descendants.filterIsInstance<Switch>().single()
            assertEquals(context.getString(R.string.realtime_subtitle_save_times), only.contentDescription)
            val input = page.descendants.filterIsInstance<EditText>().single()
            assertEquals("默认名称", input.text.toString())
            for (invalid in listOf(" ", "../越界")) {
                input.setText(invalid)
                page.label(R.string.realtime_subtitle_save).performClick()
                assertFalse(input.error.isNullOrEmpty())
                assertEquals(null, saved)
            }
            input.setText(" 课程笔记 ")
            page.label(R.string.realtime_subtitle_save).performClick()
            assertEquals("课程笔记", saved?.saveFileName)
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
            languages.openLanguage(R.string.realtime_subtitle_language_source)
            val rows = languages.descendants.filterIsInstance<RadioButton>().toList()
            assertEquals(AsrLanguageCatalog.senseVoiceOptions.map { it.label }, rows.map { it.text.toString() })
            rows.single { it.text == "日语" }.performClick()
            assertEquals("auto", saved.language.id)
            languages.label(R.string.realtime_subtitle_ok).performClick()
            assertEquals("ja", saved.language.id)
            assertEquals(70, saved.opacity)
            val reopen = sheet(RealtimeSubtitleSettingsPage.LANGUAGE)
            reopen.openLanguage(R.string.realtime_subtitle_language_source)
            assertEquals("日语", reopen.descendants.filterIsInstance<RadioButton>().single { it.isChecked }.text)
        }
    }

    @Test fun preferencesRoundTripAndRejectUnsupportedLanguage() {
        val file = "realtime-test-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(file, 0)
        try {
            val store = RealtimeSubtitlePreferences(prefs)
            val options = RealtimeSubtitleOptions(19, 65, AsrLanguageCatalog.senseVoiceOptions.last(), includeTimes = true)
            store.options = options.copy(saveFileName = "仅本次保存", includeTranslations = true)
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

    @Test fun legacyFunAsrSelectionIsIgnoredAndOnlySenseVoiceLanguagesAreOffered() {
        val file = "realtime-model-test-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(file, 0)
        try {
            val store = RealtimeSubtitlePreferences(prefs)
            val oldModel = AsrModelChoice.FUNASR.type
            prefs.edit().putString("model_type", oldModel)
                .putString("language_$oldModel", "en").apply()
            assertEquals(AsrLanguageCatalog.automatic, store.options.language)
            prefs.edit().putString("language", "ko").apply()
            assertEquals("ko", store.options.language.id)
            instrumentation.runOnMainSync {
                val sheet = RealtimeSubtitleSettingsSheet(
                    context, RealtimeSubtitleSettingsPage.LANGUAGE, store.options, {},
                ) { store.options = it }
                sheet.openLanguage(R.string.realtime_subtitle_language_source)
                val rows = sheet.descendants.filterIsInstance<RadioButton>().toList()
                assertEquals(AsrLanguageCatalog.senseVoiceOptions.map { it.label }, rows.map { it.text.toString() })
                rows.single { it.text == "日语" }.performClick()
                sheet.label(R.string.realtime_subtitle_ok).performClick()
            }
            assertEquals("ja", store.options.language.id)
            assertEquals("en", prefs.getString("language_$oldModel", null))
        } finally {
            context.deleteSharedPreferences(file)
        }
    }

    @Test fun engineFollowsQuickSettingsUntilOverriddenAndLanguageChangesAreDrafts() {
        val file = "realtime-translation-test-${System.nanoTime()}"
        val prefs = context.getSharedPreferences(file, 0)
        try {
            var quick = PageTranslationOptions(target = PageTranslationLanguage.JAPANESE)
            val store = RealtimeSubtitlePreferences(prefs) { quick }
            assertFalse(store.translation.enabled)
            quick = quick.copy(engine = PageTranslationEngine.BAIDU)
            assertEquals(quick.engine, store.translation.engine)
            assertEquals(quick.target, store.translation.target)
            store.translation = store.translation.withEngine(PageTranslationEngine.GOOGLE, quick).copy(enabled = true)
            assertEquals(PageTranslationEngine.GOOGLE, store.options.translation.engine)
            assertEquals(null, store.options.translationOptions()?.source)
            instrumentation.runOnMainSync {
                fun sheet() = RealtimeSubtitleSettingsSheet(
                    context, RealtimeSubtitleSettingsPage.LANGUAGE, store.options, {},
                ) { store.options = it }
                val cancelled = sheet()
                cancelled.descendants.filterIsInstance<Switch>().single().performClick()
                cancelled.label(R.string.cancel).performClick()
                assertTrue(store.options.translation.bilingual)
                val changed = sheet()
                changed.openLanguage(R.string.realtime_subtitle_translate)
                changed.label(R.string.realtime_subtitle_target_traditional).performClick()
                changed.descendants.filterIsInstance<Switch>().single().performClick()
                changed.label(R.string.realtime_subtitle_ok).performClick()
                assertEquals(PageTranslationLanguage.TRADITIONAL_CHINESE, store.translation.target)
                assertFalse(store.translation.bilingual)
                val off = sheet()
                off.openLanguage(R.string.realtime_subtitle_translate)
                off.label(R.string.realtime_subtitle_translation_off).performClick()
                off.label(R.string.realtime_subtitle_ok).performClick()
                assertEquals(null, store.options.translationOptions())
            }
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

    @Test fun bilingualStripsKeepBothLanguagesVisibleAndStableDuringRevisions() {
        instrumentation.runOnMainSync {
            val view = RealtimeBilingualCaptionView(context, compact = true)
            val options = RealtimeSubtitleOptions(translation = RealtimeTranslationOptions(enabled = true))
            val width = context.captionPixels(328)
            fun draw(line: RealtimeCaption): Bitmap {
                view.bind(line, options)
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                view.layout(0, 0, width, view.measuredHeight)
                return view.drawToBitmap()
            }
            val pending = draw(RealtimeCaption("明日", pending = true))
            val translated = draw(RealtimeCaption("明日", "明天", pending = true))
            val revised = draw(RealtimeCaption("明日は晴れ", "明天", pending = true))
            assertEquals(pending.height, translated.height)
            assertEquals(translated.height, revised.height)
            val second = view.getChildAt(1)
            fun bottom(bitmap: Bitmap) = Bitmap.createBitmap(bitmap, 0, second.top, width, second.height)
            assertTrue(bottom(translated).sameAs(bottom(revised)))
            val translationOffset = second.top - view.anchorY
            draw(RealtimeCaption("明日は\n晴れ", "明天", pending = true))
            assertEquals(translationOffset, second.top - view.anchorY, 0f)
            val long = RealtimeCaption(
                "更早的原文\n原文第一行\n原文第二行",
                "Previous translation\nFirst translated line\nSecond translated line",
            )
            val tail = draw(long)
            assertTrue(tail.sameAs(draw(RealtimeCaption(
                long.original.substringAfter('\n'), long.translated!!.substringAfter('\n'),
            ))))
            val rows = (0 until tail.height).map { tail.getPixel(width - context.captionPixels(8), it) != 0 }
            assertEquals(4, rows.indices.count { rows[it] && (it == 0 || !rows[it - 1]) })
            assertEquals(0, tail.getPixel(0, 0))
            assertEquals(context.captionPixels(9), second.top - view.getChildAt(0).bottom)
            draw(RealtimeCaption(
                "然后再进入TWRP啊，备份分区表和启动镜像，重新分区的时候，MAC OS留",
                "boot image. When repartitioning, leave the macOS partition",
                pending = true,
            ))
            view.setBackgroundColor(android.graphics.Color.WHITE)
            savePreview(view, "bilingual-strips")
            view.background = null
            val single = draw(RealtimeCaption("同一语言", "同一语言"))
            assertTrue(single.height < translated.height)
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
        var savedFileName: String? = null
        var savedTimes: Boolean? = null
        var savedTranslations: Boolean? = null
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
                sheet().openLanguage(R.string.realtime_subtitle_language_source)
                sheet().descendants.filterIsInstance<RadioButton>().single { it.text == "日语" }.performClick()
                sheet().openLanguage(R.string.realtime_subtitle_translate)
                sheet().descendants.filterIsInstance<RadioButton>().single { it.text == "简体中文" }.performClick()
                window.render("识别中更新的字幕", options)
            }
            step {
                val page = sheet()
                page.jumpDrawablesToCurrentState()
                savePreview(page, "language")
                page.label(R.string.realtime_subtitle_ok).performClick()
                assertEquals("ja", options.language.id)
                assertTrue(options.translation.enabled)
                assertTrue(options.translation.bilingual)
                assertEquals("日→简中", (root().button(R.string.realtime_subtitle_language_settings) as TextView).text)
            }
            fun history() = root().descendants.filterIsInstance<RealtimeCaptionList>().single()
            fun visibleRows() = history().descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
            step {
                repeat(24) { window.updateCaption(it, RealtimeCaption("Original $it", "译文 $it"), options) }
                window.updateCaption(23, RealtimeCaption("Final 23", "结束 23"), options)
            }
            step {
                val list = history()
                assertEquals(24, list.adapter?.itemCount)
                assertTrue(visibleRows().toString(), visibleRows().last().endsWith("结束 23"))
                assertTrue(list.canScrollVertically(-1))
                assertFalse(list.canScrollVertically(1))
                swipe(list, list.width / 2, 2, 0, list.height * 2)
                list.stopScroll()
            }
            var before = emptyList<String>()
            step {
                assertFalse(history().following)
                assertTrue(root().label(R.string.realtime_subtitle_latest).isShown)
                before = visibleRows()
                assertFalse(before.last().endsWith("结束 23"))
                window.updateCaption(24, RealtimeCaption("First draft"), options)
                window.updateCaption(24, RealtimeCaption("First draft revised", "修订后"), options)
            }
            step {
                assertEquals(before, visibleRows())
                assertEquals(25, history().adapter?.itemCount)
                history().let { swipe(it, it.width / 2, it.height - 2, 0, -it.height * 10) }
            }
            step {
                assertTrue(history().following)
                assertTrue(visibleRows().last().endsWith("修订后"))
                history().let { swipe(it, it.width / 2, 2, 0, it.height * 2) }
                root().label(R.string.realtime_subtitle_latest).performClick()
                window.updateCaption(25, RealtimeCaption("New speech", "下一句"), options)
            }
            step {
                assertTrue(history().following)
                assertTrue(visibleRows().last().endsWith("下一句"))
                assertFalse(root().label(R.string.realtime_subtitle_latest).isShown)
                savePreview(root(), "bilingual")
                root().button(R.string.realtime_subtitle_collapse).performClick()
            }
            var pendingHeight = 0
            fun compact() = root().descendants.filterIsInstance<RealtimeBilingualCaptionView>().single { it.isShown }
            step {
                assertTrue(compact().descendants.filterIsInstance<TextView>().any { it.text.endsWith("下一句") })
                window.updateCaption(26, RealtimeCaption("Hello", pending = true), options)
            }
            step {
                pendingHeight = root().height
                window.updateCaption(26, RealtimeCaption("Hello", "你好", pending = true), options)
            }
            step {
                assertEquals(pendingHeight, root().height)
                window.updateCaption(26, RealtimeCaption("Hello there", "你好", pending = true), options)
            }
            step {
                assertEquals(pendingHeight, root().height)
                val strips = compact().descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
                assertTrue(strips.first().endsWith("New speech\nHello there"))
                assertTrue(strips.last().endsWith("下一句\n你好"))
            }
            // Wait for one independent strip advance, then compare rendered pixels
            // with a fresh two-row layout (the underlying text holds an outgoing row).
            android.os.SystemClock.sleep(500)
            step {
                val actual = compact()
                val expected = RealtimeBilingualCaptionView(actual.context, compact = true)
                expected.bind(RealtimeCaption("New speech\nHello there", "下一句\n你好", pending = true), options)
                expected.measure(
                    View.MeasureSpec.makeMeasureSpec(actual.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                expected.layout(0, 0, expected.measuredWidth, expected.measuredHeight)
                savePreview(actual, "bilingual-folded")
                assertTrue(actual.drawToBitmap().sameAs(expected.drawToBitmap()))
                compact().performClick()
            }
            step {
                assertTrue(history().isShown)
                window.updateCaption(26, RealtimeCaption("first\nsecond\nthird", "第一行\n第二行\n第三行"), options)
            }
            step {
                assertFalse(history().canScrollVertically(1))
                assertTrue(history().canScrollVertically(-1))
                window.refresh(options.copy(translation = options.translation.copy(bilingual = false)))
            }
            step {
                assertTrue(visibleRows().last().endsWith("第三行"))
                assertFalse(visibleRows().last().contains("third"))
                window.refresh(options)
            }
            step {
                assertTrue(history().descendants.filterIsInstance<RealtimeBilingualCaptionView>().any())
                root().button(R.string.realtime_subtitle_stop).performClick()
                assertTrue(stopped)
                root().button(R.string.realtime_subtitle_preferences).performClick()
            }
            step {
                window.beginFinishing()
                assertTrue(window.askToSave(null, true, "默认名称", { discarded = true }) { name, times, translations ->
                    savedFileName = name
                    savedTimes = times
                    savedTranslations = translations
                })
            }
            step {
                val page = sheet()
                val input = page.descendants.filterIsInstance<EditText>().single()
                assertEquals("默认名称", input.text.toString())
                input.setText("双语会议")
                val controls = page.descendants.filterIsInstance<Switch>().toList()
                assertEquals(2, controls.size)
                val (times, translations) = controls
                assertFalse(times.isChecked)
                assertFalse(translations.isChecked)
                assertEquals(context.getString(R.string.realtime_subtitle_save_translation), translations.contentDescription)
                translations.performClick()
                assertTrue(translations.isChecked)
                assertFalse(times.isChecked)
                times.performClick()
                assertTrue(times.isChecked)
                assertEquals(null, savedFileName)
                assertEquals(null, savedTimes)
                assertEquals(null, savedTranslations)
            }
            step {
                sheet().jumpDrawablesToCurrentState()
                savePreview(sheet(), "save")
                sheet().label(R.string.realtime_subtitle_save).performClick()
                assertEquals("双语会议", savedFileName)
                assertEquals(true, savedTimes)
                assertEquals(true, savedTranslations)
                assertFalse(discarded)
            }
            step {
                assertTrue(window.askToSave("无法写入", true, "默认名称", { discarded = true }) { _, _, _ ->
                    error("Discard must not save")
                })
            }
            step {
                assertEquals("双语会议", sheet().descendants.filterIsInstance<EditText>().single().text.toString())
                assertEquals(listOf(true, true), sheet().descendants.filterIsInstance<Switch>().map { it.isChecked }.toList())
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
        if (view is RealtimeCaptionList) touch(MotionEvent.ACTION_MOVE, x + dx / 4, y + dy / 4)
        touch(MotionEvent.ACTION_MOVE, x + dx, y + dy)
        touch(MotionEvent.ACTION_UP, x + dx, y + dy)
    }

    private fun ViewGroup.openLanguage(res: Int) {
        val row = label(res).parent.parent as View
        assertTrue(row.performClick())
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
