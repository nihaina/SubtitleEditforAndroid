package com.subtitleedit

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.util.SubtitleParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LrcConversionWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun batchConversionDeletesRowsPreservesTheSignedOffsetAndKeepsTheLrcGap() = withFixture { root ->
        val lyrics = File(root, "batch.lrc").apply { writeText("[0:01]Delete\n[0:03]Keep\n[0:05]Last\n") }
        val target = File(root, "batch.srt")
        val preferences = context.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val savedOutput = preferences.getString("output_directory_batch_convert", null)
        val savedSourceFolder = preferences.all["save_to_source_directory_batch_convert"] as? Boolean
        try {
            ActivityScenario.launch(BatchConvertActivity::class.java).use { scenario ->
                scenario.onActivity {
                    val model = ViewModelProvider(it)[BatchConvertViewModel::class.java]
                    model.addFiles(listOf(Uri.fromFile(lyrics)))
                    model.setSaveToSourceDirectory(false)
                    model.selectOutputDirectory(Uri.fromFile(root))
                }
                click(R.string.target_format)
                compose.onNodeWithText("SRT").performClick()
                click(R.string.subtitle_conversion_options)
                checkOperation(R.string.subtitle_conversion_delete_lines)
                checkOperation(R.string.subtitle_conversion_offset)
                compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("3500")
                compose.onNodeWithText(context.getString(R.string.subtitle_conversion_offset_backward))
                    .performScrollTo().performClick()
                click(R.string.confirm)
                click(R.string.start_convert)
                compose.waitUntil(10_000L) { target.isFile }
                val output = target.readText()
                val lines = output.lines()
                assertEquals("-00:00:00,500 --> 00:00:01,476", lines[1])
                assertEquals("Keep", lines[2])
                assertEquals("00:00:01,500", lines[5].substringBefore(" --> "))
                assertEquals("Last", lines[6])
            }
        } finally {
            val editor = preferences.edit().putString("output_directory_batch_convert", savedOutput)
            if (savedSourceFolder == null) editor.remove("save_to_source_directory_batch_convert")
            else editor.putBoolean("save_to_source_directory_batch_convert", savedSourceFolder)
            editor.commit()
        }
    }

    @Test
    fun directoryQuickConversionAppliesTheSameOptionsAndKeepsTheOriginal() = withFixture { root ->
        val text = "[0:01]<i>First</i>\n[0:03]Second\n"
        val lyrics = File(root, "quick.lrc").apply { writeText(text) }
        val target = File(root, "quick.srt")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                invoke(it, "enterSelectionMode", arrayOf(File::class.java), lyrics)
                invoke(it, "showSubtitleFormatConvertDialog")
            }
            click(R.string.dialog_subtitle_convert_keep_original)
            compose.onNodeWithText(context.getString(R.string.subtitle_conversion_options), substring = true).performClick()
            checkOperation(R.string.subtitle_conversion_remove_formatting)
            click(R.string.subtitle_conversion_format_italic)
            click(R.string.confirm)
            click(R.string.start_convert)
            compose.waitUntil(10_000L) { target.isFile && target.length() > 0 }

            val entries = SubtitleParser.parseSRT(target.readText())
            assertEquals("First", entries.first().text)
            assertEquals(2_976L, entries.first().endTime)
            assertEquals(text, lyrics.readText())
        }
    }

    private fun click(resource: Int) = compose.onNodeWithText(context.getString(resource)).performClick()

    private fun checkOperation(resource: Int) =
        compose.onNodeWithContentDescription(context.getString(resource)).performScrollTo().performClick()

    private fun invoke(target: Any, name: String, types: Array<Class<*>> = emptyArray(), vararg args: Any) =
        target.javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(target, *args)

    private fun withFixture(run: (File) -> Unit) {
        val root = File(context.cacheDir, "lrc-conversion-" + System.nanoTime()).apply { check(mkdirs()) }
        try {
            run(root)
        } finally {
            root.deleteRecursively()
        }
    }
}
