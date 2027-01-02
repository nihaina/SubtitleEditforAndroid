package com.subtitleedit

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.usecase.DownloadedAsrModel
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.AsrModelDownloadInstaller
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.AsrReleases
import com.subtitleedit.util.SettingsBackupManager
import com.subtitleedit.util.settings.AsrModelSettings
import org.json.JSONObject
import org.junit.Assert.assertFalse
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpeechModelChoiceTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<SubtitleEditApplication>()
    private val settings get() = SettingsManager.getInstance(app)

    private fun isolated(block: () -> Unit) {
        assumeTrue(app.packageName.endsWith(".ci"))
        val prefs = app.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE)
        val before = prefs.all
        val original = ModelDirectoryManager.softwareDirectory()
        try {
            ModelDirectoryManager.setSoftwareDirectory(folder.root)
            block()
        } finally {
            ModelDirectoryManager.setSoftwareDirectory(original)
            val editor = prefs.edit()
            for (key in prefs.all.keys + before.keys) {
                if (prefs.all[key] == before[key]) continue
                when (val value = before[key]) {
                    null -> editor.remove(key)
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                }
            }
            editor.apply()
        }
    }

    private fun file(name: String) = folder.newFile(name).apply { writeText("test") }

    private fun awaitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun option(choice: AsrModelChoice) =
        compose.onNode(hasText(choice.label) and hasAnyAncestor(isDialog()))

    @Test fun pickerUpdatesLanguageWarningAndSettingsWithoutLosingFiles() = isolated {
        AsrModelChoice.SENSEVOICE.select(settings)
        settings.clearSenseVoiceModelPaths(SettingsManager.SENSEVOICE_PROVIDER_CPU)
        val bundle = AsrReleases.ja
        val directory = folder.newFolder(bundle.name)
        // Sparse placeholders exercise readiness without copying the full model into an APK.
        bundle.files.forEach { spec ->
            val f = directory.resolve(spec.path)
            f.parentFile?.mkdirs()
            RandomAccessFile(f, "rw").use { it.setLength(spec.bytes) }
        }
        settings.setParakeetCtcModelPath(Uri.fromFile(directory.resolve("encoder.int8.onnx")).toString())
        settings.setParakeetCtcTokensPath(Uri.fromFile(directory.resolve("tokens.txt")).toString())
        val warning = app.getString(R.string.speech_to_subtitle_asr_model_required)
        val picker = app.getString(R.string.speech_to_subtitle_recognition_model)
        val language = app.getString(R.string.activity_speech_to_subtitle_text_03)
        val start = app.getString(R.string.start_convert)
        val source = Uri.fromFile(file("source.wav"))
        ActivityScenario.launch(SpeechToSubtitleActivity::class.java).use { scenario ->
            scenario.onActivity {
                val vm = ViewModelProvider(it)[SpeechToSubtitleViewModel::class.java]
                vm.selectFiles(listOf(source))
                vm.selectLanguage("中文")
            }
            compose.onNodeWithText(warning).assertIsDisplayed()
            val row = compose.onNodeWithText(picker).assertIsDisplayed()
            assertTrue(row.fetchSemanticsNode().boundsInRoot.bottom <=
                compose.onNodeWithText(language).fetchSemanticsNode().boundsInRoot.top)
            compose.onNodeWithText(start).assertIsNotEnabled()
            row.assertIsEnabled().performClick()
            compose.onNodeWithText(app.getString(R.string.speech_to_subtitle_choose_model)).assertIsDisplayed()
            for (choice in AsrModelChoice.supported(app)) {
                option(choice).assertIsEnabled()
            }
            option(AsrModelChoice.SENSEVOICE).assertIsSelected()
            option(AsrModelChoice.PARAKEET_CTC).assertIsNotSelected().performScrollTo().performClick()
            option(AsrModelChoice.PARAKEET_CTC).assertIsSelected()
            option(AsrModelChoice.SENSEVOICE).assertIsNotSelected()
            assertEquals(AsrModelChoice.SENSEVOICE, AsrModelChoice.current(settings))
            compose.onNodeWithText(app.getString(R.string.confirm)).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText("日语").assertIsNotEnabled()
            compose.onNodeWithText(warning).assertDoesNotExist()
            compose.onNodeWithText("source.wav").assertExists()
            compose.onNodeWithText(start).assertIsEnabled()
            assertEquals(AsrModelChoice.PARAKEET_CTC, AsrModelChoice.current(settings))
            row.performClick()
            option(AsrModelChoice.PARAKEET_CTC).assertIsSelected()
            option(AsrModelChoice.SENSEVOICE).performScrollTo().performClick()
            assertEquals(AsrModelChoice.PARAKEET_CTC, AsrModelChoice.current(settings))
            compose.onNodeWithText(warning).assertDoesNotExist()
            compose.onNodeWithText(start).assertIsEnabled()
            compose.onNodeWithText(app.getString(R.string.confirm)).performClick()
            compose.onNodeWithText(warning).assertIsDisplayed()
            compose.onNodeWithText(start).assertIsNotEnabled()
            compose.onNodeWithText(language).assertIsEnabled()
            assertEquals(AsrModelChoice.SENSEVOICE, AsrModelChoice.current(settings))
            compose.onNodeWithContentDescription(app.getString(R.string.activity_settings_text_03)).performClick()
            awaitText(app.getString(R.string.asr_timeline_settings_title, "SenseVoice"))
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            awaitText(picker)
            compose.onNodeWithText("source.wav").assertExists()
            compose.onNodeWithText(AsrModelChoice.SENSEVOICE.label).assertExists()
        }
    }

    @Test fun modelDialogKeepsSelectionOnCancelAndBack() = isolated {
        AsrModelChoice.QWEN_LARGE.select(settings)
        val picker = app.getString(R.string.speech_to_subtitle_recognition_model)
        ActivityScenario.launch(SpeechToSubtitleActivity::class.java).use { scenario ->
            compose.onNodeWithText(picker).performClick()
            option(AsrModelChoice.QWEN_LARGE).assertIsSelected()
            option(AsrModelChoice.QWEN_SMALL).assertIsNotSelected().performScrollTo().performClick()
            assertEquals(AsrModelChoice.QWEN_LARGE, AsrModelChoice.current(settings))
            scenario.recreate()
            option(AsrModelChoice.QWEN_SMALL).assertIsSelected()
            compose.onNodeWithText(app.getString(R.string.cancel)).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            assertEquals(AsrModelChoice.QWEN_LARGE, AsrModelChoice.current(settings))

            compose.onNodeWithText(picker).performClick()
            option(AsrModelChoice.SENSEVOICE).performScrollTo().performClick()
            assertEquals(AsrModelChoice.QWEN_LARGE, AsrModelChoice.current(settings))
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onNode(isDialog()).assertDoesNotExist()
            assertEquals(AsrModelChoice.QWEN_LARGE, AsrModelChoice.current(settings))
        }
    }

    @Test fun managementOpensItsOwnConfigurationAndKeepsRecognitionChoice() = isolated {
        AsrModelChoice.SENSEVOICE.select(settings)
        ActivityScenario.launch(ModelManagementActivity::class.java).use { scenario ->
            compose.onNodeWithText("通用推理设置").assertDoesNotExist()
            compose.onAllNodesWithText(app.getString(R.string.activity_model_settings_text_09))[0].performClick()
            compose.onNodeWithText("Parakeet").performClick()
            compose.onNodeWithText("CTC").performClick()
            assertEquals(AsrModelChoice.SENSEVOICE, AsrModelChoice.current(settings))
            scenario.recreate()
            awaitText("CTC")
            compose.onAllNodesWithText(app.getString(R.string.activity_model_settings_text_08))[0].performClick()
            awaitText(app.getString(R.string.asr_timeline_settings_title, "Parakeet"))
            compose.onNodeWithText(app.getString(R.string.parakeet_hotwords_save)).assertDoesNotExist()
            assertEquals(AsrModelChoice.SENSEVOICE, AsrModelChoice.current(settings))
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            awaitText("CTC")
        }
    }

    @Test fun parakeetTdtHotwordsRemainEditableAndRequireExplicitSave() = isolated {
        AsrModelChoice.SENSEVOICE.select(settings)
        settings.setSpeechHotwordsEnabled(false)
        settings.setSpeechHotwords("initial")
        val intent = android.content.Intent(app, ParakeetSettingsActivity::class.java)
            .putExtra(AsrSettingsNavigation.EXTRA_MODEL, AsrModelChoice.PARAKEET_TDT.name)
        ActivityScenario.launch<ParakeetSettingsActivity>(intent).use { scenario ->
            compose.onNodeWithText(app.getString(R.string.qwen3_asr_use_hotwords))
                .performScrollTo().assertIsOff().performClick().assertIsOn()
            compose.onNodeWithText("initial").performScrollTo().performTextReplacement("Parakeet")
            assertTrue(settings.isSpeechHotwordsEnabled())
            assertEquals("initial", settings.getSpeechHotwords())
            scenario.recreate()
            compose.onNodeWithText("Parakeet").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.parakeet_hotwords_save)).performScrollTo().performClick()
            assertEquals("Parakeet", settings.getSpeechHotwords())
            assertEquals(AsrModelChoice.SENSEVOICE, AsrModelChoice.current(settings))
        }
    }

    @Test fun downloadsWriteOnlyTheTargetFilesAndKeepActiveVariants() = isolated {
        val installer = AsrModelDownloadInstaller(app, app.dependencies.modelRepository)
        AsrModelChoice.SENSEVOICE_NPU.select(settings)
        AsrModelChoice.FUNASR_NPU.select(settings)
        AsrModelChoice.QWEN_LARGE.select(settings)
        val cpu = file("cpu.onnx")
        installer.selectModel(DownloadedAsrModel.SenseVoice(
            ModelDownloader.SENSEVOICE_CPU_MODEL, ModelDownloader.SenseVoiceFiles(cpu, file("cpu.txt"))
        ))
        installer.selectModel(DownloadedAsrModel.FunAsrNano(folder.root))
        val encoder = file("encoder.onnx")
        installer.selectModel(DownloadedAsrModel.Qwen3Asr(
            ModelDownloader.QWEN3_ASR_0_6B_MODEL,
            ModelDownloader.Qwen3AsrFiles(file("conv.onnx"), encoder, file("decoder.onnx"), folder.newFolder("tokenizer"))
        ))
        assertEquals(AsrModelChoice.QWEN_LARGE, AsrModelChoice.current(settings))
        assertEquals(SettingsManager.SENSEVOICE_PROVIDER_NPU, settings.getSenseVoiceProvider())
        assertTrue(settings.isFunAsrNpuEnabled())
        assertEquals(Uri.fromFile(cpu).toString(), AsrModelChoice.SENSEVOICE.paths(settings).encoder)
        assertEquals(Uri.fromFile(encoder).toString(), AsrModelChoice.QWEN_SMALL.paths(settings).encoder)
        assertEquals(SettingsManager.ASR_MODEL_TYPES, AsrModelChoice.supported(app).map { it.type }.toSet())
        for (choice in AsrModelChoice.supported(app)) {
            choice.select(settings)
            assertEquals(choice, AsrModelChoice.current(settings))
        }
    }
    @Test fun firstUpgradeRetiresOldPathsOnlyOnceAndKeepsUnchangedFunAsrBase() = isolated {
        val name = "test-asr-upgrade-" + System.nanoTime()
        val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val state = AsrModelSettings(prefs)
            val old = file("old.onnx")
            val baseKey = "funasr_nano_model_path"
            val keys = state.modelPathGroups().flatten() +
                listOf("whisper_encoder_path", "whisper_decoder_path", "whisper_tokens_path")
            val editor = prefs.edit()
                .putString("asr_model_type", "whisper")
                .putInt("stt_whisper_threads", 6)
                .putBoolean("funasr_nano_npu_enabled", true)
            keys.forEach { editor.putString(it, old.path) }
            editor.apply()
            state.migrateAsrPaths()
            assertTrue(keys.filterNot { it == baseKey }.none(prefs::contains))
            assertEquals(old.path, state.getFunAsrNanoModelPath())
            assertEquals(SettingsManager.ASR_MODEL_SENSEVOICE, state.getAsrModelType())
            assertEquals(6, state.getSpeechAsrThreads())
            assertFalse(state.isFunAsrNpuEnabled())
            assertEquals("test", old.readText())
            state.setHaasEncoderPath("new")
            state.migrateAsrPaths()
            assertEquals("new", state.getHaasEncoderPath())
        } finally {
            app.deleteSharedPreferences(name)
        }
    }

    @Test fun backupCannotReactivateReadableOldWeights() = isolated {
        fun reference(name: String) = JSONObject().put("type", "string")
            .put("value", Uri.fromFile(file(name)).toString())
        val saved = AsrModelChoice.SENSEVOICE.paths(settings)
        val fields = JSONObject()
            .put("sensevoice_model_path", reference("model.int8.onnx"))
            .put("sensevoice_tokens_path", reference("tokens.txt"))
        val result = SettingsBackupManager.restore(
            app, JSONObject().put("schemaVersion", 1).put("settings", fields).toString()
        )
        assertEquals(2, result.skippedPaths)
        assertEquals(saved, AsrModelChoice.SENSEVOICE.paths(settings))
        assertEquals("test", folder.root.resolve("model.int8.onnx").readText())
    }
}
