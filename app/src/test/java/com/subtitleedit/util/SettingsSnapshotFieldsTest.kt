package com.subtitleedit.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSnapshotFieldsTest {
    @Test fun defaultsAreExportedAndAbsentPathsAreOmitted() {
        val fields = SettingsSnapshotFields().apply {
            field("enabled", { true })
            field("threads", { 4 }) { it in 1..8 }
            field<String>("model_path", { null })
        }
        assertEquals(mapOf("enabled" to true, "threads" to 4), fields.export())
        assertTrue(fields.accepts("model_path", "/test"))
        assertTrue(fields.accepts("threads", 8))
        assertFalse(fields.accepts("threads", 9))
        assertFalse(fields.accepts("threads", 1.0f))
        assertFalse(fields.accepts("enabled", "false"))
        assertFalse(fields.accepts("ai_api_key", "example"))
    }

    @Test fun validatingAnImportDoesNotReadTheDestination() {
        val fields = SettingsSnapshotFields().apply {
            field<Float>("score", { error("Do not read the old preference during restore") })
        }
        assertFalse(fields.accepts("score", Float.NaN))
        assertFalse(fields.accepts("score", Float.POSITIVE_INFINITY))
        assertTrue(fields.accepts("score", 1.2f))
    }
}
