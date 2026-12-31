package com.subtitleedit.player

import android.content.Context
import com.subtitleedit.library.MediaLibraryRepository
import com.subtitleedit.util.RestoreIssue
import com.subtitleedit.util.RestoreSkipReason
import org.json.JSONObject

/** Per-file data is kept separate from preference defaults and listening history. */
internal class PlaybackBackup(context: Context, private val library: MediaLibraryRepository) {
    private val player = PlayerPreferences.getInstance(context)
    private val bookmarks = PlayerBookmarkStore.create(context.filesDir)
    private val session = MainPlayerSessionStore(context)

    fun export(): JSONObject? {
        val data = JSONObject()
        library.exportCollections()?.let { data.put("collections", it) }
        player.exportPositions().takeIf { it.length() > 0 }?.let { data.put("positions", it) }
        bookmarks.exportBookmarks().takeIf { it.length() > 0 }?.let { data.put("bookmarks", it) }
        session.exportSession()?.let { data.put("session", it) }
        return data.takeIf { it.length() > 0 }
    }

    fun restore(data: JSONObject, issues: MutableList<RestoreIssue>) {
        fun section(key: String, title: String, apply: (JSONObject) -> Boolean) {
            if (!data.has(key)) return
            val value = data.optJSONObject(key)
            if (value == null || !apply(value)) issues += RestoreIssue(title, RestoreSkipReason.BAD_ENTRY)
        }

        var playlistIds: Map<Long, Long>? = emptyMap()
        section("collections", "歌曲收藏、歌单及播放队列") {
            playlistIds = library.restoreCollections(it)
            playlistIds != null
        }
        section("positions", "逐文件续播进度", player::restorePositions)
        section("bookmarks", "播放器书签", bookmarks::restoreBookmarks)
        section("session", "上次播放会话") { entry ->
            playlistIds?.let { session.restoreSession(entry, it) } == true
        }
    }
}

internal fun Any?.backupMillis(): Long? = when (this) {
    is Long -> this
    is Int -> toLong()
    else -> null
}?.takeIf { it >= 0 }
