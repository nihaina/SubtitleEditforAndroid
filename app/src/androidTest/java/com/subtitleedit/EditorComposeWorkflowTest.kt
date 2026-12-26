package com.subtitleedit

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.widget.TextView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.adapter.TranslationPreviewItem
import com.subtitleedit.editor.*
import com.subtitleedit.editor.ui.EditorTaskProgress
import com.subtitleedit.editor.ui.EditorTopBar
import com.subtitleedit.editor.ui.editorRetry
import com.subtitleedit.editor.ui.editorTranscriptionOptions
import com.subtitleedit.filepicker.AppFilePickerContracts
import com.subtitleedit.filepicker.FilePickerActivity
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import com.subtitleedit.util.AsrLanguageOption
import com.subtitleedit.util.SubtitleAlignmentOps
import com.subtitleedit.util.SubtitleCoordinateOps
import com.subtitleedit.view.SourceEditorView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises the real RecyclerView callbacks, Compose menus, dialog lifetimes and editor model together. */
@RunWith(AndroidJUnit4::class)
class EditorComposeWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val srt = "1\n00:00:01,000 --> 00:00:02,000\nFirst\n\n" +
        "2\n00:00:03,000 --> 00:00:04,000\nSecond\n\n3\n00:00:05,000 --> 00:00:06,000\nThird\n"
    private val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello\n\n00:00:03.000 --> 00:00:04.000\nWorld\n"

    private fun editor(source: String = srt, name: String = "test.srt", test: (ActivityScenario<EditorActivity>) -> Unit) {
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { it.parseTestSubtitle(source, name) }
            scenario.await { list(it).findViewHolderForAdapterPosition(0) != null }
            test(scenario)
        }
    }

    private fun list(activity: EditorActivity): RecyclerView = activity.findViewById(R.id.rvSubtitles)
    private fun model(activity: EditorActivity) = ViewModelProvider(activity)[EditorViewModel::class.java]
    private fun ActivityScenario<EditorActivity>.await(check: (EditorActivity) -> Boolean) {
        compose.waitUntil(15_000) {
            var ready = false
            onActivity { ready = check(it) }
            ready
        }
    }

    private fun ActivityScenario<EditorActivity>.row(index: Int = 0, action: (View) -> Unit) {
        await { list(it).findViewHolderForAdapterPosition(index) != null }
        onActivity { action(list(it).findViewHolderForAdapterPosition(index)!!.itemView) }
        compose.waitForIdle()
    }

    private fun ActivityScenario<EditorActivity>.menu(position: Int = 0) =
        row(position) { assertTrue(it.performLongClick()) }

    private fun click(label: String) = compose.onNodeWithText(label).performClick()
    private fun input(index: Int, value: String) =
        compose.onAllNodes(hasSetTextAction())[index].performTextReplacement(value)
    private fun fileMenu(item: Int) {
        compose.onNodeWithText(context.getString(R.string.menu_file)).performClick()
        click(context.getString(item))
    }

    private fun withPickerResult(
        picker: Class<out Activity>,
        result: Instrumentation.ActivityResult,
        open: () -> Unit
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(picker.name, result, true)
        try {
            open()
            compose.waitUntil(5_000) { monitor.hits > 0 }
            compose.waitForIdle()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun editMenu(label: String) {
        click(context.getString(R.string.menu_edit))
        click(label)
    }

    @Test fun documentInfoFlanksTheCameraAboveTheEditorActions() {
        val file = File.createTempFile("subtitle-preview-with-a-long-title-", ".srt", context.cacheDir)
        try {
            file.writeText(srt)
            val intent = Intent(context, EditorActivity::class.java)
                .putExtra(EditorActivity.EXTRA_FILE_PATH, file.path)
            ActivityScenario.launch<EditorActivity>(intent).use { scenario ->
                scenario.await {
                    model(it).documentLoaded && ViewCompat.getRootWindowInsets(it.window.decorView)
                        ?.isVisible(WindowInsetsCompat.Type.statusBars()) == false
                }
                val title = compose.onNodeWithText(file.name).assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                val info = compose.onNodeWithText("格式：SRT | 条目数：3").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                compose.onNodeWithContentDescription("返回").assertDoesNotExist()
                val fileButton = compose.onNodeWithText(context.getString(R.string.menu_file))
                    .assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                val edit = compose.onNodeWithText(context.getString(R.string.menu_edit)).fetchSemanticsNode().boundsInWindow
                assertTrue(title.right < info.left)
                assertEquals(title.center.y, info.center.y, 1f)
                assertTrue(title.bottom <= fileButton.top && info.bottom <= edit.top)
                assertTrue(fileButton.right <= edit.left && edit.right < info.left)
                scenario.onActivity { activity ->
                    val listTop = IntArray(2).also { list(activity).getLocationInWindow(it) }[1]
                    val metrics = activity.resources.displayMetrics
                    val lineHeight = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 20f, metrics)
                    assertEquals(maxOf(24f * metrics.density, lineHeight), listTop - title.bottom, 1f)
                    val insets = requireNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView))
                    val top = insets.getInsetsIgnoringVisibility(
                        WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
                    ).top
                    if (top > 0) {
                        assertTrue(title.center.y < top && info.center.y < top)
                    }
                    for (hole in insets.displayCutout?.boundingRects.orEmpty()) {
                        for (text in listOf(title, info)) {
                            assertTrue("$text overlaps $hole", text.right <= hole.left || text.left >= hole.right ||
                                text.bottom <= hole.top || text.top >= hole.bottom)
                        }
                    }
                }
                scenario.row { it.performClick() }
                compose.onNodeWithText("SRT | 3 条 | 选中：1").assertIsDisplayed()
                compose.onNodeWithContentDescription("取消选择").performClick()
                editMenu(context.getString(R.string.menu_source_view))
                scenario.await { model(it).isSourceViewMode && !model(it).isSourceViewTransitioning }
                compose.onNodeWithText("格式：SRT | 行数：", substring = true).assertIsDisplayed()
            }
        } finally {
            file.delete()
        }
    }

    @Test fun fileExitFollowsEncodingAndConfirmsUnsavedChanges() = editor { scenario ->
        scenario.onActivity {
            val entry = model(it).subtitleEntries.first()
            assertTrue(it.edits.commitSingleEdit(EditorEntryEdit.Text(entry.stableId, "changed")))
        }
        compose.onNodeWithText(context.getString(R.string.menu_file)).performClick()
        val encoding = compose.onNodeWithText(context.getString(R.string.menu_encoding)).assertIsDisplayed()
        val exit = compose.onNodeWithText(context.getString(R.string.menu_exit)).assertIsDisplayed()
        assertTrue(encoding.fetchSemanticsNode().boundsInRoot.bottom <= exit.fetchSemanticsNode().boundsInRoot.top)
        exit.performClick()
        compose.onNodeWithText("是否保存更改？").assertIsDisplayed()
        click(context.getString(R.string.cancel))
        scenario.onActivity {
            assertFalse(it.isFinishing)
            assertEquals("changed", model(it).subtitleEntries.first().text)
        }
        fileMenu(R.string.menu_exit)
        click("不保存")
        compose.waitUntil(5000) { scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
    }

    @Test fun fileExitClosesAnUnmodifiedEditor() = editor { scenario ->
        fileMenu(R.string.menu_exit)
        compose.waitUntil(5000) { scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
    }

    @Test fun longFileNamePausesAtBothEndsAndScrollsIntoTheNextCopy() {
        val name = "夏日的旅行 · 海边的故事（完整修订版） - 第 001 集.zh-CN.srt"
        val menu = EditorMenuController {}
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            val clock = compose.mainClock
            clock.autoAdvance = false
            try {
                scenario.onActivity { activity ->
                    menu.prepare(name, "格式：SRT | 条目数：1648", false, 0, null, null, false)
                    activity.setContent {
                        SubtitleEditComposeTheme {
                            Box(Modifier.width(360.dp)) { EditorTopBar(menu) {} }
                        }
                    }
                }
                val start = clock.currentTime
                clock.advanceTimeBy(200)
                val title = compose.onNodeWithText(name)
                val layout = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(name, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
                val density = context.resources.displayMetrics.density
                val width = layout.single().size.width
                val viewport = title.fetchSemanticsNode().boundsInRoot.width
                val end = 1200L + ((width - viewport) * 1000 / (30 * density)).toLong()
                val loop = 2400L + ((width + 6f * density) * 1000 / (30 * density)).toLong()
                fun frameAt(time: Long): Bitmap {
                    clock.advanceTimeBy(start + time - clock.currentTime)
                    return title.captureToImage().asAndroidBitmap()
                }
                val first = frameAt(350)
                assertTrue(first.sameAs(frameAt(1000)))
                val last = frameAt(end + 200)
                assertFalse(first.sameAs(last))
                assertTrue(last.sameAs(frameAt(end + 1050)))
                // The prefix has already entered from the right while the suffix exits on the left.
                val seam = frameAt(loop - 1700)
                assertFalse(last.sameAs(seam))
                assertFalse(first.sameAs(seam))
                assertFalse(seam.sameAs(frameAt(loop - 800)))
                assertTrue(first.sameAs(frameAt(loop + 150)))
                assertTrue(first.sameAs(frameAt(loop + 1050)))
                assertFalse(first.sameAs(frameAt(loop + 1600)))
            } finally {
                clock.autoAdvance = true
            }
        }
    }

    @Test fun fileNameTapShowsTheFullNameAndLongPressCopiesWithoutOpeningTheDialog() {
        val clipboard = object : Clipboard {
            var entry: ClipEntry? = null
            override suspend fun getClipEntry() = entry
            override suspend fun setClipEntry(clipEntry: ClipEntry?) { entry = clipEntry }
        }
        val menu = EditorMenuController {}
        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalClipboard provides clipboard) {
                        SubtitleEditComposeTheme { EditorTopBar(menu) {} }
                    }
                }
            }
            for (name in listOf("夏日的旅行 · 海边的故事（完整修订版） - 第 001 集.zh-CN.srt", "短.srt")) {
                compose.runOnIdle {
                    menu.prepare(name, "格式：SRT | 条目数：1648", false, 0, null, null, false)
                }
                val title = compose.onNodeWithText(name).assertIsDisplayed()
                title.performTouchInput { click() }
                compose.onNode(hasText(name) and hasAnyAncestor(isDialog())).assertIsDisplayed()
                click(context.getString(R.string.confirm))
                title.performTouchInput { longClick() }
                compose.onNode(isDialog()).assertDoesNotExist()
                compose.runOnIdle { assertEquals(name, clipboard.entry?.clipData?.getItemAt(0)?.text?.toString()) }
            }
        }
    }

    @Test fun textAndTimeUseTheRowIdAndUndoAcrossModeSwitches() = editor { scenario ->
        scenario.row { assertTrue(it.findViewById<View>(R.id.tvSubtitleText).performClick()) }
        input(0, "Edited\nline 2")
        click(context.getString(R.string.confirm))
        scenario.await { model(it).subtitleEntries.first().text == "Edited\nline 2" }
        scenario.row { assertTrue(it.findViewById<View>(R.id.tvStartTime).performClick()) }
        input(0, "bad")
        click(context.getString(R.string.confirm))
        compose.onNodeWithText("编辑开始时间").assertExists()
        scenario.onActivity { assertEquals(1000L, model(it).subtitleEntries.first().startTime) }
        input(0, "00:00:01.250")
        click(context.getString(R.string.confirm))
        scenario.await { model(it).subtitleEntries.first().startTime == 1250L }
        editMenu(context.getString(R.string.menu_source_view))
        scenario.await { model(it).isSourceViewMode && !model(it).isSourceViewTransitioning }
        scenario.onActivity {
            val source = it.findViewById<SourceEditorView>(R.id.etSourceView)
            assertTrue(source.getDocumentText().contains("00:00:01,250"))
            assertTrue(source.getDocumentText().contains("Edited\nline 2"))
        }
        editMenu(context.getString(R.string.menu_undo))
        scenario.await { model(it).subtitleEntries.first().startTime == 1000L }
        editMenu(context.getString(R.string.menu_source_view))
        scenario.await { !model(it).isSourceViewMode && !model(it).isSourceViewTransitioning }
        editMenu(context.getString(R.string.menu_redo))
        scenario.await { model(it).subtitleEntries.first().startTime == 1250L }
    }

    @Test fun recycledIndexBadgeFitsLongNumbersAndRestoresTheNormalSize() = editor { scenario ->
        lateinit var badge: TextView
        var originalSize = 0f
        scenario.onActivity {
            badge = list(it).findViewHolderForAdapterPosition(0)!!.itemView.findViewById(R.id.tvIndex)
            originalSize = badge.textSize
            assertTrue(ColorUtils.calculateContrast(badge.currentTextColor, it.getColor(R.color.primary)) >= 4.5)
        }
        for (number in listOf(10_031, 100_031, 1)) {
            scenario.onActivity {
                val holder = list(it).findViewHolderForAdapterPosition(0) as SubtitleAdapter.SubtitleViewHolder
                holder.bindIndex(number)
            }
            scenario.await { !badge.isLayoutRequested && badge.layout != null }
            scenario.onActivity {
                assertEquals(number, badge.text.toString().toInt())
                assertEquals(1, badge.layout.lineCount)
                assertEquals(badge.length(), badge.layout.getLineEnd(0))
                assertEquals(0, badge.layout.getEllipsisCount(0))
                assertTrue(badge.paint.measureText(badge.text.toString()) <=
                    badge.width - badge.paddingLeft - badge.paddingRight)
            }
        }
        scenario.onActivity { assertEquals(originalSize, badge.textSize, 0.01f) }
    }

    @Test fun formattingMenuAndSelectionKeepTheirTargets() = editor { scenario ->
        scenario.row(0) { it.performClick() }
        scenario.row(1) { it.performClick() }
        scenario.menu(2)
        compose.onNodeWithText("对勾选字幕操作", substring = true).performClick()
        click("粗体")
        scenario.await { model(it).subtitleEntries[0].text == "<b>First</b>" }
        scenario.onActivity {
            assertEquals("<b>Second</b>", model(it).subtitleEntries[1].text)
            assertEquals("Third", model(it).subtitleEntries[2].text)
        }
        scenario.menu()
        click("删除格式化标签")
        click("移除粗体")
        scenario.await { model(it).subtitleEntries[0].text == "First" }
        scenario.onActivity { assertEquals("<b>Second</b>", model(it).subtitleEntries[1].text) }
    }

    @Test fun alignmentAndCoordinatesValidateBeforeCommit() = editor { scenario ->
        scenario.menu()
        click("排列")
        click("上/右")
        click("确定")
        scenario.await { SubtitleAlignmentOps.has(model(it).subtitleEntries.first().text, 9) }
        scenario.menu(1)
        click("排列")
        click("坐标值")
        input(0, "120")
        input(1, "25")
        click("确定")
        compose.onNodeWithText("请输入 0 到 100 之间的数值").assertExists()
        input(0, "50")
        click("确定")
        scenario.await { SubtitleCoordinateOps.fromText(model(it).subtitleEntries[1].text)?.xPercent == 50f }
        scenario.onActivity { assertEquals("Third", model(it).subtitleEntries[2].text) }
    }

    @Test fun colorAndFontDialogsValidateAndReturnToParent() = editor { scenario ->
        scenario.menu()
        click("颜色")
        compose.onNodeWithContentDescription("R 数值").performTextReplacement("300")
        compose.onNodeWithText("确定").assertIsNotEnabled()
        compose.onNodeWithContentDescription("R 数值").performTextReplacement("125")
        compose.onNodeWithText("确定").assertIsEnabled()
        click("取消")
        click("字体")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("系统字体").fetchSemanticsNodes().isNotEmpty() }
        input(0, "no_matching_font_123")
        compose.onNodeWithText("无匹配字体").assertExists()
        click("取消")
        compose.onNodeWithText("字幕操作").assertExists()
        scenario.onActivity {
            assertFalse(model(it).hasUnsavedChanges)
            assertNull(model(it).peekUndo())
        }
    }

    @Test fun cuePropertiesValidateAndUndoWithoutTouchingTheSecondCue() = editor(vtt, "test.vtt") { scenario ->
        scenario.menu()
        click("WebVTT Cue 属性")
        input(0, "first-cue")
        input(1, "invalid:key")
        click(context.getString(R.string.confirm))
        compose.onNodeWithText("WebVTT Cue 属性").assertExists()
        scenario.onActivity { assertFalse(model(it).hasUnsavedChanges) }
        input(1, "line:75% position:40% align:start")
        click(context.getString(R.string.confirm))
        scenario.await { model(it).subtitleEntries.first().cueIdentifier == "first-cue" }
        scenario.onActivity {
            val model = model(it)
            assertTrue(model.sourceViewContent.contains("position:40%"))
            assertEquals("", model.subtitleEntries.last().cueIdentifier)
            assertEquals("World", model.subtitleEntries.last().text)
        }
        editMenu(context.getString(R.string.menu_undo))
        scenario.await { model(it).originalFileContent == vtt }
    }

    @Test fun cuttingThenOpeningAnotherDocumentDoesNotDeleteARowOnPaste() = editor { scenario ->
        scenario.menu()
        click("剪切 (粘贴后删除)")
        scenario.onActivity {
            assertEquals(listOf("First"), model(it).clipboardTexts)
            it.parseTestSubtitle(srt.replace("First", "Another"), "other.srt")
        }
        compose.waitForIdle()
        scenario.menu(1)
        compose.onNodeWithText("[当前行]", substring = true).performClick()
        scenario.await { model(it).subtitleEntries[1].text == "First" }
        scenario.onActivity {
            assertEquals(listOf("Another", "First", "Third"), model(it).subtitleEntries.map { e -> e.text })
        }
    }

    @Test fun webVttStyleAndSpeakerApplyOnlyToPressedRow() = editor(vtt, "example.vtt") { scenario ->
        scenario.menu()
        click("样式")
        click("新建样式")
        input(0, "test style")
        compose.onNodeWithText("确定").assertIsNotEnabled()
        input(0, "sun")
        input(2, "501")
        compose.onNodeWithText("确定").assertIsNotEnabled()
        input(2, "24.5")
        click("粗体")
        click("确定")
        compose.onNodeWithText("sun", substring = true).assertExists()
        click("应用")
        scenario.await { model(it).subtitleEntries.first().text.contains("<c.sun>") }
        scenario.menu(1)
        click("说话人列表")
        click("新建说话人")
        input(0, "Alice")
        click(context.getString(R.string.confirm))
        scenario.await { model(it).subtitleEntries[1].text.contains("<v Alice>") }
        scenario.onActivity {
            val text = model(it).buildSaveContent()!!
            assertTrue(text, text.contains("::cue(.sun)"))
            assertTrue(text, text.contains("24.5px"))
            assertTrue(text, text.contains("bold"))
            assertFalse(model(it).subtitleEntries[0].text.contains("Alice"))
        }
    }

    @Test fun resultPreviewEditsAndAppliesOnlyCheckedRows() = editor { scenario ->
        val rows = listOf(
            TranslationPreviewItem(2, "Problem", "", suspectedProblem = true),
            TranslationPreviewItem(5, "Skip", "ignored", apply = false)
        )
        var applied: List<TranslationPreviewItem>? = null
        scenario.onActivity {
            EditorTextPreviewDialog(it).show("翻译结果预览", "编辑翻译文本", rows, { applied = it },
                suspectedProblem = { it.suspectedProblem })
        }
        click("部分翻译结果疑似有误")
        click("第 1 条字幕")
        compose.onNode(hasClickAction() and hasText("") and hasAnyAncestor(isDialog())).performClick()
        input(0, "Corrected")
        click(context.getString(R.string.confirm))
        compose.onNodeWithText("部分翻译结果疑似有误").assertDoesNotExist()
        click("应用")
        compose.runOnIdle {
            assertEquals(listOf(2), applied!!.map { it.entryPosition })
            assertEquals("Corrected", applied.single().translatedText)
            assertFalse(applied.single().suspectedProblem)
            assertEquals("", rows.first().translatedText)
        }
    }

    @Test fun searchAndReplaceWorkFromComposeAndUndo() = editor { scenario ->
        editMenu(context.getString(R.string.menu_search))
        input(0, "First")
        input(1, "Replaced")
        compose.onNodeWithText(context.getString(R.string.search_result_position, 1, 1)).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.activity_editor_text_02)).performClick()
        click("确定")
        scenario.await { model(it).subtitleEntries.first().text == "Replaced" }
        compose.onNodeWithContentDescription(context.getString(R.string.search_close)).performClick()
        editMenu(context.getString(R.string.menu_undo))
        scenario.await { model(it).subtitleEntries.first().text == "First" }
    }

    @Test fun sourceSearchHandlesOverlapsLiteralReplacementsAndNoOpEdits() {
        val original = srt.replace("First", "🌻aaa").replace("\n", "\r\n")
        editor(original) { scenario ->
            editMenu(context.getString(R.string.menu_source_view))
            scenario.await { model(it).isSourceViewMode && !it.source.switching }
            editMenu(context.getString(R.string.menu_search))
            input(0, "aa")
            input(1, "aa")
            val replaceAll = compose.onNodeWithContentDescription(context.getString(R.string.activity_editor_text_02))
            compose.onNodeWithText(context.getString(R.string.search_result_position, 1, 2)).assertExists()
            click(context.getString(R.string.activity_editor_text_01))
            compose.onNodeWithText(context.getString(R.string.search_result_position, 2, 2)).assertExists()
            replaceAll.performClick()
            compose.onNodeWithText("确认替换").assertDoesNotExist()
            scenario.onActivity {
                assertFalse(model(it).hasUnsavedChanges)
                assertNull(model(it).peekUndo())
            }
            val replacement = "$1\\b"
            input(1, replacement)
            replaceAll.performClick()
            compose.onNodeWithText("确定要全部替换吗？共找到 1 处匹配项。").assertExists()
            click("确定")
            scenario.await {
                it.findViewById<SourceEditorView>(R.id.etSourceView).getDocumentText() ==
                    original.replace("aa", replacement)
            }
            compose.onNodeWithContentDescription(context.getString(R.string.search_close)).performClick()
            editMenu(context.getString(R.string.menu_undo))
            scenario.await {
                it.findViewById<SourceEditorView>(R.id.etSourceView).getDocumentText() == original
            }
            editMenu(context.getString(R.string.menu_source_view))
            scenario.await { !model(it).isSourceViewMode && !it.source.switching }
            scenario.onActivity { assertEquals("🌻aaa", model(it).subtitleEntries.first().text) }
        }
    }

    @Test fun editingWhileReplaceAllIsAwaitingConfirmationKeepsTheNewerText() = editor { scenario ->
        editMenu(context.getString(R.string.menu_search))
        input(0, "First")
        input(1, "stale")
        compose.onNodeWithContentDescription(context.getString(R.string.activity_editor_text_02)).performClick()
        compose.onNodeWithText("确认替换").assertExists()
        scenario.onActivity {
            val first = model(it).subtitleEntries.first()
            assertTrue(it.edits.commitSingleEdit(EditorEntryEdit.Text(first.stableId, "newer")))
        }
        click("确定")
        compose.waitForIdle()
        scenario.onActivity {
            assertEquals("newer", model(it).subtitleEntries.first().text)
            it.edits.undo()
            assertEquals("First", model(it).subtitleEntries.first().text)
            assertNull(model(it).peekUndo())
        }
    }

    @Test fun replacementDocumentClosesPendingConfirmationsAndNestedFormatting() = editor { scenario ->
        fun installNew(label: String) {
            scenario.onActivity { it.parseTestSubtitle(srt.replace("First", label), "$label.srt") }
            scenario.await { list(it).findViewHolderForAdapterPosition(0) != null }
            compose.waitForIdle()
            scenario.onActivity {
                assertEquals(listOf(label, "Second", "Third"), model(it).subtitleEntries.map { row -> row.text })
                assertNull(model(it).peekUndo())
                assertFalse(model(it).hasUnsavedChanges)
            }
        }
        editMenu(context.getString(R.string.menu_search))
        input(0, "First")
        input(1, "stale")
        compose.onNodeWithContentDescription(context.getString(R.string.activity_editor_text_02)).performClick()
        compose.onNodeWithText("确认替换").assertExists()
        installNew("Replacement")
        compose.onNodeWithText("确认替换").assertDoesNotExist()
        scenario.onActivity { it.testSearch.hide() }
        compose.waitForIdle()
        scenario.menu()
        click("删除")
        compose.onNodeWithText("确定要删除此字幕吗？").assertExists()
        installNew("Retained")
        compose.onNodeWithText("确定要删除此字幕吗？").assertDoesNotExist()
        scenario.menu()
        click("颜色")
        compose.onNodeWithText("选择颜色").assertExists()
        installNew("Unstyled")
        compose.onNodeWithText("选择颜色").assertDoesNotExist()
        compose.onNodeWithText("字幕操作").assertDoesNotExist()
        scenario.menu()
        click("时间偏移")
        compose.onNodeWithText("时间偏移").assertExists()
        installNew("OriginalTime")
        compose.onNodeWithText("时间偏移").assertDoesNotExist()
        scenario.onActivity { assertEquals(1_000L, model(it).subtitleEntries.first().startTime) }
    }

    @Test fun translationAndTranscriptionActionsAreExplicit() = editor { scenario ->
        var cancels = 0
        var retry = false
        var languageId: String? = null
        lateinit var progress: EditorTaskProgress
        scenario.onActivity {
            progress = EditorTaskProgress(it, "AI 翻译", "正在翻译 0/3 条") { cancels++ }
            progress.updateMessage("正在翻译 2/3 条")
        }
        compose.onNodeWithText("正在翻译 2/3 条").assertExists()
        click("取消")
        compose.onNodeWithText("取消").assertIsNotEnabled()
        scenario.onActivity {
            assertEquals(1, cancels)
            progress.dismiss()
            it.editorRetry("offline", { retry = true }, { fail("unexpected preview") })
        }
        click("重试")
        scenario.onActivity {
            assertTrue(retry)
            val langs = listOf(AsrLanguageOption("auto", "自动检测"), AsrLanguageOption("en", "英语"))
            it.editorTranscriptionOptions(3, langs, langs[0], { fail("unexpected navigation") }) { lang ->
                languageId = lang.id
            }
        }
        click("自动检测")
        click("英语")
        click("开始转录")
        compose.runOnIdle { assertEquals("en", languageId) }
    }

    @Test fun partialListCardDoesNotSkipTheCorrespondingLyricInALargeDocument() {
        val lyrics = buildString {
            appendLine("[ar:Artist]")
            repeat(1100) { i -> appendLine("[${i / 60}:${i % 60}]line $i") }
        }
        editor(lyrics, "lyrics.lrc") { scenario ->
            val entry = 820
            fun manager(a: EditorActivity) = list(a).layoutManager as LinearLayoutManager
            scenario.onActivity {
                val clipped = (it.resources.displayMetrics.density * 40).toInt()
                manager(it).scrollToPositionWithOffset(entry, -clipped)
            }
            scenario.await { manager(it).findFirstVisibleItemPosition() == entry }
            scenario.onActivity { it.source.toggleSourceView() }
            scenario.await {
                val source = it.findViewById<SourceEditorView>(R.id.etSourceView)
                !it.source.switching && source.isShown &&
                    (source.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition() == entry + 1
            }
            scenario.onActivity {
                val source = it.findViewById<SourceEditorView>(R.id.etSourceView)
                assertTrue(source.getDocumentLineText(entry + 1).endsWith("line $entry"))
                assertTrue(requireNotNull(source.layoutManager?.findViewByPosition(entry + 1)).top >= 0)
            }
        }
    }

    @Test fun listSourceRoundTripAndRecreationKeepTheVisibleCue() {
        val document = buildString {
            repeat(100) { index ->
                appendLine(index + 1)
                appendLine("00:00:01,000 --> 00:00:02,000")
                appendLine("row $index")
                if (index % 2 == 0) appendLine("second line")
                appendLine()
            }
        }
        editor(document) { scenario ->
            fun listManager(a: EditorActivity) = list(a).layoutManager as LinearLayoutManager
            fun sourceManager(a: EditorActivity) =
                a.findViewById<SourceEditorView>(R.id.etSourceView).layoutManager as LinearLayoutManager
            scenario.onActivity { listManager(it).scrollToPositionWithOffset(40, -6) }
            scenario.await { listManager(it).findFirstVisibleItemPosition() == 40 }
            editMenu(context.getString(R.string.menu_source_view))
            scenario.await { model(it).isSourceViewMode && !it.source.switching &&
                sourceManager(it).findFirstVisibleItemPosition() == 180 }
            scenario.onActivity {
                val source = it.findViewById<SourceEditorView>(R.id.etSourceView)
                val manager = sourceManager(it)
                val number = requireNotNull(manager.findViewByPosition(180))
                assertEquals("41", source.getDocumentLineText(180))
                assertEquals(-6, manager.getDecoratedTop(number) - source.paddingTop)
            }
            scenario.onActivity { sourceManager(it).scrollToPositionWithOffset(225, -4) }
            scenario.await { sourceManager(it).findFirstVisibleItemPosition() == 225 }
            scenario.recreate()
            scenario.await { model(it).isSourceViewMode && sourceManager(it).findFirstVisibleItemPosition() == 225 }
            editMenu(context.getString(R.string.menu_source_view))
            scenario.await { !model(it).isSourceViewMode && !it.source.switching &&
                listManager(it).findFirstVisibleItemPosition() == 50 }
            scenario.onActivity { assertFalse(model(it).hasUnsavedChanges) }
        }
    }

    @Test fun recreationPreservesTheSearchCursorOptionsAndUnsavedHistory() = editor { scenario ->
        scenario.onActivity {
            val row = model(it).subtitleEntries.last()
            assertTrue(it.edits.commitSingleEdit(EditorEntryEdit.Text(row.stableId, "First again")))
        }
        editMenu(context.getString(R.string.menu_search))
        input(0, "First")
        input(1, "Found")
        compose.onNodeWithContentDescription(context.getString(R.string.search_match_case)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.search_whole_word)).performClick()
        click(context.getString(R.string.search_next))
        val count = context.getString(R.string.search_result_position, 2, 2)
        compose.onNodeWithText(count).assertExists()
        scenario.recreate()
        scenario.await { list(it).adapter?.itemCount == 3 && it.testSearch.state.visible }
        compose.onNodeWithText(count).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.search_match_case)).assertIsOn()
        compose.onNodeWithContentDescription(context.getString(R.string.search_whole_word)).assertIsOn()
        click(context.getString(R.string.activity_editor_text_01))
        scenario.await { model(it).subtitleEntries.last().text == "Found again" }
        scenario.onActivity {
            assertEquals("First", model(it).subtitleEntries.first().text)
            assertTrue(model(it).hasUnsavedChanges)
            it.edits.undo()
            assertEquals("First again", model(it).subtitleEntries.last().text)
            it.edits.undo()
            assertEquals("Third", model(it).subtitleEntries.last().text)
        }
    }

    @Test fun restoredSelectionSurvivesUndoAndDoesNotLeakIntoAnotherDocument() = editor { scenario ->
        scenario.row(1) { it.performClick() }
        scenario.recreate()
        scenario.await { (list(it).adapter as com.subtitleedit.adapter.SubtitleAdapter).getSelectedPositions() == setOf(1) }
        scenario.onActivity {
            val adapter = list(it).adapter as com.subtitleedit.adapter.SubtitleAdapter
            assertFalse(model(it).hasUnsavedChanges)
            it.edits.undo()
            assertEquals(0, adapter.getSelectedCount())
            it.edits.redo()
            assertTrue(adapter.isSelected(1))
            it.parseTestSubtitle(srt.replace("Second", "New row"), "other.srt")
            assertTrue(model(it).historySelectionSnapshot.isEmpty())
            assertEquals(0, adapter.getSelectedCount())
            assertFalse(model(it).hasUnsavedChanges)
        }
        scenario.await { list(it).findViewHolderForAdapterPosition(1) != null }
        compose.onNodeWithContentDescription("取消选择").assertDoesNotExist()
    }

    @Test fun loadingPopupSkipsBriefUpdatesAndStaysCompact() = editor { scenario ->
        val popup = compose.onNodeWithTag("editorLoading")
        scenario.onActivity { activity ->
            activity.renderer.showListLoading()
            activity.window.decorView.postDelayed({ activity.renderer.hideLoading() }, 50)
        }
        scenario.await { !it.renderer.loading }
        popup.assertDoesNotExist()
        scenario.onActivity { it.renderer.showListLoading() }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("editorLoading").fetchSemanticsNodes().isNotEmpty()
        }
        popup.assertIsDisplayed()
        val bounds = popup.getUnclippedBoundsInRoot()
        assertTrue(bounds.right - bounds.left < 280.dp && bounds.bottom - bounds.top < 100.dp)
        scenario.onActivity { it.renderer.hideLoading() }
        popup.assertDoesNotExist()
    }

    @Test fun deferredBulkEditCannotRunOnTheNextDocument() = editor { scenario ->
        var invoked = false
        scenario.onActivity {
            assertTrue(it.renderer.deferLargeEdit(2000) { invoked = true })
            it.parseTestSubtitle(srt.replace("First", "Current"), "current.srt")
        }
        scenario.await { !it.renderer.loading && list(it).findViewHolderForAdapterPosition(0) != null }
        compose.waitForIdle()
        scenario.onActivity {
            assertFalse(invoked)
            assertEquals("Current", model(it).subtitleEntries.first().text)
            assertNull(model(it).peekUndo())
        }
    }

    @Test fun activeSearchFollowsTheSourceAndListModes() = editor { scenario ->
        editMenu(context.getString(R.string.menu_search))
        input(0, "Second")
        val count = context.getString(R.string.search_result_position, 1, 1)
        compose.onNodeWithText(count).assertExists()
        editMenu(context.getString(R.string.menu_source_view))
        scenario.await { model(it).isSourceViewMode && !it.source.switching }
        compose.onNodeWithText(count).assertExists()
        editMenu(context.getString(R.string.menu_source_view))
        scenario.await { !model(it).isSourceViewMode && !it.source.switching }
        compose.onNodeWithText(count).assertExists()
    }

    @Test fun offsetAndPartialMergeUseSeparateHistorySteps() = editor { scenario ->
        scenario.menu(1)
        click("时间偏移")
        input(0, "-250")
        click(context.getString(R.string.confirm))
        scenario.await { model(it).subtitleEntries[1].startTime == 2750L }
        editMenu(context.getString(R.string.menu_merge_subtitles))
        input(0, "750")
        click(context.getString(R.string.confirm))
        compose.onNodeWithText("字幕桥接预览").assertExists()
        click("First；Second")
        input(0, "Merged")
        click(context.getString(R.string.confirm))
        click("应用")
        scenario.await { model(it).subtitleEntries.size == 2 && model(it).subtitleEntries[0].text == "Merged" }
        editMenu(context.getString(R.string.menu_undo))
        scenario.await { model(it).subtitleEntries.size == 3 && model(it).subtitleEntries[1].startTime == 2750L }
        editMenu(context.getString(R.string.menu_undo))
        scenario.await { model(it).subtitleEntries[1].startTime == 3000L }
    }

    @Test fun editsMadeDuringAsyncOpenAndSaveWinOverStaleCompletions() = editor { scenario ->
        val incoming = File.createTempFile("editor-pending", ".srt", context.cacheDir)
        val target = File.createTempFile("editor-save", ".srt", context.cacheDir)
        try {
            incoming.writeText(srt.replace("First", "from another file"))
            scenario.onActivity {
                val model = model(it)
                it.documents.openUri(Uri.fromFile(incoming))
                val id = model.subtitleEntries.first().stableId
                assertNotNull(model.commitSingleEdit(EditorEntryEdit.Text(id, "edited during open"), emptySet()))
            }
            scenario.await { !it.documents.opening }
            scenario.onActivity {
                val model = model(it)
                assertNull(model.documentUri)
                assertEquals("edited during open", model.subtitleEntries.first().text)
                model.saveCoordinator.begin(SaveContinuation.FINISH, chooseDestination = true)
                it.documents.onDestination(Uri.fromFile(target))
                val id = model.subtitleEntries.first().stableId
                assertNotNull(model.commitSingleEdit(EditorEntryEdit.Text(id, "edited during save"), emptySet()))
            }
            scenario.await { !it.documents.saving }
            scenario.onActivity {
                assertFalse(it.isFinishing)
                assertTrue(model(it).hasUnsavedChanges)
                assertEquals("edited during save", model(it).subtitleEntries.first().text)
                assertEquals(Uri.fromFile(target).toString(), model(it).documentUri)
            }
            assertTrue(target.readText().contains("edited during open"))
            assertFalse(target.readText().contains("edited during save"))
        } finally {
            incoming.delete()
            target.delete()
        }
    }

    @Test fun staleDestinationsAndServiceResultsCannotOverwriteAnotherFile() = editor { scenario ->
        val target = File.createTempFile("editor-late-destination", ".srt", context.cacheDir)
        try {
            target.writeText("untouched")
            scenario.onActivity {
                val model = model(it)
                val preview = buildTranslationPreviewItems(listOf(model.subtitleEntries.first() to 0), listOf("stale"))
                val groups = EditorMergeController.groups(model.subtitleEntries, 2000)
                model.saveCoordinator.begin(SaveContinuation.FINISH, chooseDestination = true)
                // The next file has the same text and positions but independent stable IDs.
                it.parseTestSubtitle(srt, "another.srt")
                it.documents.onDestination(Uri.fromFile(target))
                it.edits.applyPreviewTexts(preview, "翻译")
                it.rows.applyMergedPreview(groups, EditorMergeController.preview(groups))
                assertEquals(SaveContinuation.NONE, model.saveCoordinator.pending)
                assertFalse(it.documents.saving)
                assertFalse(model.hasUnsavedChanges)
                assertNull(model.documentUri)
                assertEquals(listOf("First", "Second", "Third"), model.subtitleEntries.map { row -> row.text })
                assertNull(model.peekUndo())
            }
            assertEquals("untouched", target.readText())
        } finally {
            target.delete()
        }
    }

    @Test fun completingSaveAsCannotRedirectANewerDocument() = editor { scenario ->
        val target = File.createTempFile("editor-old-destination", ".srt", context.cacheDir)
        try {
            scenario.onActivity {
                model(it).saveCoordinator.begin(SaveContinuation.NONE, chooseDestination = true)
                it.documents.onDestination(Uri.fromFile(target))
                it.parseTestSubtitle(srt.replace("First", "New"), "other.srt")
            }
            scenario.await { !it.documents.saving }
            scenario.onActivity {
                assertNull(model(it).documentUri)
                assertEquals("New", model(it).subtitleEntries.first().text)
            }
            assertTrue(target.readText().contains("First"))
        } finally {
            target.delete()
        }
    }

    @Test fun saveAsMenuHonorsCancelledPickerAndThenWritesOnlyTheChosenTarget() = editor { scenario ->
        fun choose(result: Instrumentation.ActivityResult) = withPickerResult(FilePickerActivity::class.java, result) {
            fileMenu(R.string.menu_save_as)
        }

        val target = File.createTempFile("editor-picker-", ".srt", context.cacheDir)
        try {
            target.writeText("unchanged")
            scenario.row { it.findViewById<View>(R.id.tvSubtitleText).performClick() }
            input(0, "Picker saved")
            click(context.getString(R.string.confirm))
            choose(Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
            scenario.onActivity {
                assertTrue(model(it).hasUnsavedChanges)
                assertNull(model(it).documentUri)
                assertFalse(it.documents.saving)
            }
            assertEquals("unchanged", target.readText())

            choose(Instrumentation.ActivityResult(Activity.RESULT_OK, AppFilePickerContracts.result(listOf(target))))
            scenario.await {
                !it.documents.saving && model(it).documentUri == Uri.fromFile(target).toString() &&
                    !model(it).hasUnsavedChanges
            }
            assertTrue(target.readText().contains("Picker saved"))
        } finally {
            target.delete()
        }
    }

    @Test fun draftPickerOnlyReplacesContentAfterApprovalAndKeepsTheSaveTarget() = editor { scenario ->
        val target = File.createTempFile("editor-original-", ".srt", context.cacheDir)
        val preview = File.createTempFile("editor-preview-", ".srt", context.cacheDir)
        val uri = Uri.fromFile(target)
        try {
            target.writeText(srt)
            scenario.onActivity { it.documents.openUri(uri) }
            scenario.await { model(it).documentUri == uri.toString() && !it.documents.opening }
            fun chooseDraft() {
                preview.writeText(srt.replace("First", "草稿第一行"))
                val data = Intent().putExtra(DraftPreviewActivity.EXTRA_PREVIEW_FILE_PATH, preview.absolutePath)
                    .putExtra(DraftsActivity.EXTRA_DRAFT_FILE_NAME, "草稿.srt")
                withPickerResult(DraftsActivity::class.java, Instrumentation.ActivityResult(Activity.RESULT_OK, data)) {
                    editMenu(context.getString(R.string.menu_drafts))
                }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText("加载草稿").fetchSemanticsNodes().isNotEmpty()
                }
                assertFalse(preview.exists())
            }
            chooseDraft()
            click(context.getString(R.string.cancel))
            scenario.onActivity {
                assertEquals("First", model(it).subtitleEntries.first().text)
                assertFalse(model(it).hasUnsavedChanges)
            }
            chooseDraft()
            click("确定")
            scenario.await { !it.documents.opening && model(it).subtitleEntries.first().text == "草稿第一行" }
            scenario.onActivity {
                assertEquals(target.name, model(it).documentTitle)
                assertEquals(uri.toString(), model(it).documentUri)
                assertTrue(model(it).hasUnsavedChanges)
            }
            assertEquals(srt, target.readText())
            fileMenu(R.string.menu_save)
            scenario.await { !it.documents.saving && !model(it).hasUnsavedChanges }
            assertTrue(target.readText().contains("草稿第一行"))
        } finally {
            preview.delete()
            target.delete()
        }
    }

    @Test fun encodingMenuCanCancelSaveAndReloadTheChosenCharset() = editor { scenario ->
        val target = File.createTempFile("editor-charset-", ".srt", context.cacheDir)
        val uri = Uri.fromFile(target)
        try {
            target.writeText(srt)
            scenario.onActivity { it.documents.openUri(uri) }
            scenario.await { model(it).documentUri == uri.toString() && !it.documents.opening }
            fun chooseEncoding(encoding: String, action: String) {
                fileMenu(R.string.menu_encoding)
                click(encoding)
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText("切换编码").fetchSemanticsNodes().isNotEmpty()
                }
                click(action)
            }
            chooseEncoding("UTF-16", context.getString(R.string.cancel))
            scenario.onActivity { assertEquals(Charsets.UTF_8, model(it).currentCharset) }
            assertEquals(srt, target.readText())
            scenario.row { it.findViewById<View>(R.id.tvSubtitleText).performClick() }
            input(0, "双字节文本")
            click(context.getString(R.string.confirm))
            chooseEncoding("UTF-16", "保存")
            scenario.await { !it.documents.saving && !model(it).hasUnsavedChanges }
            assertTrue(target.readText(Charsets.UTF_16).contains("双字节文本"))
            scenario.onActivity { assertEquals(Charsets.UTF_16, model(it).currentCharset) }
            // Picking the active encoding closes the selector without asking to convert.
            fileMenu(R.string.menu_encoding)
            click("UTF-16")
            compose.onNodeWithText("切换编码").assertDoesNotExist()
            target.writeText(srt.replace("First", "重新加载"), Charsets.UTF_8)
            chooseEncoding("UTF-8", "重载")
            scenario.await { !it.documents.opening && model(it).subtitleEntries.first().text == "重新加载" }
            scenario.onActivity {
                assertEquals(Charsets.UTF_8, model(it).currentCharset)
                assertEquals(uri.toString(), model(it).documentUri)
                assertFalse(model(it).hasUnsavedChanges)
            }
        } finally {
            target.delete()
        }
    }

    @Test fun uriOpenAndSaveAsUseLatestDocumentAndKeepTheOriginal() {
        val dir = File(context.cacheDir, "editor-io-" + System.nanoTime()).apply { check(mkdir()) }
        try {
            val first = File(dir, "first.srt").apply { writeText(srt.repeat(1000)) }
            val latest = File(dir, "latest.srt").apply { writeText(srt) }
            val target = File(dir, "copy.srt")
            ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
                scenario.onActivity {
                    it.documents.openUri(Uri.fromFile(first))
                    it.documents.openUri(Uri.fromFile(latest))
                }
                scenario.await { model(it).documentUri == Uri.fromFile(latest).toString() && list(it).adapter?.itemCount == 3 }
                scenario.row { it.findViewById<View>(R.id.tvSubtitleText).performClick() }
                input(0, "saved copy")
                click(context.getString(R.string.confirm))
                scenario.onActivity {
                    model(it).saveCoordinator.begin(SaveContinuation.NONE, chooseDestination = true)
                    it.documents.onDestination(Uri.fromFile(target))
                }
                scenario.await { model(it).documentUri == Uri.fromFile(target).toString() && !model(it).hasUnsavedChanges }
                assertTrue(target.readText().contains("saved copy"))
                assertEquals(srt, latest.readText())
                lateinit var previous: List<com.subtitleedit.model.SubtitleEntry>
                scenario.onActivity {
                    previous = model(it).subtitleEntries
                    it.documents.openUri(Uri.fromFile(target))
                }
                scenario.await { model(it).subtitleEntries !== previous && model(it).documentTitle == target.name &&
                    model(it).subtitleEntries.first().text == "saved copy" }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
