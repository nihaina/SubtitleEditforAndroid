package com.subtitleedit.util

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FunAsrNanoSessionsTest {
    @Test fun repeatedSegmentsReuseOnlyRequestedSessionsAndCloseOnce() {
        val opened = mutableListOf<String>()
        val closed = mutableListOf<String>()
        val sessions = FunAsrNanoSessions { name ->
            opened += name
            AutoCloseable { closed += name }
        }
        val encoder = sessions["encoder"]
        repeat(8) {
            assertSame(encoder, sessions["encoder"])
            sessions["decode"]
        }
        assertEquals(listOf("encoder", "decode"), opened)
        assertTrue(closed.isEmpty())
        sessions.close()
        sessions.close()
        assertEquals(opened, closed)
        assertTrue(runCatching { sessions["ctc"] }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun failedSessionCreationDoesNotCacheFailureOrInvalidateEncoder() {
        var attempts = 0
        val closed = mutableListOf<String>()
        FunAsrNanoSessions { name ->
            if (name == "ctc" && attempts++ == 0) error("load failed")
            AutoCloseable { closed += name }
        }.use { sessions ->
            val encoder = sessions["encoder"]
            assertTrue(runCatching { sessions["ctc"] }.isFailure)
            assertSame(encoder, sessions["encoder"])
            assertSame(sessions["ctc"], sessions["ctc"])
        }
        assertEquals(2, attempts)
        assertEquals(listOf("encoder", "ctc"), closed)
    }

    @Test fun cancellationReleasesEveryLoadedSessionEvenWhenOneCloseFails() {
        val closed = mutableListOf<String>()
        val cancellation = CancellationException()
        val error = runCatching {
            FunAsrNanoSessions { name ->
                AutoCloseable {
                    closed += name
                    if (name == "encoder") error("close failed")
                }
            }.use { sessions ->
                sessions["encoder"]
                sessions["prefill"]
                throw cancellation
            }
        }.exceptionOrNull()
        assertSame(cancellation, error)
        assertEquals(listOf("encoder", "prefill"), closed)
        assertEquals("close failed", cancellation.suppressed.single().message)
    }
}
