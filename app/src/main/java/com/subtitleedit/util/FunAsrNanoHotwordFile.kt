package com.subtitleedit.util

import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.InputStreamReader
import org.json.JSONArray
import org.json.JSONObject

internal object FunAsrNanoHotwordFile {
    private const val MAX_BYTES = 256 * 1024

    fun write(file: File, words: List<String>) {
        val json = JSONObject().put("hotwords", JSONArray(words)).toString(2)
        file.writeText(json, Charsets.UTF_8)
    }

    /** A bare string array is also accepted for lists written outside the app. */
    fun read(file: File): List<String> {
        require(file.length() <= MAX_BYTES) { "热词文件不能超过 256 KB" }
        val words = linkedSetOf<String>()
        JsonReader(InputStreamReader(file.inputStream(), Charsets.UTF_8.newDecoder())).use { reader ->
            val wrapped = reader.peek() == JsonToken.BEGIN_OBJECT
            if (wrapped) {
                reader.beginObject()
                require(reader.hasNext() && reader.nextName() == "hotwords")
            }
            require(reader.peek() == JsonToken.BEGIN_ARRAY)
            reader.beginArray()
            while (reader.hasNext()) {
                require(reader.peek() == JsonToken.STRING)
                val word = reader.nextString()
                require(FunAsrNanoHotwords.validWord(word.trim(' ')))
                words.add(word.trim())
            }
            reader.endArray()
            if (wrapped) {
                require(!reader.hasNext())
                reader.endObject()
            }
            require(reader.peek() == JsonToken.END_DOCUMENT && words.isNotEmpty())
        }
        return words.toList()
    }
}
