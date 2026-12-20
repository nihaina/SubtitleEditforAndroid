package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.subtitleedit.library.MediaCreditRole
import com.subtitleedit.player.PlayerPreferences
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

/** JSON export/import for user settings and references to locally selected resources. */
object SettingsBackupManager {
    private const val SCHEMA_VERSION = 1
    private val restoredAudioModeSettingsRevision = MutableStateFlow(0L)
    internal val audioModeSettingsRevision = restoredAudioModeSettingsRevision.asStateFlow()
    private val restoredPlayerSettingsRevision = MutableStateFlow(0L)
    internal val playerSettingsRevision = restoredPlayerSettingsRevision.asStateFlow()

    data class RestoreResult(
        val skippedPaths: Int = 0,
        val skippedFavorites: Int = 0,
        val skippedSettings: Int = 0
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

    fun export(context: Context): String {
        val settings = SettingsManager.getInstance(context)
        val root = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("exportedAt", System.currentTimeMillis())
            .put("softwareDirectory", settings.getSoftwareDirectoryPath())
        val settingsJson = JSONObject()
        settings.exportSettingsSnapshot().forEach { (key, value) ->
            encodeValue(value)?.let { settingsJson.put(key, it) }
        }
        root.put("settings", settingsJson)

        val audioModeSettings = JSONObject()
        audioModeStores(context).forEach { (name, store) ->
            val snapshot = JSONObject()
            store.exportSettingsSnapshot().forEach { (key, value) ->
                encodeValue(value)?.let { snapshot.put(key, it) }
            }
            audioModeSettings.put(name, snapshot)
        }
        root.put("audioModeSettings", audioModeSettings)

        val credentials = JSONObject()
        settings.exportAiApiKeys().forEach { (provider, key) -> credentials.put(provider, key) }
        root.put("credentials", JSONObject().put("aiApiKeys", credentials))

        val favorites = FavoriteDirectoryStore(context).load()
        root.put("favorites", JSONObject()
            .put("directories", JSONArray(favorites.paths.toList()))
            .put("mediaLibraryDirectories", JSONArray(favorites.mediaLibraryPaths.toList())))
        return root.toString(2)
    }

    fun restore(context: Context, json: String): RestoreResult {
        val root = JSONObject(json)
        require(root.opt("schemaVersion") == SCHEMA_VERSION) { "不支持的备份版本" }
        for (section in listOf("settings", "audioModeSettings", "favorites", "credentials")) {
            require(!root.has(section) || root.optJSONObject(section) != null) { "备份内容格式错误" }
        }
        val settings = SettingsManager.getInstance(context)
        val settingsJson = root.optJSONObject("settings") ?: JSONObject()
        val restored = decodeSettings(settingsJson)
        var skippedSettings = settingsJson.length() - restored.size
        var skippedPaths = 0
        val legacyDirectory = restored.remove("model_directory")
        val softwareDirectory = root.opt("softwareDirectory") ?: legacyDirectory
        if (softwareDirectory != null) {
            val directory = (softwareDirectory as? String)?.let { localFile(it) ?: resolveLocalDocumentReference(it) }
            if (directory != null && directory.isDirectory && directory.canRead() && directory.canWrite()) {
                settings.setSoftwareDirectory(directory.absolutePath)
            } else {
                skippedPaths++
            }
        }

        settings.modelPathGroups.forEach { group ->
            val invalid = group.any { key ->
                if (!settingsJson.has(key)) return@any false
                val value = restored[key] as? String ?: return@any true
                if (value.isEmpty()) return@any false
                val reference = modelReference(context, key, value) ?: return@any true
                restored[key] = reference
                false
            }
            if (invalid) {
                // Don't mix a new encoder with old weights or tokens after a failed import.
                group.forEach { if (restored.remove(it) != null) skippedPaths++ }
                if ("funasr_nano_npu_path" in group && restored["funasr_nano_npu_enabled"] == true) {
                    restored.remove("funasr_nano_npu_enabled")
                    skippedSettings++
                }
                if ("vad_model_path" in group && restored["vad_use_built_in_model"] == false) {
                    restored.remove("vad_use_built_in_model")
                    skippedSettings++
                }
            }
        }
        restored.keys.filter { it.startsWith("output_directory_") }.forEach { key ->
            val value = restored[key] as? String ?: return@forEach
            if (value.isNotEmpty() && !isOutputDirectory(context, value)) {
                restored.remove(key)
                skippedPaths++
            }
        }
        skippedSettings += settings.restoreSettingsSnapshot(restored)

        // This optional section extends version 1; older backups preserve current audio settings.
        val audioModeSettings = root.optJSONObject("audioModeSettings")
        audioModeSettings?.let { audioSettings ->
            audioModeStores(context).forEach { (name, store) ->
                val snapshot = audioSettings.optJSONObject(name) ?: return@forEach
                val values = decodeSettings(snapshot)
                skippedSettings += snapshot.length() - values.size + store.restoreSettingsSnapshot(values)
            }
        }

        val apiKeys = root.optJSONObject("credentials")?.optJSONObject("aiApiKeys")
        if (apiKeys != null) {
            val values = linkedMapOf<String, String>()
            val apiKeyNames = apiKeys.keys()
            while (apiKeyNames.hasNext()) {
                val provider = apiKeyNames.next()
                val key = apiKeys.opt(provider) as? String
                if (!key.isNullOrBlank() && settings.getAiProviders().any { it.id == provider }) {
                    values[provider] = key
                } else skippedSettings++
            }
            settings.restoreAiApiKeys(values)
        }

        var skippedFavorites = 0
        val favorites = root.optJSONObject("favorites")
        favorites?.optJSONArray("directories")?.let { directories ->
            val valid = linkedSetOf<String>()
            for (index in 0 until directories.length()) {
                val path = (directories.opt(index) as? String)?.trim().orEmpty()
                if (path.isNotEmpty() && File(path).isDirectory && File(path).canRead()) {
                    valid += File(path).absolutePath
                } else {
                    skippedFavorites++
                }
            }
            val mediaLibraryPaths = linkedSetOf<String>()
            favorites.optJSONArray("mediaLibraryDirectories")?.let { libraryDirectories ->
                for (index in 0 until libraryDirectories.length()) {
                    val path = (libraryDirectories.opt(index) as? String)?.trim().orEmpty()
                    if (path.isNotEmpty()) mediaLibraryPaths += File(path).absolutePath
                }
            }
            if (valid.isNotEmpty() || directories.length() == 0) {
                FavoriteDirectoryStore(context).replace(valid, mediaLibraryPaths)
            }
        }
        if (audioModeSettings?.optJSONObject("player") != null) restoredPlayerSettingsRevision.update { it + 1L }
        if (audioModeSettings != null) restoredAudioModeSettingsRevision.update { it + 1L }
        return RestoreResult(skippedPaths, skippedFavorites, skippedSettings)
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

    private fun encodeValue(value: Any?): JSONObject? = when (value) {
        is String -> JSONObject().put("type", "string").put("value", value)
        is Boolean -> JSONObject().put("type", "boolean").put("value", value)
        is Int -> JSONObject().put("type", "int").put("value", value)
        is Float -> if (value.isFinite()) JSONObject().put("type", "float").put("value", value.toDouble()) else null
        else -> null
    }

    private fun decodeSettings(snapshot: JSONObject): MutableMap<String, Any> {
        val values = linkedMapOf<String, Any>()
        snapshot.keys().forEach { key ->
            val entry = snapshot.optJSONObject(key) ?: return@forEach
            val raw = entry.opt("value")
            // optInt/optBoolean coerce mismatched types and silently supply defaults.
            val decoded: Any? = when (entry.opt("type") as? String) {
                "string" -> raw as? String
                "boolean" -> raw as? Boolean
                "int" -> raw as? Int
                "float" -> (raw as? Number)?.toFloat()?.takeIf { it.isFinite() }
                else -> null
            }
            if (decoded != null) values[key] = decoded
        }
        return values
    }

    private fun isOutputDirectory(context: Context, value: String): Boolean = runCatching {
        val file = localFile(value)
        if (file != null) file.isDirectory && file.canRead() && file.canWrite()
        else DocumentFile.fromTreeUri(context, Uri.parse(value))?.run { isDirectory && canRead() && canWrite() } == true
    }.getOrDefault(false)

    private fun modelReference(context: Context, key: String, value: String): String? = runCatching {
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
            key == "funasr_nano_model_path" -> FunAsrNanoModel.isComplete(file)
            tokenizer -> QwenHuggingFaceTokenizer.hasRequiredFiles(file)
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
