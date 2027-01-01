package com.subtitleedit.online

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object OnlinePcmFormat {
    // Three Web Audio quanta, exactly eight 1 ms USB transfers at 48 kHz.
    const val FRAMES = 384
    const val BYTES = FRAMES * 8

    /** Streaming stereo IEEE float WAV. Both lengths are unknown until pipe EOF. */
    fun wavHeader(rate: Int): ByteArray = ByteBuffer.allocate(44)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(-1).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(3).putShort(2).putInt(rate).putInt(rate * 8)
        .putShort(8).putShort(32).put("data".toByteArray()).putInt(-1)
        .array()
}
