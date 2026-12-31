package com.subtitleedit.library

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject

/** Keep collections independent of listening statistics and of the rebuildable media index. */
internal object MediaCollectionsBackup {
    private val tables = linkedMapOf(
        "favorites" to TRACK_COLUMNS,
        "playlists" to "id,name,created_at_ms,updated_at_ms",
        "playlist_items" to "playlist_id,$TRACK_COLUMNS",
        "current_queue" to "path,title,is_video,is_current,updated_at_ms",
    )

    fun export(db: SQLiteDatabase): JSONObject? = LibraryBackupRows.export(db, tables, mapOf(
        "playlists" to "id",
        "playlist_items" to "playlist_id,sort_order,id",
        "current_queue" to "sort_order",
    ))

    /** IDs are local to one database. Merge same-name playlists and map saved session references. */
    fun restore(db: SQLiteDatabase, snapshot: JSONObject): Map<Long, Long> {
        val ids = mutableMapOf<Long, Long>()
        val nextOrder = mutableMapOf<Long, Long>()
        LibraryBackupRows.read(snapshot) { reader ->
            val favorites = reader.rows("favorites") {
                db.insertWithOnConflict("favorites", null, track(), SQLiteDatabase.CONFLICT_IGNORE)
            }
            reader.rows("playlists") {
                val source = number()
                val name = text()
                require(source > 0 && source !in ids && name.isNotBlank())
                val created = number()
                val updated = number()
                val target = db.rawQuery("SELECT id FROM playlists WHERE name=?", arrayOf(name)).use {
                    if (it.moveToFirst()) it.getLong(0) else db.insertOrThrow("playlists", null, ContentValues().apply {
                        put("name", name)
                        put("created_at_ms", created)
                        put("updated_at_ms", updated)
                    })
                }
                require(target !in nextOrder)
                ids[source] = target
                nextOrder[target] = db.rawQuery(
                    "SELECT COALESCE(MAX(sort_order)+1,0) FROM playlist_items WHERE playlist_id=?",
                    arrayOf(target.toString()),
                ).use { it.moveToFirst(); it.getLong(0) }
            }
            reader.rows("playlist_items") {
                val target = requireNotNull(ids[number()])
                val order = nextOrder.getValue(target)
                val entry = track().apply {
                    put("playlist_id", target)
                    put("sort_order", order)
                }
                if (db.insertWithOnConflict("playlist_items", null, entry, SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
                    nextOrder[target] = order + 1
                }
            }
            var selected = 0
            val queued = reader.rows("current_queue") { index ->
                if (index == 0) db.delete("current_queue", null, null)
                val entry = ContentValues().apply {
                    put("sort_order", index)
                    put("path", path())
                    put("title", text())
                    put("is_video", flag())
                    put("is_current", flag().also { selected += it })
                    put("updated_at_ms", number())
                }
                db.insertOrThrow("current_queue", null, entry)
            }
            require(queued == 0 || selected == 1)
            require(favorites > 0 || ids.isNotEmpty() || queued > 0)
        }
        return ids
    }

    private fun JsonReader.rows(table: String, row: JsonReader.(Int) -> Unit): Int {
        require(nextName() == table)
        beginArray()
        var index = 0
        while (hasNext()) {
            beginArray()
            row(index++)
            endArray()
        }
        endArray()
        return index
    }

    private fun JsonReader.track() = ContentValues().apply {
        put("path", path())
        put("title", text())
        put("artist", text())
        put("album", text())
        put("is_video", flag())
        put("duration_ms", number())
        put("added_at_ms", number())
    }

    private fun JsonReader.text(): String {
        require(peek() == JsonToken.STRING)
        return nextString()
    }

    private fun JsonReader.path() = text().also { require(it.isNotBlank() && '\u0000' !in it) }

    private fun JsonReader.number(): Long {
        require(peek() == JsonToken.NUMBER)
        return nextString().toLong().also { require(it >= 0) }
    }

    private fun JsonReader.flag() = number().also { require(it <= 1) }.toInt()
}
