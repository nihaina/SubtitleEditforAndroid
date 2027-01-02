package com.subtitleedit.util

import android.os.Build
import android.os.Environment
import com.subtitleedit.localllm.GemmaNpuModels
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import com.subtitleedit.util.asr.AsrBundle
import com.subtitleedit.util.asr.AsrReleases
import java.io.InputStream
import java.util.concurrent.TimeUnit

object ModelDownloader {
    val SENSEVOICE_DIRECTORY_NAME get() = AsrReleases.sv.name
    const val DEMIX_GENERAL_MODEL_URL =
        "https://huggingface.co/StemSplitio/htdemucs-onnx/resolve/main/htdemucs_fp16weights.onnx"

    const val SEPARATION_DIRECTORY_NAME = "separation"
    const val LLM_DIRECTORY_NAME = "llm"
    private const val DEMIX_MODEL_NAME = "htdemucs_fp16weights.onnx"
    private const val MIN_ONNX_SIZE = 1024L * 1024L

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val fileDownloader = ResumableModelDownload(client)
    private val demixMutex = Mutex()
    private val llmMutex = Mutex()

    data class LlmModelOption(
        val id: String,
        val displayName: String,
        val fileName: String,
        val url: String,
        val sizeLabel: String,
        val minimumSizeBytes: Long,
    )

    val LLM_MODELS = listOf(
        LlmModelOption(
            id = "gemma4-e2b-litertlm",
            displayName = "Gemma 4 E2B LiteRT-LM",
            fileName = "gemma-4-E2B-it.litertlm",
            url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm",
            sizeLabel = "约 2.59 GB，建议 8 GB 内存",
            minimumSizeBytes = 2_588_147_712L,
        ),
        LlmModelOption(
            id = "gemma4-e4b-litertlm",
            displayName = "Gemma 4 E4B LiteRT-LM",
            fileName = "gemma-4-E4B-it.litertlm",
            url = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/28299f30ee4d43294517a4ac93abd6163412f07f/gemma-4-E4B-it.litertlm",
            sizeLabel = "约 3.66 GB，建议 12 GB 内存",
            minimumSizeBytes = 3_659_530_240L,
        )
    )

    data class Progress(
        val message: String,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = -1L
    )

    data class SenseVoiceFiles(
        val model: File,
        val tokens: File
    )

    enum class SenseVoiceArchitecture {
        ONNX,
        QNN
    }

    data class SenseVoiceModelOption(
        val id: String,
        val displayName: String,
        val architecture: SenseVoiceArchitecture,
        val directoryName: String,
        val url: String,
        val sizeLabel: String,
        val durationSeconds: Int? = null
    )

    enum class ParakeetArchitecture {
        TDT,
        CTC
    }

    data class ParakeetFiles(
        val model: File? = null,
        val encoder: File? = null,
        val decoder: File? = null,
        val joiner: File? = null,
        val tokens: File
    )

    data class ParakeetModelOption(
        val modelType: String,
        val displayName: String,
        val description: String,
        val architecture: ParakeetArchitecture,
        val directoryName: String,
        val url: String,
        val sizeLabel: String
    )

    data class Qwen3AsrFiles(
        val convFrontend: File,
        val encoder: File,
        val decoder: File,
        val tokenizer: File
    )

    data class Qwen3AsrModelOption(
        val id: String,
        val displayName: String,
        val directoryName: String,
        val url: String,
        val sizeLabel: String
    )

    internal const val SENSEVOICE_NPU_RECOMMENDED_SECONDS = 10

    private fun sense(bundle: AsrBundle, duration: Int? = null) = SenseVoiceModelOption(
        id = duration?.let { "npu-${it}s" } ?: "cpu",
        displayName = duration?.let {
            "SenseVoice INT8 $it 秒" + if (it == SENSEVOICE_NPU_RECOMMENDED_SECONDS) "（推荐）" else ""
        } ?: "CPU INT8",
        architecture = if (duration == null) SenseVoiceArchitecture.ONNX else SenseVoiceArchitecture.QNN,
        directoryName = bundle.name,
        url = bundle.url,
        sizeLabel = "约 ${bundle.bytes / 1_000_000} MB",
        durationSeconds = duration,
    )

    val SENSEVOICE_CPU_MODEL = sense(AsrReleases.sv)
    val SENSEVOICE_NPU_5S_MODEL = sense(AsrReleases.sv5, 5)
    val SENSEVOICE_NPU_8S_MODEL = sense(AsrReleases.sv8, 8)
    val SENSEVOICE_NPU_10S_MODEL = sense(AsrReleases.sv10, 10)
    val SENSEVOICE_NPU_MODELS = listOf(SENSEVOICE_NPU_5S_MODEL, SENSEVOICE_NPU_8S_MODEL, SENSEVOICE_NPU_10S_MODEL)
    internal val SENSEVOICE_NPU_DURATIONS = SENSEVOICE_NPU_MODELS.map { requireNotNull(it.durationSeconds) }

    val PARAKEET_TDT_MODEL = ParakeetModelOption(
        modelType = SettingsManager.ASR_MODEL_PARAKEET_TDT,
        displayName = "Parakeet TDT 0.6B v3",
        description = "支持 25 种欧洲语言，自动识别语言，包含标点、大小写和时间信息。",
        architecture = ParakeetArchitecture.TDT,
        directoryName = AsrReleases.v3.name,
        url = AsrReleases.v3.url,
        sizeLabel = "约 585 MB"
    )

    val PARAKEET_CTC_JA_MODEL = ParakeetModelOption(
        modelType = SettingsManager.ASR_MODEL_PARAKEET_CTC_JA,
        displayName = "Parakeet TDT-CTC 0.6B 日语",
        description = "日语双头模型，支持 TDT、CTC 和 TDT 转写后使用 CTC 对齐。",
        architecture = ParakeetArchitecture.CTC,
        directoryName = AsrReleases.ja.name,
        url = AsrReleases.ja.url,
        sizeLabel = "约 585 MB"
    )

    val PARAKEET_MODELS = listOf(PARAKEET_TDT_MODEL, PARAKEET_CTC_JA_MODEL)

    val HAAS_MODEL = ParakeetModelOption(
        modelType = SettingsManager.ASR_MODEL_HAAS,
        displayName = "Haas-ja-v1.0 INT8",
        description = "面向日语语音转写，支持 token 时间戳。",
        architecture = ParakeetArchitecture.TDT,
        directoryName = AsrReleases.haas.name,
        url = AsrReleases.haas.url,
        sizeLabel = "约 565 MB"
    )

    val QWEN3_ASR_0_6B_MODEL = Qwen3AsrModelOption(
        id = "0.6b",
        displayName = "0.6B INT8",
        directoryName = AsrReleases.q06.name,
        url = AsrReleases.q06.url,
        sizeLabel = "约 717 MB"
    )
    val QWEN3_ASR_1_7B_MODEL = Qwen3AsrModelOption(
        id = "1.7b",
        displayName = "1.7B INT8",
        directoryName = AsrReleases.q17.name,
        url = AsrReleases.q17.url,
        sizeLabel = "约 1.84 GB"
    )
    val QWEN3_ASR_MODELS = listOf(QWEN3_ASR_0_6B_MODEL, QWEN3_ASR_1_7B_MODEL)

    fun modelsDirectory(): File = ModelDirectoryManager.modelsDirectory()

    internal fun canImportSenseVoiceLocally(root: File, option: SenseVoiceModelOption) =
        AsrReleases.byName(option.directoryName).available(root)

    internal fun canImportParakeetLocally(root: File, option: ParakeetModelOption) =
        AsrReleases.byName(option.directoryName).available(root)

    internal fun canImportQwen3AsrLocally(root: File, option: Qwen3AsrModelOption) =
        AsrReleases.byName(option.directoryName).available(root)

    internal fun canImportDemixLocally(root: File): Boolean =
        File(File(root, SEPARATION_DIRECTORY_NAME), DEMIX_MODEL_NAME).isReadableModel(MIN_ONNX_SIZE) ||
            File(root, DEMIX_MODEL_NAME).isReadableModel(MIN_ONNX_SIZE)

    internal fun canImportLlmLocally(root: File, optionId: String): Boolean {
        val npu = GemmaNpuModels.byId(optionId)
        val option = npu?.option ?: LLM_MODELS.firstOrNull { it.id == optionId } ?: return false
        val file = File(File(root, LLM_DIRECTORY_NAME), option.fileName)
        return file.isReadableModel(option.minimumSizeBytes) && (npu == null || file.length() == option.minimumSizeBytes)
    }

    private fun File.isReadableModel(minimumSize: Long = 1L): Boolean =
        isFile && canRead() && length() >= minimumSize

    internal suspend fun installAsr(
        name: String,
        onProgress: (Progress) -> Unit,
        input: (() -> InputStream)? = null,
    ) = withContext(kotlinx.coroutines.Dispatchers.IO) {
        AsrReleases.byName(name).install(modelsDirectory(), fileDownloader, onProgress, input)
    }

    internal fun senseFiles(dir: File, option: SenseVoiceModelOption): SenseVoiceFiles {
        val model = option.durationSeconds?.let { AsrReleases.npu(it).library.path } ?: "model.int8.onnx"
        return SenseVoiceFiles(File(dir, model), File(dir, "tokens.txt"))
    }

    internal fun nemoFiles(dir: File) = ParakeetFiles(
        model = File(dir, "encoder.int8.onnx"),
        encoder = File(dir, "encoder.int8.onnx"),
        decoder = File(dir, "decoder.int8.onnx"),
        joiner = File(dir, "joiner.int8.onnx"),
        tokens = File(dir, "tokens.txt"),
    )

    internal fun qwenFiles(dir: File) = Qwen3AsrFiles(
        File(dir, "conv_frontend.onnx"), File(dir, "encoder.int8.onnx"),
        File(dir, "decoder.int8.onnx"), File(dir, "tokenizer"),
    )

    suspend fun downloadSenseVoice(option: SenseVoiceModelOption, onProgress: (Progress) -> Unit) =
        senseFiles(installAsr(option.directoryName, onProgress), option)

    suspend fun downloadParakeet(option: ParakeetModelOption, onProgress: (Progress) -> Unit) =
        nemoFiles(installAsr(option.directoryName, onProgress))

    suspend fun downloadQwen3Asr(option: Qwen3AsrModelOption, onProgress: (Progress) -> Unit) =
        qwenFiles(installAsr(option.directoryName, onProgress))

    suspend fun downloadDemixGeneralModel(
        onProgress: (Progress) -> Unit
    ): File = demixMutex.withLock {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            val modelsDir = modelsDirectory()
            val separationDir = File(modelsDir, SEPARATION_DIRECTORY_NAME)
            val target = File(separationDir, DEMIX_MODEL_NAME)
            if (target.isReadableModel(MIN_ONNX_SIZE)) {
                onProgress(Progress("检测到本地人声分离模型，跳过下载并直接导入"))
                return@withContext target
            }
            requireModelsDirectory(modelsDir)
            if ((!separationDir.exists() && !separationDir.mkdirs()) || !separationDir.isDirectory) {
                throw IOException("无法创建人声分离模型目录：${separationDir.absolutePath}")
            }
            val legacyTarget = File(modelsDir, DEMIX_MODEL_NAME)
            if (legacyTarget.isReadableModel(MIN_ONNX_SIZE)) {
                if (!legacyTarget.renameTo(target)) {
                    legacyTarget.copyTo(target, overwrite = true)
                    legacyTarget.delete()
                }
                onProgress(Progress("已将本地人声分离模型迁移到 separation 目录并直接导入"))
                return@withContext target
            }
            downloadFile(
                DEMIX_GENERAL_MODEL_URL,
                target,
                "正在下载人声分离模型",
                onProgress,
                minimumSize = MIN_ONNX_SIZE
            )
            if (!target.isFile || target.length() < MIN_ONNX_SIZE) {
                target.delete()
                throw IOException("下载的人声分离模型文件无效")
            }
            onProgress(Progress("人声分离模型下载完成"))
            target
        }
    }

    suspend fun downloadLlmModel(
        optionId: String,
        onProgress: (Progress) -> Unit
    ): File = llmMutex.withLock {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            val npu = GemmaNpuModels.byId(optionId)
            if (npu != null) GemmaNpuModels.requireCompatible(npu)
            val option = npu?.option ?: LLM_MODELS.firstOrNull { it.id == optionId }
                ?: throw IllegalArgumentException("不支持的 LLM 模型规格")
            val modelsDir = modelsDirectory()
            val directory = File(modelsDir, LLM_DIRECTORY_NAME)
            val destination = File(directory, option.fileName)
            suspend fun verifyNpu(file: File): Boolean {
                if (npu == null) return true
                val context = currentCoroutineContext()
                val message = "正在校验 ${option.displayName} 模型"
                onProgress(Progress(message))
                var reported = 0L
                return npu.matches(file) { bytes ->
                    context.ensureActive()
                    if (bytes - reported >= 64L * 1024 * 1024) {
                        onProgress(Progress(message, bytes, option.minimumSizeBytes))
                        reported = bytes
                    }
                }
            }
            if (destination.isReadableModel(option.minimumSizeBytes)) {
                if (!verifyNpu(destination)) {
                    throw IOException("本地 NPU 模型校验失败，请移走损坏的文件后重新下载")
                }
                onProgress(Progress("检测到本地 ${option.displayName} 模型，跳过下载并直接导入"))
                return@withContext destination
            }
            requireModelsDirectory(modelsDir)
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("无法创建 ${directory.absolutePath}")
            }
            if (!directory.isDirectory || !directory.canWrite()) {
                throw IOException("模型目录不可写：${directory.absolutePath}")
            }

            fileDownloader.download(
                option.url,
                destination,
                "正在下载 ${option.displayName} 模型",
                onProgress,
                option.minimumSizeBytes,
                verify = ::verifyNpu,
            )
            if (!destination.isFile || destination.length() < option.minimumSizeBytes) {
                throw IOException("${option.displayName} 文件不完整")
            }
            destination
        }
    }

    private fun requireModelsDirectory(directory: File = modelsDirectory()): File {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            throw IOException("请先授予应用“所有文件访问权限”，再下载模型")
        }
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            throw IOException("外部存储当前不可写")
        }
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("无法创建 ${directory.absolutePath}")
        }
        if (!directory.isDirectory || !directory.canWrite()) {
            throw IOException("模型目录不可写：${directory.absolutePath}")
        }
        return directory
    }

    private suspend fun downloadFile(
        url: String,
        destination: File,
        message: String,
        onProgress: (Progress) -> Unit,
        minimumSize: Long = 1L
    ) = fileDownloader.download(url, destination, message, onProgress, minimumSize)
}
