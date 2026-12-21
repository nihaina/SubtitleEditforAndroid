package com.subtitleedit.library

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.time.LocalDate
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONObject

/** A versioned snapshot of just the statistics tables. The repository owns the transaction. */
internal object ListeningStatsBackup {
    private const val VERSION = 1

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

    fun export(db: SQLiteDatabase): JSONObject? {
        // The player flushes every five seconds. Stream rows into gzip instead of building a
        // JSON object tree for potentially hundreds of thousands of intervals.
        val bytes = ByteArrayOutputStream()
        var hasRows = false
        JsonWriter(GZIPOutputStream(bytes).bufferedWriter()).use { writer ->
            writer.beginObject()
            for ((table, columns) in tables) {
                writer.name(table).beginArray()
                db.rawQuery("SELECT $columns FROM $table", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        hasRows = true
                        writer.beginArray()
                        for (i in 0 until cursor.columnCount) {
                            if (cursor.getType(i) == android.database.Cursor.FIELD_TYPE_STRING) {
                                writer.value(cursor.getString(i))
                            } else {
                                writer.value(cursor.getLong(i))
                            }
                        }
                        writer.endArray()
                    }
                }
                writer.endArray()
            }
            writer.endObject()
        }
        // A settings-only backup must not clear another device's history.
        if (!hasRows) return null
        return JSONObject()
            .put("version", VERSION)
            .put("gzipBase64", Base64.getEncoder().encodeToString(bytes.toByteArray()))
    }

    fun restore(db: SQLiteDatabase, snapshot: JSONObject) {
        require(snapshot.opt("version") == VERSION)
        val data = requireNotNull(snapshot.opt("gzipBase64") as? String)
        val gzip = GZIPInputStream(Base64.getDecoder().decode(data).inputStream())
        JsonReader(InputStreamReader(gzip, Charsets.UTF_8.newDecoder())).use { reader ->
            reader.beginObject()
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
            reader.endObject()
            // Read through the gzip trailer (including its checksum) before committing.
            require(reader.peek() == JsonToken.END_DOCUMENT && hasRows)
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
