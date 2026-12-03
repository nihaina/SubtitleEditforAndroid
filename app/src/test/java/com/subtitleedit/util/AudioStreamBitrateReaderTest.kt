package com.subtitleedit.util

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioStreamBitrateReaderTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun measuresOnlyTheSelectedPacketsAndCleansUpOutput() {
        val result = AudioStreamBitrateReader.read("/proc/self/fd/24", folder.root, 2L, null) { args ->
            val index = args.indexOf("-select_streams")
            assertTrue(index >= 0)
            assertEquals("2", args[index + 1])
            assertEquals("quiet", args[args.indexOf("-v") + 1])
            val output = File(args[args.indexOf("-o") + 1])
            output.writeText(
                "packet|duration_time=0.250000|size=2000\n" +
                    "packet|size=4000|duration_time=0.250000\n"
            )
            true
        }

        assertEquals(96_000L, result)
        assertTrue(folder.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun requiresATrustworthyDurationWhenPacketDurationsAreMissing() {
        val packets = "packet|duration_time=0.25|size=1000\npacket|duration_time=N/A|size=3000"
        assertNull(AudioStreamBitrateReader.averageBitsPerSecond(packets.lineSequence(), null))
        assertEquals(64_000L, AudioStreamBitrateReader.averageBitsPerSecond(packets.lineSequence(), 0.5))
    }

    @Test fun discardsIncompleteProbes() {
        assertNull(AudioStreamBitrateReader.read("/proc/self/fd/24", folder.root, 0L, 1.0) { args ->
            File(args[args.indexOf("-o") + 1]).writeText("packet|duration_time=0.5|size=1000")
            false
        })
        assertTrue(folder.root.listFiles().orEmpty().isEmpty())
        assertNull(AudioStreamBitrateReader.averageBitsPerSecond(
            sequenceOf("packet|duration_time=0.5|size=1000", "packet|duration_time=0.5"), 1.0
        ))
    }
}
