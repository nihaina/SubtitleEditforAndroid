package com.subtitleedit.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerAdaptiveVolumeTest {
    private fun summary(lufs: String, peak: String) = """
        [Parsed_ebur128_0 @ abc] Summary:
          Integrated loudness:
            I:         $lufs LUFS
            Threshold: -32.0 LUFS
          True peak:
            Peak:      $peak dBFS
    """.trimIndent()

    @Test fun normalizesBothDirectionsWithHeadroomAndABoostLimit() {
        assertEquals(5.8, PlayerAdaptiveVolume.gainFromSummary(summary("-21.8", "-18.1")), 0.001)
        assertEquals(-7.0, PlayerAdaptiveVolume.gainFromSummary(summary("-9.0", "-0.2")), 0.001)
        assertEquals(1.5, PlayerAdaptiveVolume.gainFromSummary(summary("-24.0", "-2.5")), 0.001)
        assertEquals(12.0, PlayerAdaptiveVolume.gainFromSummary(summary("-46.0", "-37.0")), 0.001)
    }

    @Test fun ignoresSilenceIncompleteReportsAndEarlierSummaries() {
        for (log in listOf("", summary("-70.0", "-inf"), summary("-70.0", "-15.0"),
            summary("NaN", "-10.0"), summary("-20.0", "-inf"), "I: -28.0 LUFS")) {
            assertEquals(0.0, PlayerAdaptiveVolume.gainFromSummary(log), 0.0)
        }
        val log = (summary("-70.0", "-inf") + "\n" + summary("-25.0", "-12.0")).replace("\n", "\r\n")
        assertEquals(9.0, PlayerAdaptiveVolume.gainFromSummary(log), 0.001)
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
