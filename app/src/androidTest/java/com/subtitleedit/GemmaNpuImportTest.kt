package com.subtitleedit

import android.net.Uri
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.subtitleedit.chat.ChatBackendConfig
import com.subtitleedit.chat.ChatConversation
import com.subtitleedit.feature.ui.LlmModelImportAction
import com.subtitleedit.feature.ui.ModelImportDialogUi
import com.subtitleedit.localllm.GemmaModelSelection
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.ModelDirectoryManager
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.SettingsBackupManager
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.RestoreSkipReason
import com.subtitleedit.util.settings.KEY_LLM_NPU_ENABLED
import com.subtitleedit.util.settings.KEY_LLM_NPU_OPTION
import com.subtitleedit.util.settings.KEY_LLM_NPU_PATH
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GemmaNpuImportTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<SubtitleEditApplication>()
    private val settings = SettingsManager.getInstance(app)
    private val soc = GemmaNpuModels.deviceSoc()

    private fun isolated(block: () -> Unit) {
        assumeTrue(app.packageName.endsWith(".ci"))
        val old = settings.exportSettingsSnapshot().filterKeys { it.startsWith("llm_") }
        try {
            settings.setLlmNpuEnabled(false)
            settings.clearLlmModelPath(false)
            settings.clearLlmModelPath(true)
            settings.setLlmGpuPreferred(true)
            settings.setLlmMtpEnabled(true)
            block()
        } finally {
            runBlocking { LocalLlmEngine.unload() }
            settings.clearLlmModelPath(false)
            settings.clearLlmModelPath(true)
            settings.restoreSettingsSnapshot(old)
            // Instrumentation can stop the process before SharedPreferences.apply reaches disk.
            check(app.getSharedPreferences("subtitle_edit_settings", 0).edit().commit())
        }
    }

    @Test fun switchProviderAndCheckCatalogAndSettings() = isolated {
        ActivityScenario.launch(ModelManagementActivity::class.java).use { scenario ->
            lateinit var controller: LlmModelImportController
            scenario.onActivity { controller = ViewModelProvider(it)[ModelManagementViewModel::class.java].llmImport }
            val npuLabel = if (GemmaNpuModels.available) R.string.model_mgmt_llm_npu_description
                else R.string.model_mgmt_llm_npu_unavailable
            compose.onNodeWithContentDescription(app.getString(npuLabel)).performScrollTo().performClick()
            if (!GemmaNpuModels.available) {
                assertFalse(settings.isLlmNpuEnabled())
                if (BuildConfig.FLAVOR != "qnn") {
                    compose.onNodeWithText(app.getString(R.string.model_mgmt_asr_qnn_required_title)).assertExists()
                }
                return@use
            }
            compose.waitUntil(5000) { controller.state.value.useNpu && controller.state.value.actionsEnabled }
            compose.onNodeWithContentDescription(app.getString(npuLabel)).assertIsSelected()
            compose.onNodeWithText(app.getString(R.string.model_mgmt_llm_npu_hint, soc)).performScrollTo().assertIsDisplayed()
            val capture = InstrumentationRegistry.getArguments().getString("captureGemmaUi") == "true"
            if (capture) File(app.cacheDir, "gemma-card.png").outputStream().use { output ->
                compose.onNodeWithText(app.getString(R.string.model_mgmt_llm_system_document)).performScrollTo()
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
            }
            compose.onNodeWithContentDescription(app.getString(R.string.model_mgmt_llm_download_title))
                .performScrollTo().performClick()
            val dialog = controller.dialog.value as ModelImportDialogUi.Options
            val entries = GemmaNpuModels.orderedFor(soc)
            assertEquals(entries.size, dialog.options.size)
            assertTrue(dialog.groupTitles.getValue(0).contains(requireNotNull(soc)))
            assertTrue(dialog.groupTitles.getValue(0).contains("本机"))
            for (entry in entries) assertTrue(dialog.groupTitles.values.any { it.contains(entry.soc) })
            if (capture) File(app.cacheDir, "gemma-options.png").outputStream().use { output ->
                compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
            }
            compose.onAllNodes(hasText(entries.first().modelLabel) and
                hasText(entries.first().option.sizeLabel))[0].performClick()
            val confirmation = controller.dialog.value as ModelImportDialogUi.Message
            assertTrue(confirmation.message.contains(entries.first().option.displayName))
            scenario.onActivity {
                confirmation.onDismiss()
                controller.onAction(LlmModelImportAction.DownloadModel)
                (controller.dialog.value as ModelImportDialogUi.Options).onSelect(entries.indexOfFirst { it.soc != soc })
                assertNull(controller.dialog.value)
            }
            assertTrue(settings.getLlmModelPath().isEmpty())
        }
        if (GemmaNpuModels.available) {
            ActivityScenario.launch(LlmSettingsActivity::class.java).use {
                compose.onNodeWithText(app.getString(R.string.llm_settings_gpu_title)).assertDoesNotExist()
                compose.onNodeWithText(app.getString(R.string.llm_settings_mtp_title)).assertDoesNotExist()
                compose.onNodeWithText(app.getString(R.string.llm_settings_npu_context_hint, 4096)).assertExists()
            }
            runBlocking { GemmaModelSelection.switchProvider(app, false) }
            assertTrue(settings.isLlmGpuPreferred())
            assertTrue(settings.isLlmMtpEnabled())
        }
    }

    @Test fun incompatibleBackupLeavesLocalSelectionUntouched() = isolated {
        val original = "file:///models/local.litertlm"
        settings.setLlmModelPath(original, npu = false)
        val entry = GemmaNpuModels.entries.first { it.soc != soc }
        val source = File(app.cacheDir, "foreign-${System.nanoTime()}.litertlm")
        try {
            source.writeText("LITERTLM")
            fun typed(type: String, value: Any) = JSONObject().put("type", type).put("value", value)
            val json = JSONObject().put("schemaVersion", 1).put("settings", JSONObject()
                .put(KEY_LLM_NPU_ENABLED, typed("boolean", true))
                .put(KEY_LLM_NPU_OPTION, typed("string", entry.option.id))
                .put(KEY_LLM_NPU_PATH, typed("string", Uri.fromFile(source).toString())))
            val result = SettingsBackupManager.restore(app, json.toString())
            assertTrue(result.issues.any { it.reason == RestoreSkipReason.GEMMA_NPU })
            assertFalse(settings.isLlmNpuEnabled())
            assertEquals(original, settings.getLlmModelPath())
            assertEquals("", settings.getLlmModelPath(npu = true))
        } finally {
            source.delete()
        }
    }

    /** Supply -e gemmaNpu <file in the .ci cache>. No access to the live models directory. */
    @Test fun importReuseBackupAndGenerate() = isolated {
        val name = InstrumentationRegistry.getArguments().getString("gemmaNpu")
        assumeTrue(GemmaNpuModels.available && name != null)
        val file = File(app.cacheDir, File(requireNotNull(name)).name)
        val entry = requireNotNull(GemmaNpuModels.bySize(file.length(), soc))
        val root = File(app.cacheDir, "gemma-import-${System.nanoTime()}")
        val original = ModelDirectoryManager.softwareDirectory()
        try {
            ModelDirectoryManager.setSoftwareDirectory(root)
            val dir = File(ModelDirectoryManager.modelsDirectory(), ModelDownloader.LLM_DIRECTORY_NAME)
            check(dir.mkdirs())
            val installed = File(dir, entry.option.fileName)
            val cpu = File(root, "cpu.litertlm").apply { writeText("LITERTLM") }
            settings.setLlmModelPath(Uri.fromFile(cpu).toString())
            settings.setLlmContextSize(4000)
            ActivityScenario.launch(ModelManagementActivity::class.java).use { scenario ->
                lateinit var controller: LlmModelImportController
                scenario.onActivity {
                    it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    controller = ViewModelProvider(it)[ModelManagementViewModel::class.java].llmImport
                    controller.onAction(LlmModelImportAction.SelectNpu)
                }
                compose.waitUntil(5000) { controller.state.value.useNpu && controller.state.value.actionsEnabled }
                file.copyTo(installed, bufferSize = 1024 * 1024)
                scenario.onActivity { controller.onDocumentPicked(ModelPickTarget.LLM_MODEL, Uri.fromFile(file)) }
                compose.waitUntil(90000) { controller.state.value.actionsEnabled }
                assertEquals(Uri.fromFile(file).toString(), settings.getLlmModelPath())
                assertEquals(entry.maxTokens, settings.getLlmMaxContextSize())
                scenario.onActivity { controller.onDocumentPicked(ModelPickTarget.LLM_MODEL, Uri.fromFile(cpu)) }
                compose.waitUntil(5000) { controller.state.value.actionsEnabled }
                assertEquals(Uri.fromFile(file).toString(), settings.getLlmModelPath())
                runBlocking {
                    // A delayed worker must write the NPU slot without changing the active selection.
                    GemmaModelSelection.switchProvider(app, false)
                    val scheduler = app.dependencies.taskWorkScheduler
                    val id = scheduler.enqueueLlmModelDownload(entry.option.id)
                    val work = withTimeout(90000) {
                        WorkManager.getInstance(app).getWorkInfoByIdFlow(id).first { it?.state?.isFinished == true }
                    }
                    assertEquals(work?.outputData.toString(), WorkInfo.State.SUCCEEDED, work?.state)
                    assertEquals(Uri.fromFile(cpu).toString(), settings.getLlmModelPath())
                    GemmaModelSelection.switchProvider(app, true)
                    val key = Uri.fromFile(installed).toString()
                    assertEquals(key, settings.getLlmModelPath())
                    val snapshot = SettingsBackupManager.export(app)
                    settings.clearLlmModelPath()
                    settings.setLlmNpuEnabled(false)
                    SettingsBackupManager.restore(app, snapshot)
                    assertTrue(settings.isLlmNpuEnabled())
                    assertEquals(key, settings.getLlmModelPath())
                    val load = withTimeout(180000) { LocalLlmEngine.load(app, key, 4000, true, true, useNpu = true) }
                    assertEquals(load.error, "NPU", load.backend)
                    val chat = ChatConversation(ChatBackendConfig(
                        AiProviderConfig.LOCAL, AiApiKeys(emptyList<String>()), "Gemma 4", "",
                        localModelPath = key, localContextSize = 4000, localUseNpu = true,
                        localPreferGpu = settings.isLlmGpuPreferred(), localMtpEnabled = settings.isLlmMtpEnabled(),
                    ), context = app)
                    val answer = withTimeout(60000) { chat.sendUserMessage("Reply with the number 42 only.") }
                    assertTrue(answer.text, answer.text.contains("42"))
                    val second = withTimeout(60000) { chat.sendUserMessage("Repeat your last answer. Number only.") }
                    assertTrue(second.text, second.text.contains("42"))
                    GemmaModelSelection.switchProvider(app, false)
                    assertEquals("", LocalLlmEngine.loadedBackend(app, key, 4000, false, useNpu = true))
                    assertEquals(Uri.fromFile(cpu).toString(), settings.getLlmModelPath())
                    assertTrue(settings.isLlmGpuPreferred())
                    assertTrue(settings.isLlmMtpEnabled())
                }
            }
        } finally {
            ModelDirectoryManager.setSoftwareDirectory(original)
            root.deleteRecursively()
        }
    }
}
