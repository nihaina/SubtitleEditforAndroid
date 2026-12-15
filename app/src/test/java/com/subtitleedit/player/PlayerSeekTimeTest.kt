package com.subtitleedit.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerSeekTimeTest {
    @Test fun acceptsWholeSecondsAndOptionalHours() {
        assertEquals(1_024_000L, seekTimeMs("", "17", "4"))
        assertEquals(0L, seekTimeMs("", "", "00"))
        assertEquals(3_600_000L, seekTimeMs("01", "", ""))
        assertEquals(450_059_000L, seekTimeMs("125", "00", "59"))
    }

    @Test fun rejectsMissingInvalidOrOverflowingTime() {
        assertNull(seekTimeMs("", "", ""))
        assertNull(seekTimeMs("", "60", "00"))
        assertNull(seekTimeMs("1", "20", "60"))
        assertNull(seekTimeMs("-1", "00", "00"))
        assertNull(seekTimeMs("1", "xx", "00"))
        assertNull(seekTimeMs(Long.MAX_VALUE.toString(), "00", "00"))
    }
}
