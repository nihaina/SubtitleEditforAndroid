package com.subtitleedit.util.settings

internal enum class WaveformCollision { LIMIT, ALLOW, TRIM }

internal enum class WaveformTapAction(
    val pause: Boolean = false, val center: Boolean = false, val select: Boolean = false
) {
    SEEK,
    PAUSE(pause = true),
    CENTER(center = true),
    PAUSE_CENTER(pause = true, center = true),
    PAUSE_SELECT(pause = true, select = true),
    PAUSE_SELECT_CENTER(pause = true, select = true, center = true)
}

internal enum class ExtractAudioFormat(val label: String, val extension: String, val codec: String) {
    WAV("WAV", "wav", "pcm_s16le"),
    MP3("MP3", "mp3", "libmp3lame"),
    M4A("M4A（AAC）", "m4a", "aac"),
    FLAC("FLAC", "flac", "flac");

    val hasBitrate get() = this == MP3 || this == M4A
}

internal data class WaveformSettings(
    val autoGenerate: Boolean = true,
    val collision: WaveformCollision = WaveformCollision.LIMIT,
    val tapAction: WaveformTapAction = WaveformTapAction.SEEK,
    val fontSizePx: Int = 28,
    val audioFormat: ExtractAudioFormat = ExtractAudioFormat.WAV,
    val sampleRate: Int = 0,
    val bitrateKbps: Int = 192,
    val seekOnDrag: Boolean = true,
    val showGrid: Boolean = false
) {
    init {
        require(fontSizePx in FONT_SIZES && sampleRate in SAMPLE_RATES && bitrateKbps in BITRATES)
    }

    fun sameExtraction(other: WaveformSettings) = audioFormat == other.audioFormat &&
        sampleRate == other.sampleRate && (!audioFormat.hasBitrate || bitrateKbps == other.bitrateKbps)

    companion object {
        val FONT_SIZES = 8..96
        val SAMPLE_RATES = listOf(0, 48000, 44100, 32000, 16000)
        val BITRATES = listOf(96, 128, 192, 256, 320)
    }
}
