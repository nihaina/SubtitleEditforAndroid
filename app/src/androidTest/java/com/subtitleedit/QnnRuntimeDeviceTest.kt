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
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.WaveReader
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.util.FunAsrNanoModel
import com.subtitleedit.util.FunAsrNanoRecognizer
import com.subtitleedit.util.FunAsrNpu
import com.subtitleedit.util.FunAsrNpuImporter
import com.subtitleedit.util.QnnRuntimeAvailability
import com.subtitleedit.util.SenseVoiceNpuModelImporter
import com.subtitleedit.util.asr.senseVoiceConfig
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

    /** -e funAsrQnn true with the INT8 package, FP16 library and a Chinese WAV in cache/. */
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
                val binary = runBlocking { FunAsrNpuImporter(context).importFile(source, root) {} }
                val npu = FunAsrNpu.open(context, binary)
                FunAsrNanoRecognizer(model, 4, "zh", npu = npu).use { asr ->
                    val audio = WaveReader.readWave(File(app.cacheDir, "zh.wav").path)
                    val result = asr.recognize(audio.samples)
                    Log.i("GemmaNpuTest", "FunASR ${result.tokens.size} tokens, ${result.text}")
                    assertTrue(result.text.isNotBlank())
                    assertTrue(result.tokens.isNotEmpty())
                }
            } finally {
                root.deleteRecursively()
            }
        }
    }

    /** Extract the upstream 8-second Android QNN archive's libmodel.so, tokens.txt and zh.wav. */
    @Test fun compileAndDecodeSenseVoice() {
        assumeTrue(app.packageName.endsWith(".ci") && args.getString("senseVoiceQnn") == "true")
        val root = File(app.cacheDir, "sensevoice-test-${System.nanoTime()}")
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
            override fun getCodeCacheDir() = File(root, "code")
        }
        try {
            val importer = SenseVoiceNpuModelImporter(context, app.contentResolver)
            val result = importer.importFromFiles(File(app.cacheDir, "libmodel.so"), File(app.cacheDir, "tokens.txt"), 8)
            val dir = QnnRuntimeAvailability.prepareAdspLibraryDir(context)
            OfflineRecognizer.prependAdspLibraryPath(dir.path)
            QnnRuntimeAvailability.keepHtpRuntimeLoaded()
            val recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = senseVoiceConfig("", result.tokens.path, "zh", result.contextBinary.path)
            ))
            try {
                val audio = WaveReader.readWave(File(app.cacheDir, "zh.wav").path)
                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(audio.samples.copyOf(8 * 16000), 16000)
                    recognizer.decode(stream)
                    val text = recognizer.getResult(stream).text
                    Log.i("GemmaNpuTest", "SenseVoice ${result.contextBinary.length()} bytes, $text")
                    assertTrue(text.isNotBlank())
                } finally {
                    stream.release()
                }
            } finally {
                recognizer.release()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
