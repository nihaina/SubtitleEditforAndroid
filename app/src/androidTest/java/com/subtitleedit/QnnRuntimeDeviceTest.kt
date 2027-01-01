package com.subtitleedit

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.util.Log
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Modality
import com.google.ai.edge.litertlm.ModelInfo
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.util.FunAsrNanoModel
import com.subtitleedit.util.FunAsrNanoRecognizer
import com.subtitleedit.util.FunAsrNpu
import com.subtitleedit.util.FunAsrNpuImporter
import com.subtitleedit.util.QnnRuntimeAvailability
import com.subtitleedit.util.SenseVoiceNpuModelImporter
import com.subtitleedit.util.Pcm16WavReader
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.asr.AsrModelFiles
import com.subtitleedit.util.asr.AsrReleases
import com.subtitleedit.util.asr.SenseVoiceBackend
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in hardware tests. Only use an isolated QNN .ci build with fixtures in cache/. */
@RunWith(AndroidJUnit4::class)
class QnnRuntimeDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val args = InstrumentationRegistry.getArguments()

    @OptIn(ExperimentalApi::class)
    @Test fun inspectGemma() {
        assumeTrue(app.packageName.endsWith(".ci") && args.getString("gemmaNpu") != null)
        val file = File(app.cacheDir, File(args.getString("gemmaNpu")!!).name)
        val entry = requireNotNull(GemmaNpuModels.bySize(file.length(), GemmaNpuModels.deviceSoc()))
        GemmaNpuModels.requireCompatible(entry)
        val dir = File(app.applicationInfo.nativeLibraryDir)
        assertTrue(QnnRuntimeAvailability.hasCompleteRuntime(dir))
        assertTrue(File(dir, "libLiteRtDispatch_Qualcomm.so").isFile)
        ModelInfo.from(file.path).use { info ->
            assertTrue(info.inputModalities().text)
            assertEquals(entry.maxTokens, info.maxContextTokens())
            info.socName(Modality.TEXT)?.let { assertEquals(entry.compiledSoc, GemmaNpuModels.socId(it)) }
        }
    }

    /** -e funAsrQnn true with the INT8 package, INT8 library and a Chinese WAV in cache/. */
    @Test fun compileAndDecodeFunAsr() {
        assumeTrue(app.packageName.endsWith(".ci") && args.getString("funAsrQnn") == "true")
        val root = File(app.cacheDir, "funasr-test-${System.nanoTime()}")
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
            override fun getCodeCacheDir() = File(root, "code")
        }
        val model = File(app.cacheDir, "funasr-fixture")
        check(FunAsrNanoModel.isComplete(model))
        val source = Uri.fromFile(File(app.cacheDir, FunAsrNpu.MODEL_NAME))
        ActivityScenario.launch(LlmSettingsActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            try {
                val binary = runBlocking { FunAsrNpuImporter(context).importFile(source) {} }
                val npu = FunAsrNpu.open(context, binary)
                FunAsrNanoRecognizer(model, 4, "zh", npu = npu).use { asr ->
                    val result = asr.recognize(sample(8))
                    Log.i("GemmaNpuTest", "FunASR ${result.tokens.size} tokens, ${result.text}")
                    assertTrue(result.text.isNotBlank())
                    assertTrue(result.tokens.isNotEmpty())
                }
            } finally {
                root.deleteRecursively()
            }
        }
    }

    private fun sample(seconds: Int) = Pcm16WavReader(File(app.cacheDir, "zh.wav")).use {
        require(it.sampleRate == 16000)
        it.readRange(0, minOf(it.totalSamples, seconds * 16000L).toInt())
    }

    /** Extract the selected INT8 archive(s) to cache/<release name> alongside cache/zh.wav. */
    @Test fun compileAndDecodeSenseVoice() {
        assumeTrue(app.packageName.endsWith(".ci") && args.getString("senseVoiceQnn") == "true")
        val root = File(app.cacheDir, "sensevoice-test-${System.nanoTime()}")
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
            override fun getCodeCacheDir() = File(root, "code")
        }
        try {
            val importer = SenseVoiceNpuModelImporter(context, app.contentResolver)
            for (seconds in args.getString("durations", "8").split(',').map(String::toInt)) {
                val bundle = AsrReleases.npu(seconds)
                val folder = File(app.cacheDir, bundle.name)
                val result = runBlocking {
                    importer.importFromFiles(File(folder, bundle.library.path), File(folder, "tokens.txt"), seconds)
                }
                assertEquals(result, importer.findInstalledModel(seconds))
                AsrModelFiles(context, app.contentResolver, result.contextBinary.path, "", "", result.tokens.path).use { files ->
                    SenseVoiceBackend("中文", true, SettingsManager.SENSEVOICE_PROVIDER_NPU, seconds).use { backend ->
                        backend.open(files, null) { }
                        val decoded = backend.decodeLiveTokens(sample(seconds)) { false }
                        Log.i("AsrTest", "SenseVoice HTP $seconds s, ${decoded.text}")
                        assertTrue(decoded.text.isNotBlank())
                        assertTrue(decoded.timestamps.all { it in 0f..seconds.toFloat() })
                    }
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
