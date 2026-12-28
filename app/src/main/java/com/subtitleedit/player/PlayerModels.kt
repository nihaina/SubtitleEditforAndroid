package com.subtitleedit.player

import java.io.File
import java.util.UUID

/** One playable media entry of the player queue. */
internal data class PlayerTrack(
    val path: String,
    val name: String,
    val isVideo: Boolean,
    // Identity belongs to this occurrence in the temporary queue, not the underlying file.
    val queueEntryId: String = UUID.randomUUID().toString()
) {
    val file: File get() = File(path)
    val stem: String get() = file.nameWithoutExtension

    fun newQueueEntry(): PlayerTrack = copy(queueEntryId = UUID.randomUUID().toString())
}

internal enum class PlayerPlayMode {
    SEQUENCE, REPEAT_ONE, REPEAT_ALL, SHUFFLE;

    // Advanced rules own end actions, leaving this control to choose traversal order.
    fun asSimpleMode(): PlayerPlayMode = if (this == SHUFFLE) SHUFFLE else REPEAT_ALL

    companion object {
        val simpleModes = listOf(REPEAT_ALL, SHUFFLE)
    }
}

internal enum class PlayerSubtitleAlignment { LEFT, CENTER, RIGHT }

internal data class PlayerBookmark(
    val positionMs: Long,
    val createdAtMs: Long,
    val label: String = ""
)

internal enum class PlayerSubtitleKind { NONE, INTERNAL, EXTERNAL }

internal data class PlayerSubtitleOption(
    val id: String,
    val label: String,
    val kind: PlayerSubtitleKind,
    val mpvTrackId: Int = -1,
    val path: String = "",
    val embeddedLines: List<PlayerLyricLine> = emptyList(),
    // The FFmpeg stream index of an internal text track, independent of mpv's sid.
    val textStreamIndex: Int? = null
)

/** Immutable display data, independent of the editor's mutable subtitle entries. */
internal data class PlayerLyricLine(val startMs: Long, val endMs: Long, val text: String)

/** Active native subtitle bounds on the playback-position clock. */
internal data class PlayerSubtitleCueTiming(val startMs: Long, val endMs: Long) {
    operator fun contains(positionMs: Long): Boolean = positionMs >= startMs && positionMs < endMs
}

internal data class PlayerEqualizerState(
    val enabled: Boolean = false,
    val gains: List<Float> = PlayerEqualizer.FLAT
)

/** A deadline on the monotonic clock, independent of playback speed and pauses. */
internal data class PlayerSleepTimer(
    val mode: Mode = Mode.OFF,
    val endsAtElapsedMs: Long = 0L,
    val durationMinutes: Int = 0
) {
    enum class Mode { OFF, COUNTDOWN }

    val active: Boolean get() = mode != Mode.OFF
}

/** Live mirror of the libmpv playback state published by [PlayerEngine]. */
internal data class PlayerEngineState(
    val loadId: Long = 0L,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playing: Boolean = false,
    val usbStalled: Boolean = false,
    val usbHardwareVolume: Int? = null,
    val ready: Boolean = false,
    val ended: Boolean = false,
    val loudness: Float = 0f,
    val loudnessSampleId: Long = 0L,
    val error: String? = null,
    val subtitleText: String = "",
    val subtitleCueTiming: PlayerSubtitleCueTiming? = null,
    val subtitleTracks: List<PlayerSubtitleOption> = emptyList(),
    val selectedSubtitleId: String = ""
)

/** mm:ss or h:mm:ss rendering shared by the seek bar, playlist and bookmarks. */
internal fun formatPlaybackTime(timeMs: Long): String {
    val totalSeconds = (timeMs.coerceAtLeast(0L) + 500L) / 1000L
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
}
