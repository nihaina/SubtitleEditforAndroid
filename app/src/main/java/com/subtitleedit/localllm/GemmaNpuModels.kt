package com.subtitleedit.localllm

import android.os.Build
import com.subtitleedit.BuildConfig
import com.subtitleedit.util.ModelDownloader.LlmModelOption
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/** A compiled QNN graph is specific to a chip. The SM8950 exception is for one exact file. */
internal object GemmaNpuModels {
    private const val FERTROLL = "Fertroll10/gemma-4-E2B-it-litert-lm-npu/resolve/399afd4768f4148aa92afab489abc80ac879b780"
    private const val OLIVER = "OliverUlm/gemma-4-E4B-it-qat-sm8650-litertlm/resolve/b083270a24f1e4d81c0b5e66a21a196d02f742f6"
    private const val MORTEN = "mortenfc/gemma-4-litert-npu/resolve/eb53bbf3c1e416b474c9b966ec3b263ddae777bf"

    data class Entry(
        val soc: String,
        val compiledSoc: String,
        val maxTokens: Int,
        val sha256: String,
        val modelLabel: String,
        val option: LlmModelOption,
    ) {
        val experimental get() = compiledSoc != soc
        val chipLabel get() = "${chips.getValue(soc)}（$soc）"

        fun matches(file: File, onRead: (Long) -> Unit): Boolean = file.length() == option.minimumSizeBytes &&
            file.inputStream().use { digest(it, onRead) == sha256 }
    }

    private val chips = mapOf(
        "SM8550" to "骁龙 8 Gen 2",
        "SM8650" to "骁龙 8 Gen 3",
        "SM8750" to "骁龙 8 至尊版",
        "SM8850" to "骁龙 8 至尊版 Gen 5",
        "SM8950" to "骁龙 8 至尊版 Gen 6",
    )
    private val socPattern = Regex("""(?<![A-Za-z0-9])SM\d{4}(?!\d)""", RegexOption.IGNORE_CASE)

    fun socId(value: String): String? = socPattern.find(value)?.value?.uppercase(Locale.ROOT)

    fun deviceSoc(): String? = if (Build.VERSION.SDK_INT >= 31 && "arm64-v8a" in Build.SUPPORTED_ABIS) {
        socId(Build.SOC_MODEL)
    } else null

    val available by lazy { BuildConfig.FLAVOR == "qnn" && deviceSoc()?.let(chips::containsKey) == true }

    private fun entry(
        soc: String, variant: String, source: String, file: String, bytes: Long, sha: String,
        maxTokens: Int = 4096, compiledSoc: String = soc,
    ): Entry {
        val note = if (compiledSoc == soc) "" else " · $compiledSoc 兼容包（实验性）"
        val author = source.substringBefore('/')
        val modelLabel = "$variant · $author$note"
        return Entry(soc, compiledSoc, maxTokens, sha, modelLabel, LlmModelOption(
            id = "gemma4-${variant.lowercase()}-npu-${soc.lowercase()}-$maxTokens-${author.lowercase()}",
            displayName = "${chips.getValue(soc)}（$soc）· Gemma 4 $modelLabel",
            fileName = file,
            url = "https://huggingface.co/$source/$file",
            sizeLabel = "$maxTokens tokens，约 %.2f GB".format(Locale.ROOT, bytes / 1e9),
            minimumSizeBytes = bytes,
        ))
    }

    private fun e2b(soc: String, bytes: Long, sha: String, longContext: Boolean = false): Entry {
        val suffix = if (longContext) "_4k-16k" else ""
        return entry(soc, "E2B", FERTROLL, "gemma-4-E2B-it-v3_Qualcomm_$soc$suffix.litertlm",
            bytes, sha, if (longContext) 16384 else 4096)
    }

    private fun sm8850E2b(device: String) = entry(
        device, "E2B", MORTEN, "gemma-4-E2B-it_SM8850.litertlm",
        2_587_561_077L, "22d0de537221a1aec16611f8eb478dd43a35d84f9623a7aeae650ad722444d43",
        compiledSoc = "SM8850",
    )

    val entries = listOf(
        e2b("SM8550", 3_160_664_288L, "ff365e873a91700875746589ddf324bb546c293c7e3a4743754e4f74ddf2c932"),
        entry("SM8650", "E2B", MORTEN, "gemma-4-E2B-it_SM8650.litertlm",
            2_583_170_165L, "922cb3cee17291f21ea3dd6a7ab1f49a22d2caa130a415e930a12d4f7998a9ed"),
        entry("SM8650", "E4B", OLIVER, "gemma-4-E4B-it-QAT_sm8650.litertlm",
            3_382_758_578L, "3d4e38f4abd2600e8773e491bc561a2ff4773e0c55912e08c8486795917d5277"),
        entry("SM8750", "E2B", MORTEN, "gemma-4-E2B-it_SM8750.litertlm",
            2_583_546_997L, "f59e71cd8af5ead660ef61a9d55ebf33af9f56d82c8b6a69378c06f7ec9dc78a"),
        entry("SM8750", "E4B", MORTEN, "gemma-4-E4B-it_SM8750_text_int4ple.litertlm",
            4_125_446_672L, "36e199cc9909fdb6554a5cb1d7b484c0ea2df7f69c354aa4b09008cab5d4df9c", 2560),
        sm8850E2b("SM8850"),
        entry("SM8850", "E4B", MORTEN, "gemma-4-E4B-it_SM8850_text_int4ple.litertlm",
            4_132_295_184L, "e191b26185a01013c06bbede6341513926cacc7af40e9e792f67278b04ff38b6", 2560),
        sm8850E2b("SM8950"),
    )

    fun orderedFor(soc: String?) = entries.sortedByDescending { it.soc == soc }

    // Keep earlier E2B packages valid for saved selections, backups and manual imports.
    private val knownModels = entries + listOf(
        e2b("SM8650", 2_311_186_656L, "5ef17192d43cb6b084c931da56f1fa3eccf92c91b1ab7772ca08b7d0f211bc0c"),
        e2b("SM8650", 2_355_898_592L, "9f47d3481a361576b99f75e89b866c7e47aa62fa6b322ac3d9256a44a4bc2983", true),
        e2b("SM8750", 2_310_744_288L, "94a9b4ba784548666d61fd5122e0843376374110963f410348d6e947ddf56a6d"),
        e2b("SM8750", 2_353_965_280L, "aa4cfaa37f813d9b6cf5c7dbc09d0c4ce7d9ba5685bba6d3d306523a88cb92b5", true),
        e2b("SM8850", 2_313_922_784L, "9783b13b076517bfd4d199df97464ed07bc87d2b5d2cdddfebef5a6b7c8ef0f3"),
        e2b("SM8850", 2_361_436_384L, "c1584d88277f905650dd101368c1c0c2595fc7d00bd283b8abd79595825f20c7", true),
    )

    fun byId(id: String?) = knownModels.firstOrNull { it.option.id == id }
    fun bySize(size: Long, soc: String?) = match(soc) { it.option.minimumSizeBytes == size }
    fun byDigest(digest: String?, soc: String?) = match(soc) { it.sha256 == digest }
    fun hasFileName(name: String) = knownModels.any { it.option.fileName.equals(name, ignoreCase = true) }

    // The SM8850 and SM8950 entries share one file. Prefer the current chip's entry.
    private inline fun match(soc: String?, matches: (Entry) -> Boolean): Entry? =
        knownModels.firstOrNull { it.soc == soc && matches(it) } ?: knownModels.firstOrNull(matches)

    fun requireCompatible(entry: Entry, soc: String? = deviceSoc()) {
        require(entry.soc == soc) { "该模型适用于 ${entry.soc}，当前设备为 ${soc ?: "未知处理器"}，请选择匹配的 NPU 模型" }
    }

    fun digest(input: InputStream, onRead: (Long) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1024 * 1024)
        var bytes = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
            bytes += count
            onRead(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
