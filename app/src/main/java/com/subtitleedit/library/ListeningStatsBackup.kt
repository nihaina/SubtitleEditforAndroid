package com.subtitleedit.library

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import android.util.JsonReader
import android.util.JsonToken
import java.time.LocalDate
import org.json.JSONObject

/** A versioned snapshot of just the statistics tables. The repository owns the transaction. */
internal object ListeningStatsBackup {
    // Each row is an array in this fixed column order. Never take SQL identifiers from a backup.
    private val tables = linkedMapOf(
        "daily_stats" to "date,duration_ms,track_count,play_count",
        "listening_sessions" to "id,media_path,title,artist,album,is_video,listening_date,start_at_ms,last_active_at_ms,duration_ms,track_count",
        "playback_history" to "id,path,title,artist,album,is_video,duration_ms,position_ms,played_at_ms,play_count",
        "playback_runs" to "playback_id,path",
        "listening_day_tracks" to "date,path",
        "listening_day_plays" to "date,playback_id,path",
        "legacy_listening_plays" to "date,path,play_count",
        "listening_intervals" to "playback_id,started_at_ms,duration_ms",
    )

    fun export(db: SQLiteDatabase): JSONObject? = LibraryBackupRows.export(db, tables)

    fun restore(db: SQLiteDatabase, snapshot: JSONObject) {
        LibraryBackupRows.read(snapshot) { reader ->
            var hasRows = false
            for ((table, columns) in tables) {
                require(reader.nextName() == table)
                reader.beginArray()
                db.delete(table, null, null)
                val fields = columns.split(',')
                val placeholders = fields.joinToString(",") { "?" }
                db.compileStatement("INSERT INTO $table($columns) VALUES ($placeholders)").use { insert ->
                    while (reader.hasNext()) {
                        reader.beginArray()
                        fields.forEachIndexed { i, field -> insert.bindField(i + 1, field, reader) }
                        reader.endArray()
                        insert.executeInsert()
                        hasRows = true
                    }
                }
                reader.endArray()
            }
            require(hasRows)
        }
    }

    private fun SQLiteStatement.bindField(index: Int, field: String, reader: JsonReader) {
        when (field) {
            "date", "listening_date", "path", "media_path", "playback_id", "title", "artist", "album" -> {
                require(reader.peek() == JsonToken.STRING)
                val text = reader.nextString()
                when (field) {
                    "date", "listening_date" -> require(text.length == 10 && runCatching { LocalDate.parse(text) }.isSuccess)
                    "path", "media_path", "playback_id" -> require(text.isNotBlank())
                }
                bindString(index, text)
            }
            else -> {
                require(reader.peek() == JsonToken.NUMBER)
                val number = reader.nextString().toLong()
                when (field) {
                    "id" -> require(number > 0)
                    "is_video" -> require(number in 0L..1L)
                    "play_count", "track_count" -> require(number in 0L..Int.MAX_VALUE.toLong())
                    "duration_ms", "position_ms" -> require(number >= 0)
                }
                bindLong(index, number)
            }
        }
    }
}
