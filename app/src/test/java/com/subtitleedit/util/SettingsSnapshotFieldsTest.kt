package com.subtitleedit.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsSnapshotFieldsTest {
    @Test fun defaultsAreExportedAndAbsentPathsAreOmitted() {
        val fields = SettingsSnapshotFields().apply {
            field("enabled", { true })
            field("threads", { 4 }) { it in 1..8 }
            field<String>("model_path", { null })
        }
        assertEquals(mapOf("enabled" to true, "threads" to 4), fields.export())
        assertNull(fields.rejection("model_path", "/test"))
        assertNull(fields.rejection("threads", 8))
        assertEquals(RestoreSkipReason.VALUE, fields.rejection("threads", 9))
        assertEquals(RestoreSkipReason.TYPE, fields.rejection("threads", 1.0f))
        assertEquals(RestoreSkipReason.TYPE, fields.rejection("enabled", "false"))
        assertEquals(RestoreSkipReason.UNKNOWN, fields.rejection("ai_api_key", "example"))
    }

    @Test fun validatingAnImportDoesNotReadTheDestination() {
        val fields = SettingsSnapshotFields().apply {
            field<Float>("score", { error("Do not read the old preference during restore") })
        }
        assertEquals(RestoreSkipReason.VALUE, fields.rejection("score", Float.NaN))
        assertEquals(RestoreSkipReason.VALUE, fields.rejection("score", Float.POSITIVE_INFINITY))
        assertNull(fields.rejection("score", 1.2f))
    }
}
