package com.subtitleedit.player

import android.content.Context
import com.subtitleedit.library.MediaLibraryRepository
import org.json.JSONArray
import org.json.JSONObject

internal data class MainPlayerSession(
    val paths: List<String>,
    val index: Int,
    val mode: PlayerPlayMode?,
    val positionMs: Long,
    val queueSource: PlayerQueueSource?,
    val audioMode: Boolean
)

/** Saves the selected occurrence and its position together, independently of listening history. */
internal class MainPlayerSessionStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("main_player_session", Context.MODE_PRIVATE)

    fun read(): MainPlayerSession? = runCatching {
        val data = JSONObject(preferences.getString(KEY_SESSION, null) ?: return null)
        val paths = data.getJSONArray("paths").strings()
        val index = data.getInt("index")
        if (index !in paths.indices) return null
        val source = data.optJSONObject("source")?.let { source ->
            val kind = PlayerQueueSourceKind.entries.firstOrNull { it.name == source.optString("kind") }
            if (kind == null) null else PlayerQueueSource(kind, source.getString("key"), source.getJSONArray("roots").strings())
        }
        MainPlayerSession(
            paths = paths,
            index = index,
            mode = PlayerPlayMode.entries.firstOrNull { it.name == data.optString("mode") },
            positionMs = data.optLong("position_ms").coerceAtLeast(0L),
            queueSource = source,
            audioMode = data.optBoolean("audio_mode")
        )
    }.getOrNull()

    fun save(session: MainPlayerSession) {
        preferences.edit().putString(KEY_SESSION, encode(session).toString()).apply()
    }

    fun exportSession(): JSONObject? = read()?.let(::encode)

    private fun encode(session: MainPlayerSession): JSONObject {
        val data = JSONObject()
            .put("paths", JSONArray(session.paths))
            .put("index", session.index)
            .put("mode", session.mode?.name)
            .put("position_ms", session.positionMs)
            .put("audio_mode", session.audioMode)
        session.queueSource?.let { source ->
            data.put("source", JSONObject().put("kind", source.kind.name).put("key", source.key)
                .put("roots", JSONArray(source.roots)))
        }
        return data
    }

    fun restoreSession(data: JSONObject, playlistIds: Map<Long, Long>): Boolean {
        val paths = data.optJSONArray("paths")?.backupStrings() ?: return false
        val index = data.opt("index") as? Int ?: return false
        if (index !in paths.indices) return false
        val mode = if (data.has("mode")) {
            PlayerPlayMode.entries.find { it.name == data.opt("mode") } ?: return false
        } else null
        val position = data.opt("position_ms").backupMillis() ?: return false
        val audio = data.opt("audio_mode") as? Boolean ?: return false
        var source: PlayerQueueSource? = null
        if (data.has("source")) {
            val entry = data.optJSONObject("source") ?: return false
            val kind = PlayerQueueSourceKind.entries.find { it.name == entry.opt("kind") } ?: return false
            val key = entry.opt("key") as? String ?: return false
            val roots = entry.optJSONArray("roots")?.backupStrings() ?: return false
            // Never bind a foreign playlist ID to an unrelated local playlist.
            val mapped = if (kind == PlayerQueueSourceKind.PLAYLIST) {
                val id = key.toLongOrNull() ?: return false
                if (id == MediaLibraryRepository.FAVORITES_PLAYLIST_ID) key else playlistIds[id]?.toString()
            } else key
            if (mapped != null) source = PlayerQueueSource(kind, mapped, roots)
        }
        save(MainPlayerSession(paths, index, mode, position, source, audio))
        return true
    }

    private fun JSONArray.backupStrings(): List<String>? = List(length()) { index ->
        (opt(index) as? String)?.takeIf { it.isNotBlank() && '\u0000' !in it } ?: return null
    }

    fun clear() {
        preferences.edit().remove(KEY_SESSION).apply()
    }

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    private companion object {
        const val KEY_SESSION = "session"
    }
}
