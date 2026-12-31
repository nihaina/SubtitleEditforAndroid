package com.subtitleedit.library

import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONObject

/** Compact, versioned rows. The caller supplies fixed queries and owns the database transaction. */
internal object LibraryBackupRows {
    private const val VERSION = 1

    fun export(db: SQLiteDatabase, tables: Map<String, String>, orderBy: Map<String, String> = emptyMap()): JSONObject? {
        // The player flushes every five seconds. Stream rows into gzip instead of building a
        // JSON object tree for potentially hundreds of thousands of intervals.
        val bytes = ByteArrayOutputStream()
        var hasRows = false
        JsonWriter(GZIPOutputStream(bytes).bufferedWriter()).use { writer ->
            writer.beginObject()
            for ((table, columns) in tables) {
                writer.name(table).beginArray()
                val order = orderBy[table]?.let { " ORDER BY $it" }.orEmpty()
                db.rawQuery("SELECT $columns FROM $table$order", null).use { cursor ->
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
        // A settings-only backup must not clear another device's data.
        if (!hasRows) return null
        return JSONObject()
            .put("version", VERSION)
            .put("gzipBase64", Base64.getEncoder().encodeToString(bytes.toByteArray()))
    }

    fun read(snapshot: JSONObject, restore: (JsonReader) -> Unit) {
        require(snapshot.opt("version") == VERSION)
        val data = requireNotNull(snapshot.opt("gzipBase64") as? String)
        val gzip = GZIPInputStream(Base64.getDecoder().decode(data).inputStream())
        JsonReader(InputStreamReader(gzip, Charsets.UTF_8.newDecoder())).use { reader ->
            reader.beginObject()
            restore(reader)
            reader.endObject()
            // Read the gzip trailer and verify its checksum before the caller commits.
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
    }
}
