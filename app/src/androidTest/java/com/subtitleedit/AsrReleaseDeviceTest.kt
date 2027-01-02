package com.subtitleedit

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.subtitleedit.usecase.DownloadAsrModelUseCase
import com.subtitleedit.work.ModelDownloadWorker
import com.subtitleedit.util.AsrModelChoice
import com.subtitleedit.util.AsrModelDownloadInstaller
import com.subtitleedit.util.FunAsrNanoModel
import com.subtitleedit.util.FunAsrNpu
import com.subtitleedit.util.FunAsrNpuImporter
import com.subtitleedit.util.InternalModelExport
import com.subtitleedit.util.LocalModelImportOnly
import com.subtitleedit.util.ModelDownloader
import com.subtitleedit.util.Pcm16WavReader
import com.subtitleedit.util.Qwen3ForcedAlignerModelFiles
import com.subtitleedit.util.SenseVoiceNpuModelImporter
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.SpeechRecognizer
import com.subtitleedit.util.TokenTimestampGenerator
import com.subtitleedit.util.TranscriptForcedAligner
import com.subtitleedit.util.asr.AsrReleases
import com.subtitleedit.util.realtime.RealtimeAsrRecognizer
import com.subtitleedit.util.realtime.RealtimeSpeechSegment
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Opt-in integration checks for a disposable .ci install. Use -e asrRelease <choice name>
 * and place the original ZIP and zh/ja/en/long.wav (16 kHz mono PCM16) in cache/asr-release.
 * The standalone aligner and Fun-ASR tests accept preseeded download caches.
 * After preparing all packages, -e asrOfflineMatrix true checks the actual one-click workers.
 * -e beforeSplit true imports the matching original INT8 ZIP from cache/asr-release/before-split/
 * and repeats one-click installation with networking forbidden by the local import policy.
 */
@RunWith(AndroidJUnit4::class)
class AsrReleaseDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<SubtitleEditApplication>()
    private val settings by lazy { SettingsManager.getInstance(app) }
    private val args = InstrumentationRegistry.getArguments()
    private val fixtures get() = File(app.cacheDir, "asr-release")
    private fun log(message: String) = Log.i("AsrReleaseTest", message)

    @Test fun oneClickReusesInstalledModelsWithoutNetwork() {
        assumeTrue(app.packageName.endsWith(".ci") && args.getString("asrOfflineMatrix") == "true")
        val root = File(requireNotNull(app.getExternalFilesDir(null)), "asr-release")
        settings.setSoftwareDirectory(root.absolutePath)
        val models = app.dependencies.modelRepository.modelsDirectory()
        val scheduler = app.dependencies.taskWorkScheduler
        val manager = WorkManager.getInstance(app)
        val original = AsrModelChoice.current(settings)
        val qnn = AsrModelChoice.SENSEVOICE_NPU in AsrModelChoice.supported(app)
        val local = SenseVoiceNpuModelImporter(app, app.contentResolver)
        val durations = ModelDownloader.SENSEVOICE_NPU_DURATIONS
        val cpu = AsrReleases.all.filterNot { bundle -> bundle.files.any { it.path.endsWith(".so") } }
        require(cpu.all { it.complete(File(models, it.name)) })
        require(FunAsrNanoModel.isComplete(File(models, FunAsrNanoModel.DIRECTORY_NAME)))
        require(Qwen3ForcedAlignerModelFiles.hasSharedTokenizer(models))
        require(Qwen3ForcedAlignerModelFiles.findCompleteGraph(
            File(models, Qwen3ForcedAlignerModelFiles.DIRECTORY_NAME)
        ) != null)
        if (qnn) {
            require(durations.all { local.findInstalledModel(it) != null })
            require(FunAsrNpuImporter(app).canImportLocally())
        }

        suspend fun verify(id: UUID) {
            val completed = withTimeout(90_000L) {
                manager.getWorkInfoByIdFlow(id).filterNotNull().first { it.state.isFinished }
            }
            assertEquals(NetworkType.NOT_REQUIRED, completed.constraints.requiredNetworkType)
            val output = completed.outputData
            assertEquals(output.getString(ModelDownloadWorker.KEY_ERROR), WorkInfo.State.SUCCEEDED, completed.state)
            assertEquals("本地模型已导入", output.getString(ModelDownloadWorker.KEY_MESSAGE))
            val file = File(requireNotNull(output.getString(ModelDownloadWorker.KEY_MODEL_FILE)))
            assertTrue(file.isFile && file.length() > 0)
            assertEquals(original, AsrModelChoice.current(settings))
            log("Offline worker completed " + file.parentFile?.name + "/" + file.name)
        }
        ActivityScenario.launch(AsrRuntimeSettingsActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking {
                suspend fun checkModel(kind: String, id: String) = verify(scheduler.enqueueAsrModelDownload(kind, id))
                checkModel(DownloadAsrModelUseCase.KIND_SENSEVOICE, ModelDownloader.SENSEVOICE_CPU_MODEL.id)
                for (option in ModelDownloader.PARAKEET_MODELS) {
                    checkModel(DownloadAsrModelUseCase.KIND_PARAKEET, option.modelType)
                }
                checkModel(DownloadAsrModelUseCase.KIND_HAAS, ModelDownloader.HAAS_MODEL.modelType)
                for (option in ModelDownloader.QWEN3_ASR_MODELS) {
                    checkModel(DownloadAsrModelUseCase.KIND_QWEN3_ASR, option.id)
                }
                verify(scheduler.enqueueQwen3ForcedAlignerDownload())
                checkModel(DownloadAsrModelUseCase.KIND_FUNASR_NANO, FunAsrNanoModel.OPTION_ID)
                if (qnn) {
                    checkModel(DownloadAsrModelUseCase.KIND_FUNASR_NANO, FunAsrNpu.INT8.id)
                    for (option in ModelDownloader.SENSEVOICE_NPU_MODELS) {
                        checkModel(DownloadAsrModelUseCase.KIND_SENSEVOICE, option.id)
                    }
                }
            }
        }
    }

    @Test fun importAndTranscribe() {
        val key = args.getString("asrRelease")
        assumeTrue(app.packageName.endsWith(".ci") && key != null)
        // Some devices freeze long-running background instrumentation while loading the models.
        ActivityScenario.launch(AsrRuntimeSettingsActivity::class.java).use { screen ->
            screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            checkRelease(AsrModelChoice.valueOf(requireNotNull(key)))
        }
    }

    private fun checkRelease(choice: AsrModelChoice) {
        val seconds = args.getString("seconds", "8").toInt()
        val start = SystemClock.elapsedRealtime()
        val root = File(requireNotNull(app.getExternalFilesDir(null)), "asr-release")
        check(root.isDirectory || root.mkdirs())
        settings.setSoftwareDirectory(root.absolutePath)
        settings.setSpeechAsrThreads(4)
        settings.setSpeechFixedSegmentSeconds(10, choice.type)
        settings.setSpeechFixedVadSegmentationEnabled(choice.type, false)
        val dependencies = app.dependencies
        val installer = AsrModelDownloadInstaller(app, dependencies.modelRepository)
        val (kind, id, archive) = when (choice) {
            AsrModelChoice.SENSEVOICE -> Triple(DownloadAsrModelUseCase.KIND_SENSEVOICE, "cpu", AsrReleases.sv)
            AsrModelChoice.SENSEVOICE_NPU ->
                Triple(DownloadAsrModelUseCase.KIND_SENSEVOICE, "npu-${seconds}s", AsrReleases.npu(seconds))
            AsrModelChoice.PARAKEET_CTC -> Triple(DownloadAsrModelUseCase.KIND_PARAKEET, choice.type, AsrReleases.ja)
            AsrModelChoice.PARAKEET_TDT -> Triple(DownloadAsrModelUseCase.KIND_PARAKEET, choice.type, AsrReleases.v3)
            AsrModelChoice.HAAS -> Triple(DownloadAsrModelUseCase.KIND_HAAS, choice.type, AsrReleases.haas)
            AsrModelChoice.QWEN_SMALL ->
                Triple(DownloadAsrModelUseCase.KIND_QWEN3_ASR, requireNotNull(choice.variant), AsrReleases.q06)
            AsrModelChoice.QWEN_LARGE ->
                Triple(DownloadAsrModelUseCase.KIND_QWEN3_ASR, requireNotNull(choice.variant), AsrReleases.q17)
            AsrModelChoice.FUNASR -> Triple(DownloadAsrModelUseCase.KIND_FUNASR_NANO, FunAsrNanoModel.OPTION_ID, null)
            AsrModelChoice.FUNASR_NPU -> Triple(DownloadAsrModelUseCase.KIND_FUNASR_NANO, FunAsrNpu.INT8.id, null)
        }
        val progress: (ModelDownloader.Progress) -> Unit = {
            if (it.totalBytes <= 0) log(it.message)
        }
        val beforeSplit = args.getString("beforeSplit") == "true"
        runBlocking {
            if (archive != null && args.getString("manual", "true") == "true") {
                val folder = if (beforeSplit) File(fixtures, "before-split") else fixtures
                val zip = File(folder, archive.archiveName)
                if (beforeSplit) {
                    require(archive in listOf(AsrReleases.ja, AsrReleases.v3, AsrReleases.haas))
                    assertTrue(zip.isFile && zip.length() != archive.bytes)
                } else assertEquals(archive.bytes, zip.length())
                installer.importArchive(choice, zip.name, zip::inputStream, progress)
            }
            if (choice == AsrModelChoice.FUNASR_NPU && args.getString("manual", "true") == "true") {
                val lib = File(fixtures, FunAsrNpu.MODEL_NAME)
                val bin = FunAsrNpuImporter(app).importFile(Uri.fromFile(lib), progress)
                assertNotNull(FunAsrNpu.fromFile(app, bin))
            }
            suspend fun install() = dependencies.downloadAsrModel(kind, id, progress)
            val installed = if (beforeSplit) withContext(LocalModelImportOnly) { install() } else install()
            assertTrue(installed.isFile)
        }
        choice.select(settings)
        val paths = choice.paths(settings)
        assertTrue(choice.isImported(app, paths))
        if (choice == AsrModelChoice.PARAKEET_CTC) {
            val external = File(requireNotNull(File(Uri.parse(paths.encoder).path!!).parentFile), "encoder.int8.onnx.data")
            assertTrue(external.isFile)
        }
        log("Installed $choice in ${SystemClock.elapsedRealtime() - start} ms")
        val sample = when (choice) {
            AsrModelChoice.PARAKEET_TDT -> "en"
            AsrModelChoice.PARAKEET_CTC, AsrModelChoice.HAAS -> "ja"
            else -> "zh"
        }
        val expected = args.getString("expected") ?: when (sample) {
            "en" -> "communication"
            "ja" -> "インターネット"
            else -> "告别"
        }
        fun recognize(clip: String, vad: Boolean = false, timestamps: Boolean = true): String {
            val before = SystemClock.elapsedRealtime()
            val recognizer = SpeechRecognizer(
                paths.encoder, paths.decoder, paths.joiner, paths.tokens, useVad = vad, language = "自动检测",
                contentResolver = app.contentResolver, context = app, modelType = choice.type,
                tokenTimestampExperiment = timestamps, senseVoiceProvider = choice.provider,
                senseVoiceNpuDurationSeconds = seconds,
            )
            val segments = recognizer.recognize(File(fixtures, "$clip.wav"), { _, _, _ -> }).getOrThrow()
            val text = segments.joinToString("") { it.text }
            log("$choice $clip vad=$vad timed=$timestamps ${SystemClock.elapsedRealtime() - before}ms " +
                "${segments.size} segments $text")
            assertTrue(segments.isNotEmpty())
            assertTrue(segments.all { it.startTime >= 0 && it.endTime > it.startTime })
            assertTrue(segments.zipWithNext().all { (a, b) -> a.startTime <= b.startTime })
            return text
        }
        if (choice == AsrModelChoice.PARAKEET_CTC) settings.setParakeetJapaneseHybridEnabled(true)
        if (choice == AsrModelChoice.PARAKEET_TDT) {
            settings.setSpeechHotwordsEnabled(true)
            settings.setSpeechHotwords("communication\nchannels")
        }
        val text = recognize(sample)
        assertTrue(text, text.contains(expected, ignoreCase = true))
        if (choice == AsrModelChoice.SENSEVOICE_NPU && seconds == 5) {
            settings.setSpeechFixedVadSegmentationEnabled(choice.type, true)
            log("Using relative VAD cuts")
            assertTrue(recognize(sample).contains(expected))
            settings.setSpeechFixedVadSegmentationEnabled(choice.type, false)
        }
        when (choice) {
            AsrModelChoice.SENSEVOICE -> {
                val audio = Pcm16WavReader(File(fixtures, "zh.wav")).use { it.readRange(0, it.totalSamples.toInt()) }
                RealtimeAsrRecognizer(app, "自动检测").use { realtime ->
                    val live = realtime.recognize(RealtimeSpeechSegment(32000, audio)) { false }
                    assertTrue(live.text.contains(expected))
                    assertTrue(live.tokens.isNotEmpty())
                    assertTrue(live.tokens.all { it.sample in 32000L..(32000L + audio.size) })
                    assertTrue(realtime.recognize(RealtimeSpeechSegment(0, FloatArray(16000))) { false }.text.isBlank())
                    log("Realtime ${live.tokens.size} tokens, ${live.text}")
                }
                recognize("long", vad = true, timestamps = false)
                settings.setSenseVoiceParallelRecognitionEnabled(false)
                val single = recognize("long")
                assertFalse(single, single.contains("2 0 1 1"))
                settings.setSenseVoiceParallelRecognitionEnabled(true)
                assertEquals(single, recognize("long"))
            }
            AsrModelChoice.SENSEVOICE_NPU -> {
                val result = requireNotNull(SenseVoiceNpuModelImporter(app, app.contentResolver).findInstalledModel(seconds))
                val kindToExport = InternalModelExport.senseVoiceKinds.single { it.durationSeconds == seconds }
                val folder = runBlocking {
                    InternalModelExport.export(requireNotNull(result.contextBinary.parentFile), root, kindToExport) { _, _ -> }
                }
                val pair = requireNotNull(InternalModelExport.completeSenseVoiceFiles(folder))
                assertTrue(SenseVoiceNpuModelImporter.matchesDevice(pair.first, seconds))
                assertFalse(SenseVoiceNpuModelImporter.matchesDevice(pair.first, if (seconds == 8) 5 else 8))
                if (seconds == 8) {
                    settings.setSenseVoiceParallelRecognitionEnabled(false)
                    val single = recognize("long")
                    settings.setSenseVoiceParallelRecognitionEnabled(true)
                    assertEquals(single, recognize("long"))
                    // The production default searches backward within the NPU limit for low VAD scores.
                    settings.setSpeechFixedVadSegmentationEnabled(choice.type, true)
                    log("Using relative VAD cuts")
                    val relative = recognize("long")
                    assertTrue(relative.contains(expected))
                    settings.setSpeechFixedVadSegmentationEnabled(choice.type, false)
                }
            }
            AsrModelChoice.PARAKEET_CTC -> {
                settings.setParakeetJapaneseHybridEnabled(false)
                assertTrue(recognize(sample).contains(expected))
            }
            AsrModelChoice.QWEN_SMALL, AsrModelChoice.QWEN_LARGE -> {
                val recognizer = SpeechRecognizer(
                    paths.encoder, paths.decoder, paths.joiner, paths.tokens,
                    useVad = false, language = "中文", contentResolver = app.contentResolver,
                    context = app, modelType = choice.type, qwen3AsrHotwords = "篇章,告别"
                )
                val forced = recognizer.recognizeQwenChunks(File(fixtures, "zh.wav")).getOrThrow().single()
                log("Forced ${forced.detectedLanguage} ${forced.text}")
                assertEquals("Chinese", forced.detectedLanguage)
                assertTrue(forced.text.contains(expected))
                if (args.getString("align") == "true") {
                    val file = runBlocking { dependencies.downloadQwen3ForcedAligner(progress) }
                    assertTrue(Qwen3ForcedAlignerModelFiles.isConfigured(file, app.filesDir))
                    val audio = File(fixtures, "zh.wav")
                    val aligned = TokenTimestampGenerator(app).generateSegments(audio).getOrThrow()
                    assertTrue(aligned.isNotEmpty())
                    log("ASR + alignment $aligned")
                    val transcript = TranscriptForcedAligner(app).align(audio, forced.text, "中文")
                    log("Transcript alignment $transcript")
                    assertTrue(transcript.isNotEmpty())
                }
            }
            else -> Unit
        }
        log("Completed $choice")
    }
}
