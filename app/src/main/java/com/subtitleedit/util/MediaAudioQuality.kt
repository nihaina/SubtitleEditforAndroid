package com.subtitleedit.util

import java.util.Locale

internal enum class MediaAudioQuality {
    HQ,
    SQ,
    HI_RES;

    companion object {
        private val losslessCodecs = setOf(
            "flac", "alac", "ape", "tta", "tak", "shorten", "als", "mp4als", "mlp", "truehd", "wmalossless",
            "pcm_bluray", "pcm_dvd"
        )
        private val dsdCodecs = setOf("dsd_lsbf", "dsd_msbf", "dsd_lsbf_planar", "dsd_msbf_planar")
        private val linearPcm = Regex("pcm_(?:[su](?:8|16|24|32|64)|f(?:16|24|32|64))(?:le|be)?(?:_planar)?")

        fun fromStream(codec: String?, bitrate: Long?, sampleRate: Int?, bitDepth: Int?): MediaAudioQuality? {
            val name = codec?.lowercase(Locale.ROOT) ?: return null
            if (name in dsdCodecs) return HI_RES
            if (name in losslessCodecs || name == "pcm" || linearPcm.matches(name)) {
                return if ((sampleRate ?: 0) >= 96_000 && (bitDepth ?: 0) >= 24) HI_RES else SQ
            }
            val hqMinimum = when (name) {
                "mp3", "aac", "vorbis" -> 256_000L
                "opus" -> 160_000L
                else -> return null
            }
            return HQ.takeIf { bitrate != null && bitrate >= hqMinimum }
        }
    }
}
