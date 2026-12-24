package com.subtitleedit

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.view.SourceEditorView
import com.subtitleedit.view.WaveformTimelineView
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LrcEditorWaveformTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun deletingAnLrcEndKeepsTheWaveformAdjacentAfterSaveAndReopen() = withFixture { root ->
        val audio = File(root, "test.wav").apply { writeBytes(pcmWave()) }
        val marker = "[0:02]\n"
        val lyrics = File(root, "test.lrc").apply {
            writeText("[0:01]First\n" + marker + "[0:03]Second\n[0:05]Third\n")
        }
        val intent = Intent(context, EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_IS_AUDIO_FILE, true)
            .putExtra(EditorActivity.EXTRA_FILE_PATH, audio.path)
            .putExtra(EditorActivity.EXTRA_SUBTITLE_FILE_PATH, lyrics.path)

        ActivityScenario.launch<EditorActivity>(intent).use { scenario ->
            awaitEditor(scenario) { waveform(it).getSubtitles().size == 3 }
            scenario.onActivity { activity ->
                assertEquals(listOf(2_000L, 5_000L), waveformEnds(activity))
                activity.source.toggleSourceView()
            }
            awaitEditor(scenario) { it.findViewById<SourceEditorView>(R.id.etSourceView).isShown }
            scenario.onActivity { activity ->
                val editor = activity.findViewById<SourceEditorView>(R.id.etSourceView)
                val source = editor.getDocumentText()
                val terminator = source.lineSequence().first { it == "[0:02]" || it == "[00:02.00]" } + "\n"
                val start = source.indexOf(terminator)
                assertTrue(start >= 0)
                invoke(editor, "replaceDocumentRange", arrayOf(Pair::class.java, String::class.java),
                    start to start + terminator.length, "")
            }
            awaitEditor(scenario) { waveform(it).getSubtitles().firstOrNull()?.endTime == 3_000L }
            scenario.onActivity {
                assertEquals(listOf(3_000L, 5_000L), waveformEnds(it))
                it.source.toggleSourceView()
            }
            awaitEditor(scenario) { !ViewModelProvider(it)[EditorViewModel::class.java].isSourceViewMode }
            compose.onNodeWithContentDescription(context.getString(R.string.menu_file)).performClick()
            compose.onNodeWithText(context.getString(R.string.menu_save)).performClick()
            compose.waitUntil(10_000L) { marker.trim() !in lyrics.readText() && "[00:02.00]" !in lyrics.readText() }
            scenario.onActivity { it.finish() }
            compose.waitUntil(5000) { scenario.state == Lifecycle.State.DESTROYED }
        }

        ActivityScenario.launch<EditorActivity>(intent).use { scenario ->
            awaitEditor(scenario) { waveform(it).getSubtitles().size == 3 }
            scenario.onActivity { assertEquals(listOf(3_000L, 5_000L), waveformEnds(it)) }
            scenario.onActivity { it.finish() }
            compose.waitUntil(5000) { scenario.state == Lifecycle.State.DESTROYED }
        }
    }

    private fun waveform(activity: EditorActivity): WaveformTimelineView =
        activity.findViewById(R.id.waveformTimelineView)

    private fun waveformEnds(activity: EditorActivity) =
        waveform(activity).getSubtitles().take(2).map { it.endTime }

    private fun awaitEditor(scenario: ActivityScenario<EditorActivity>, predicate: (EditorActivity) -> Boolean) {
        compose.waitUntil(20_000L) {
            var ready = false
            scenario.onActivity { ready = predicate(it) }
            ready
        }
    }

    private fun invoke(target: Any, name: String, types: Array<Class<*>> = emptyArray(), vararg args: Any) =
        target.javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(target, *args)

    private fun withFixture(run: (File) -> Unit) {
        val settings = com.subtitleedit.util.SettingsManager.getInstance(context)
        val original = settings.editorGeneral
        val root = File(context.cacheDir, "lrc-conversion-" + System.nanoTime()).apply { check(mkdirs()) }
        try {
            // Exercise the legacy end-marker-only interpretation when blank cues are hidden.
            settings.editorGeneral = original.copy(removeBlanks = true)
            run(root)
        } finally {
            settings.editorGeneral = original
            root.deleteRecursively()
        }
    }

    private fun pcmWave(): ByteArray {
        val sampleRate = 8_000
        val dataSize = sampleRate * 7 * 2
        return ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataSize)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(dataSize)
            repeat(dataSize / 2) { putShort(if (it % 80 < 40) 500 else -500) }
        }.array()
    }
}
