package com.subtitleedit.util

import com.subtitleedit.util.asr.LocalAsrFiles
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.subtitleedit.localllm.GemmaNpuModels
import com.subtitleedit.util.settings.KEY_LLM_NPU_ENABLED
import com.subtitleedit.util.settings.KEY_LLM_NPU_OPTION
import com.subtitleedit.util.settings.KEY_LLM_NPU_PATH
import com.subtitleedit.library.MediaCreditRole
import com.subtitleedit.library.MediaLibraryRepository
import com.subtitleedit.player.PlaybackBackup
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.RealtimeSubtitlePreferences
import com.subtitleedit.ui.MediaAlbumPreferences
import com.subtitleedit.ui.MediaFolderPreferences
import com.subtitleedit.ui.MediaSingerPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** JSON export/import for settings, local resource references and listening statistics. */
object SettingsBackupManager {
    private const val SCHEMA_VERSION = 1
    private val restoredAudioModeSettingsRevision = MutableStateFlow(0L)
    internal val audioModeSettingsRevision = restoredAudioModeSettingsRevision.asStateFlow()
    private val restoredPlayerSettingsRevision = MutableStateFlow(0L)
    internal val playerSettingsRevision = restoredPlayerSettingsRevision.asStateFlow()

    data class RestoreResult(
        val skippedPaths: Int = 0,
        val skippedFavorites: Int = 0,
        val skippedSettings: Int = 0,
        val issues: List<RestoreIssue> = emptyList()
    ) {
        val skippedCount: Int get() = skippedPaths + skippedFavorites + skippedSettings
    }

    suspend fun exportTo(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val json = export(context)
        context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) }
            ?: error("无法打开备份文件")
    }

    suspend fun restoreFrom(context: Context, uri: Uri): RestoreResult = withContext(Dispatchers.IO) {
        val json = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: error("无法读取备份文件")
        restore(context, json)
    }

    fun export(context: Context): String = export(context, MediaLibraryRepository.getInstance(context))

    internal fun export(context: Context, library: MediaLibraryRepository): String {
        val settings = SettingsManager.getInstance(context)
        val root = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("exportedAt", System.currentTimeMillis())
            .put("softwareDirectory", settings.getSoftwareDirectoryPath())
        // Earlier backups did not support loose ORT graphs. Do not reactivate stale pre-migration paths.
        root.put("localAsrFiles", true)
        root.put("settings", encodeSettings(settings.exportSettingsSnapshot()))
        root.put("realtimeSubtitle", encodeSettings(RealtimeSubtitlePreferences(context).exportSettingsSnapshot()))

        val audioModeSettings = JSONObject()
        audioModeStores(context).forEach { (name, store) ->
            audioModeSettings.put(name, encodeSettings(store.exportSettingsSnapshot()))
        }
        root.put("audioModeSettings", audioModeSettings)
        PlaybackBackup(context, library).export()?.let { root.put("playback", it) }
        library.exportListeningStats()?.let { root.put("listeningStats", it) }

        val apiKeys = JSONObject()
        settings.exportAiApiKeys().forEach { (provider, keys) ->
            apiKeys.put(provider, AiApiKeyCodec.encodeBackup(keys))
        }
        val credentials = JSONObject().put("aiApiKeys", apiKeys)
        val appId = settings.getPageTranslationBaiduAppId()
        val secret = settings.getPageTranslationBaiduSecretKey()
        if (appId.isNotBlank() && secret.isNotBlank()) {
            credentials.put("baiduTranslation", JSONObject().put("appId", appId).put("secretKey", secret))
        }
        root.put("credentials", credentials)

        val favorites = FavoriteDirectoryStore(context).load()
        root.put("favorites", JSONObject()
            .put("directories", JSONArray(favorites.paths.toList()))
            .put("mediaLibraryDirectories", JSONArray(favorites.mediaLibraryPaths.toList())))
        return root.toString(2)
    }

    fun restore(context: Context, json: String): RestoreResult =
        restore(context, json, MediaLibraryRepository.getInstance(context))

    internal fun restore(context: Context, json: String, library: MediaLibraryRepository): RestoreResult {
        val root = JSONObject(json)
        require(root.opt("schemaVersion") == SCHEMA_VERSION) { "不支持的备份版本" }
        for (section in listOf("settings", "audioModeSettings", "favorites", "credentials")) {
            require(!root.has(section) || root.optJSONObject(section) != null) { "备份内容格式错误" }
        }
        val settings = SettingsManager.getInstance(context)
        val settingsJson = root.optJSONObject("settings") ?: JSONObject()
        val issues = mutableListOf<RestoreIssue>()
        var skippedPaths = 0
        var skippedFavorites = 0
        fun pathIssue(label: String, reason: RestoreSkipReason) {
            issues += RestoreIssue(label, reason)
            skippedPaths++
        }
        fun reporter(
            section: String, json: JSONObject, fieldLabel: (String, Int) -> String = ::restoreFieldLabel
        ): (String, RestoreSkipReason) -> Unit {
            val labels = json.keys().asSequence().mapIndexed { index, key ->
                key to "$section · ${fieldLabel(key, index)}"
            }.toMap()
            return { key, reason -> issues += RestoreIssue(labels.getValue(key), reason) }
        }
        val settingIssue = reporter("设置", settingsJson)
        val restored = decodeSettings(settingsJson, settingIssue)
        val legacyDirectory = restored.remove("model_directory")
        val softwareDirectory = root.opt("softwareDirectory") ?: legacyDirectory
        if (softwareDirectory != null) {
            val directory = (softwareDirectory as? String)?.let { localFile(it) ?: resolveLocalDocumentReference(it) }
            if (directory != null && directory.isDirectory && directory.canRead() && directory.canWrite()) {
                settings.setSoftwareDirectory(directory.absolutePath)
            } else {
                pathIssue("软件目录", if (softwareDirectory !is String) RestoreSkipReason.TYPE
                    else directoryFailure(directory))
            }
        }

        val npuModelKey = "sensevoice_npu_model_path"
        val npuTokensKey = "sensevoice_npu_tokens_path"
        val durationKey = "sensevoice_npu_duration_seconds"
        val npuModel = (restored[npuModelKey] as? String)?.let(::localFile)
        val npuTokens = (restored[npuTokensKey] as? String)?.let(::localFile)
        val gemmaSoc = GemmaNpuModels.deviceSoc()
        val gemmaSupported = GemmaNpuModels.available
        val gemmaEntry = GemmaNpuModels.byId(restored[KEY_LLM_NPU_OPTION] as? String)
        if (!gemmaSupported && restored[KEY_LLM_NPU_ENABLED] == true) {
            restored.remove(KEY_LLM_NPU_ENABLED)
            settingIssue(KEY_LLM_NPU_ENABLED, RestoreSkipReason.GEMMA_NPU)
        }
        // A model's context limit and chip identity belong to its path, even in a partial restore.
        if (KEY_LLM_NPU_PATH !in restored && restored.remove(KEY_LLM_NPU_OPTION) != null) {
            settingIssue(KEY_LLM_NPU_OPTION, RestoreSkipReason.DEPENDENCY)
        }
        settings.modelPathGroups.forEach { group ->
            if (group.none(settingsJson::has)) return@forEach
            val failures = mutableMapOf<String, RestoreSkipReason>()
            // An omitted component or a mix of blank and populated paths would leave a hybrid model.
            val optionalHeads = group.first() == "parakeet_ctc_model_path" &&
                group.slice(1..2).all { !settingsJson.has(it) || restored[it] == "" }
            val required = if (optionalHeads) listOf(group.first(), group.last()) else group
            val complete = required.all { !(restored[it] as? String).isNullOrBlank() }
            val cleared = required.all { restored[it] == "" }
            if (optionalHeads && (complete || cleared)) {
                // Older two-path backups must never inherit a TDT pair from a different model.
                group.slice(1..2).forEach { restored[it] = "" }
            }
            for (key in group) {
                if (!settingsJson.has(key)) continue
                val value = restored[key]
                if (value !is String) { failures[key] = RestoreSkipReason.TYPE; continue }
                if (value.isEmpty()) continue
                if (key == KEY_LLM_NPU_PATH && (!gemmaSupported || gemmaEntry?.soc != gemmaSoc)) {
                    failures[key] = RestoreSkipReason.GEMMA_NPU
                    continue
                }
                val reference = modelReference(context, key, value)
                if (reference == null) {
                    val file = localFile(value) ?: resolveLocalDocumentReference(value)
                    failures[key] = when {
                        file == null -> RestoreSkipReason.URI
                        !file.exists() -> RestoreSkipReason.MISSING
                        !file.canRead() -> RestoreSkipReason.PERMISSION
                        key == "funasr_nano_npu_path" -> RestoreSkipReason.NPU
                        key == "funasr_nano_model_path" || key == "qwen3_forced_aligner_path" ||
                            key.startsWith("qwen3_asr_tokenizer_path.") -> RestoreSkipReason.COMPONENTS
                        else -> RestoreSkipReason.FILE
                    }
                } else restored[key] = reference
            }
            if (complete && npuModelKey in group) {
                // Even readable BINs from an earlier runtime or another phone have to be rebased
                // and checked as a pair below, together with their frontend and device metadata.
                failures[npuModelKey] = RestoreSkipReason.NPU
            }
            if (complete && failures.isEmpty() && !currentAsrBundle(group.map { restored[it] as String }, group.first(), root.optBoolean("localAsrFiles"))) {
                failures[group.first()] = RestoreSkipReason.COMPONENTS
            }
            if (!complete && !cleared) {
                for (key in group) if (settingsJson.has(key)) failures.putIfAbsent(key, RestoreSkipReason.GROUP)
            }
            if (failures.isNotEmpty()) {
                // Resolve an entire matching local SenseVoice pair before deciding it was skipped.
                if (npuModelKey in group && npuModel != null && npuTokens != null &&
                    (!settingsJson.has(durationKey) || restored[durationKey] is Int)
                ) {
                    val local = SenseVoiceNpuModelPathPolicy.relocateBackupPair(
                        npuModel, npuTokens, restored[durationKey] as? Int,
                        SenseVoiceNpuModelImporter.managedModelsRoot(context), settings.getModelDirectory()
                    )
                    if (local != null) {
                        restored[npuModelKey] = Uri.fromFile(local.model).toString()
                        restored[npuTokensKey] = Uri.fromFile(local.tokens).toString()
                        restored[durationKey] = local.seconds
                        return@forEach
                    }
                }
                // Never mix components from different models. A decode failure was already reported.
                group.forEachIndexed { index, key ->
                    if (restored.remove(key) != null) pathIssue("模型 · ${restoreFieldLabel(key, index)}", failures[key] ?: RestoreSkipReason.GROUP)
                }
                if (npuModelKey in group && restored[durationKey] in ModelDownloader.SENSEVOICE_NPU_DURATIONS &&
                    restored[durationKey] != settings.getSenseVoiceNpuDurationSeconds()
                ) {
                    // A retained local context must keep the duration it was compiled for.
                    restored.remove(durationKey)
                    settingIssue(durationKey, RestoreSkipReason.DEPENDENCY)
                }
                if ("funasr_nano_npu_path" in group && restored["funasr_nano_npu_enabled"] == true) {
                    restored.remove("funasr_nano_npu_enabled")
                    settingIssue("funasr_nano_npu_enabled", RestoreSkipReason.DEPENDENCY)
                }
                if (KEY_LLM_NPU_PATH in group) {
                    if (restored.remove(KEY_LLM_NPU_OPTION) != null) {
                        settingIssue(KEY_LLM_NPU_OPTION, RestoreSkipReason.DEPENDENCY)
                    }
                    if (restored[KEY_LLM_NPU_ENABLED] == true) {
                        restored.remove(KEY_LLM_NPU_ENABLED)
                        settingIssue(KEY_LLM_NPU_ENABLED, RestoreSkipReason.DEPENDENCY)
                    }
                }
                if ("vad_model_path" in group && restored["vad_use_built_in_model"] == false) {
                    restored.remove("vad_use_built_in_model")
                    settingIssue("vad_use_built_in_model", RestoreSkipReason.DEPENDENCY)
                }
            }
        }
        restored.keys.filter { it.startsWith("output_directory_") }.forEach { key ->
            val value = restored[key] as? String ?: return@forEach
            if (value.isNotEmpty() && !isOutputDirectory(context, value)) {
                restored.remove(key)
                settingIssue(key, directoryFailure(localFile(value)))
                skippedPaths++
            }
        }
        settings.restoreSettingsSnapshot(restored, settingIssue)

        if (root.has("realtimeSubtitle")) {
            val snapshot = root.optJSONObject("realtimeSubtitle")
            if (snapshot == null) {
                issues += RestoreIssue("实时字幕", RestoreSkipReason.BAD_ENTRY)
            } else {
                val issue = reporter("实时字幕", snapshot)
                RealtimeSubtitlePreferences(context).restoreSettingsSnapshot(decodeSettings(snapshot, issue), issue)
            }
        }

        // This optional section extends version 1; older backups preserve current audio settings.
        val audioModeSettings = root.optJSONObject("audioModeSettings")
        audioModeSettings?.let { audioSettings ->
            val stores = audioModeStores(context)
            val groupIssue = reporter("音频模式", audioSettings)
            for (name in audioSettings.keys()) {
                val store = stores[name]
                val snapshot = audioSettings.optJSONObject(name)
                when {
                    store == null -> groupIssue(name, RestoreSkipReason.UNKNOWN)
                    snapshot == null -> groupIssue(name, RestoreSkipReason.BAD_ENTRY)
                    else -> {
                        val issue = reporter("音频模式 · $name", snapshot)
                        store.restoreSettingsSnapshot(decodeSettings(snapshot, issue), issue)
                    }
                }
            }
        }

        val playback = root.optJSONObject("playback")
        if (playback != null) {
            PlaybackBackup(context, library).restore(playback, issues)
        } else if (root.has("playback")) {
            issues += RestoreIssue("播放数据", RestoreSkipReason.BAD_ENTRY)
        }

        if (root.has("listeningStats")) {
            val stats = root.optJSONObject("listeningStats")
            if (stats == null || !library.restoreListeningStats(stats)) {
                issues += RestoreIssue("音声模式 · 数据统计", RestoreSkipReason.BAD_ENTRY)
            }
        }

        val credentials = root.optJSONObject("credentials")
        if (credentials?.has("baiduTranslation") == true) {
            val baidu = credentials.optJSONObject("baiduTranslation")
            val appId = baidu?.opt("appId") as? String
            val secret = baidu?.opt("secretKey") as? String
            if (!appId.isNullOrBlank() && !secret.isNullOrBlank()) {
                settings.setPageTranslationBaiduCredentials(appId, secret)
            } else {
                issues += RestoreIssue("百度翻译凭据", RestoreSkipReason.BAD_ENTRY)
            }
        }
        val apiKeys = credentials?.optJSONObject("aiApiKeys")
        if (credentials?.has("aiApiKeys") == true && apiKeys == null) {
            issues += RestoreIssue("AI 服务商密钥列表", RestoreSkipReason.BAD_ENTRY)
        }
        if (apiKeys != null) {
            val credentialIssue = reporter("AI 服务商密钥", apiKeys, ::restoreItemId)
            val values = linkedMapOf<String, List<AiApiKey>>()
            val apiKeyNames = apiKeys.keys()
            while (apiKeyNames.hasNext()) {
                val provider = apiKeyNames.next()
                val keys = AiApiKeyCodec.decodeBackup(apiKeys.opt(provider))
                when {
                    keys == null -> credentialIssue(provider, RestoreSkipReason.TYPE)
                    keys.isEmpty() || keys.any { it.key.isBlank() } ->
                        credentialIssue(provider, RestoreSkipReason.EMPTY_KEY)
                    settings.getAiProviders().none { it.id == provider } ->
                        credentialIssue(provider, RestoreSkipReason.PROVIDER)
                    else -> values[provider] = keys
                }
            }
            settings.restoreAiApiKeys(values)
        }

        val favorites = root.optJSONObject("favorites")
        fun favoriteIssue(label: String, reason: RestoreSkipReason) {
            issues += RestoreIssue(label, reason)
            skippedFavorites++
        }
        for ((key, label) in listOf("directories" to "收藏目录列表", "mediaLibraryDirectories" to "媒体库目录列表")) {
            if (favorites?.has(key) == true && favorites.optJSONArray(key) == null)
                favoriteIssue(label, RestoreSkipReason.BAD_ENTRY)
        }
        favorites?.optJSONArray("directories")?.let { directories ->
            val valid = linkedSetOf<String>()
            for (index in 0 until directories.length()) {
                val path = (directories.opt(index) as? String)?.trim().orEmpty()
                if (path.isNotEmpty() && File(path).isDirectory && File(path).canRead()) {
                    valid += File(path).absolutePath
                } else {
                    val file = File(path)
                    favoriteIssue("收藏目录 · 第 ${index + 1} 项", when {
                        directories.opt(index) !is String -> RestoreSkipReason.TYPE
                        path.isBlank() -> RestoreSkipReason.FAVORITE
                        !file.exists() -> RestoreSkipReason.MISSING
                        !file.canRead() -> RestoreSkipReason.PERMISSION
                        else -> RestoreSkipReason.FAVORITE
                    })
                }
            }
            val mediaLibraryPaths = linkedSetOf<String>()
            favorites.optJSONArray("mediaLibraryDirectories")?.let { libraryDirectories ->
                for (index in 0 until libraryDirectories.length()) {
                    val path = (libraryDirectories.opt(index) as? String)?.trim().orEmpty()
                    if (path.isNotEmpty()) mediaLibraryPaths += File(path).absolutePath
                    else favoriteIssue("媒体库目录 · 第 ${index + 1} 项",
                        if (libraryDirectories.opt(index) !is String) RestoreSkipReason.TYPE else RestoreSkipReason.FAVORITE)
                }
            }
            if (valid.isNotEmpty() || directories.length() == 0) {
                FavoriteDirectoryStore(context).replace(valid, mediaLibraryPaths)
            }
        }
        if (audioModeSettings?.optJSONObject("player") != null || playback?.has("bookmarks") == true) {
            restoredPlayerSettingsRevision.update { it + 1L }
        }
        if (audioModeSettings != null) restoredAudioModeSettingsRevision.update { it + 1L }
        return RestoreResult(skippedPaths, skippedFavorites, issues.size - skippedPaths - skippedFavorites, issues.toList())
    }

    fun resetToDefaults(context: Context) {
        SettingsManager.getInstance(context).resetToDefaults()
        audioModeStores(context).values.forEach { it.resetToDefaults() }
        restoredPlayerSettingsRevision.update { it + 1L }
        restoredAudioModeSettingsRevision.update { it + 1L }
    }

    private fun audioModeStores(context: Context): Map<String, SettingsSnapshotStore> = linkedMapOf(
        "player" to PlayerPreferences.getInstance(context),
        "albums" to MediaAlbumPreferences(context),
        "folders" to MediaFolderPreferences(context),
        "singers" to MediaSingerPreferences(context, MediaCreditRole.SINGER),
        "artists" to MediaSingerPreferences(context, MediaCreditRole.ARTIST),
        "composers" to MediaSingerPreferences(context, MediaCreditRole.COMPOSER),
        "genres" to MediaSingerPreferences(context, MediaCreditRole.GENRE)
    )

    private fun encodeSettings(values: Map<String, Any>) = JSONObject().apply {
        values.forEach { (key, value) -> encodeValue(value)?.let { put(key, it) } }
    }

    private fun encodeValue(value: Any?): JSONObject? = when (value) {
        is String -> JSONObject().put("type", "string").put("value", value)
        is Boolean -> JSONObject().put("type", "boolean").put("value", value)
        is Int -> JSONObject().put("type", "int").put("value", value)
        is Float -> if (value.isFinite()) JSONObject().put("type", "float").put("value", value.toDouble()) else null
        else -> null
    }

    private fun decodeSettings(snapshot: JSONObject, onSkip: (String, RestoreSkipReason) -> Unit): MutableMap<String, Any> {
        val values = linkedMapOf<String, Any>()
        snapshot.keys().forEach { key ->
            val entry = snapshot.optJSONObject(key)
            if (entry == null || entry.opt("type") !is String || !entry.has("value")) {
                onSkip(key, RestoreSkipReason.BAD_ENTRY)
                return@forEach
            }
            val raw = entry.opt("value")
            // optInt/optBoolean coerce mismatched types and silently supply defaults.
            val decoded: Any? = when (entry.opt("type") as? String) {
                "string" -> raw as? String
                "boolean" -> raw as? Boolean
                "int" -> raw as? Int
                "float" -> (raw as? Number)?.toFloat()?.takeIf { it.isFinite() }
                else -> {
                    onSkip(key, RestoreSkipReason.UNSUPPORTED_TYPE)
                    return@forEach
                }
            }
            if (decoded != null) values[key] = decoded
            else onSkip(key, if (raw is Number && entry.opt("type") in setOf("float", "int"))
                RestoreSkipReason.VALUE else RestoreSkipReason.TYPE)
        }
        return values
    }

    private fun directoryFailure(file: File?): RestoreSkipReason = when {
        file == null -> RestoreSkipReason.URI
        !file.exists() -> RestoreSkipReason.MISSING
        file.isDirectory && (!file.canRead() || !file.canWrite()) -> RestoreSkipReason.PERMISSION
        else -> RestoreSkipReason.DIRECTORY
    }

    private fun isOutputDirectory(context: Context, value: String): Boolean = runCatching {
        val file = localFile(value)
        if (file != null) file.isDirectory && file.canRead() && file.canWrite()
        else DocumentFile.fromTreeUri(context, Uri.parse(value))?.run { isDirectory && canRead() && canWrite() } == true
    }.getOrDefault(false)

    private fun currentAsrBundle(paths: List<String>, key: String, allowManual: Boolean): Boolean {
        val choice = when (key) {
            "sensevoice_model_path" -> AsrModelChoice.SENSEVOICE
            "haas_encoder_path" -> AsrModelChoice.HAAS
            "parakeet_ctc_model_path" -> AsrModelChoice.PARAKEET_CTC
            "parakeet_tdt_encoder_path" -> AsrModelChoice.PARAKEET_TDT
            "qwen3_asr_encoder_path.0.6b" -> AsrModelChoice.QWEN_SMALL
            "qwen3_asr_encoder_path.1.7b" -> AsrModelChoice.QWEN_LARGE
            else -> return true
        }
        val selection = if (paths.size == 2) AsrModelPaths(paths[0], tokens = paths[1])
            else AsrModelPaths(paths[0], paths[1], paths[2], paths[3])
        return if (allowManual) runCatching { selection.resolve(choice) }.isSuccess
        else selection.directoryFor(choice.cpuBundle) != null
    }

    private fun modelReference(context: Context, key: String, value: String): String? = runCatching {
        if (key.startsWith("sensevoice_npu_") && SenseVoiceNpuModelPathPolicy.isObsoleteCache(value)) return null
        val local = localFile(value)
        val tokenizer = key.startsWith("qwen3_asr_tokenizer_path.")
        val needsLocal = tokenizer || key == "funasr_nano_npu_path" || key == "funasr_nano_model_path" || key == "qwen3_forced_aligner_path"
        if (local == null && !needsLocal && value.startsWith("content://")) {
            // Some document providers expose a readable stream without reliable metadata.
            val readable = runCatching {
                context.contentResolver.openInputStream(Uri.parse(value))?.use { it.read() != -1 } == true
            }.getOrDefault(false)
            if (readable) return value
        }
        val file = local ?: resolveLocalDocumentReference(value) ?: return null
        val valid = when {
            key == "funasr_nano_npu_path" -> FunAsrNpu.fromFile(context, file) != null
            key == "funasr_nano_model_path" -> FunAsrLocalGraphs.usable(file)
            tokenizer -> LocalAsrFiles.tokenizerReady(file)
            key == "qwen3_forced_aligner_path" -> Qwen3ForcedAlignerModelFiles.isConfigured(file, context.filesDir)
            else -> file.isFile && file.canRead() && file.length() > 0L
        }
        if (!valid) null else if (local != null) value else Uri.fromFile(file).toString()
    }.getOrNull()

    private fun localFile(value: String): File? {
        val uri = Uri.parse(value)
        return when (uri.scheme?.lowercase()) {
            null, "" -> File(value)
            "file" -> File(uri.path ?: return null)
            else -> null
        }?.takeIf { it.isAbsolute }
    }

    /** Recover a primary-storage document URI when the provider no longer exposes metadata. */
    private fun resolveLocalDocumentReference(value: String): File? = runCatching {
        val uri = Uri.parse(value)
        if (uri.scheme != "content") return null
        val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            ?: runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            ?: return null
        val parts = documentId.split(':', limit = 2)
        if (!parts.firstOrNull().equals("primary", ignoreCase = true)) return null
        val relative = parts.getOrNull(1).orEmpty()
        if (relative.isBlank()) return null
        val root = Environment.getExternalStorageDirectory().canonicalFile
        File(root, relative).canonicalFile.takeIf { it.toPath().startsWith(root.toPath()) && it.exists() }
    }.getOrNull()
}
