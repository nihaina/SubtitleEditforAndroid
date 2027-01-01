package com.subtitleedit.online

import org.json.JSONObject

/** Only transport state crosses the message port. No source URL, credentials or artwork URI. */
internal data class OnlineMedia(
    val id: Long,
    val title: String,
    val artist: String,
    val playing: Boolean,
    val ended: Boolean,
    val video: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
) {
    companion object {
        const val PREFIX = "media:"
        private const val MAX_MILLIS = 365L * 24 * 60 * 60 * 1000
        fun parse(text: String): OnlineMedia? {
            if (text.length > 3000 || !text.startsWith(PREFIX)) return null
            return runCatching {
                val json = JSONObject(text.substring(PREFIX.length))
                val duration = json.optLong("duration").coerceIn(0L, MAX_MILLIS)
                val ended = json.optBoolean("ended")
                fun clean(key: String) = json.optString(key).take(180).filterNot { it.isISOControl() }.trim()
                OnlineMedia(
                    id = json.getLong("id"),
                    title = clean("title"), artist = clean("artist"),
                    playing = json.getBoolean("playing") && !ended,
                    ended = ended, video = json.optBoolean("video"),
                    positionMs = json.optLong("pos").coerceIn(0L, if (duration > 0) duration else MAX_MILLIS),
                    durationMs = duration,
                    speed = json.optDouble("speed", 1.0).toFloat().takeIf { it.isFinite() && it in 0.25f..4f } ?: 1f,
                )
            }.getOrNull()
        }
    }
}
