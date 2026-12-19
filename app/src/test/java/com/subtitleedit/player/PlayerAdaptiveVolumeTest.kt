package com.subtitleedit.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerAdaptiveVolumeTest {
    private fun frame(lufs: String, peak: String) = """
        frame:10    pts:44100   pts_time:1
        lavfi.r128.I=$lufs
        lavfi.r128.true_peaks_ch0=0.001
        lavfi.r128.true_peak=$peak
    """.trimIndent()

    @Test fun normalizesBothDirectionsWithHeadroomAndABoostLimit() {
        assertEquals(5.8, PlayerAdaptiveVolume.gainFromMetadata(frame("-21.8", "0.125")), 0.001)
        assertEquals(-7.0, PlayerAdaptiveVolume.gainFromMetadata(frame("-9.0", "0.980")), 0.001)
        assertEquals(1.5, PlayerAdaptiveVolume.gainFromMetadata(frame("-24.0", "0.750")), 0.01)
        assertEquals(12.0, PlayerAdaptiveVolume.gainFromMetadata(frame("-46.0", "0.014")), 0.001)
    }

    @Test fun usesOnlyTheFinalFrameAndIgnoresSilenceAndInvalidMeasurements() {
        for (metadata in listOf("", frame("-70.0", "0"), frame("-70.0", "0.125"),
            frame("NaN", "0.3"), frame("-20.0", "0"), frame("-20.0", "Infinity"),
            frame("-23.0", "0.08") + "\nframe:11\nlavfi.r128.I=-24.0")) {
            assertEquals(0.0, PlayerAdaptiveVolume.gainFromMetadata(metadata), 0.0)
        }
        val data = (frame("-70.0", "0") + "\n" + frame("-25.0", "0.251")).replace("\n", "\r\n")
        assertEquals(9.0, PlayerAdaptiveVolume.gainFromMetadata(data), 0.001)
    }

    @Test fun gainDoesNotDependOnWaveformOrEqualizer() {
        val eq = "lavfi=[firequalizer]"
        val gain = PlayerLoudness.audioFilters("", false, -3.5)
        assertTrue(gain.contains("volume=-3.5dB"))
        assertEquals("$gain,$eq", PlayerLoudness.audioFilters(eq, false, -3.5))
        assertEquals("$gain," + PlayerLoudness.audioFilters(eq, true), PlayerLoudness.audioFilters(eq, true, -3.5))
        assertEquals(eq, PlayerLoudness.audioFilters(eq, false, 0.0))
    }
}
