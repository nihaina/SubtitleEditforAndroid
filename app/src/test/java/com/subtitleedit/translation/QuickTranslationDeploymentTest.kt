package com.subtitleedit.translation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickTranslationDeploymentTest {
    @Test fun noUnloadForUnstartedSessionsAndIdleIsThreeMinutes() = runBlocking {
        assertEquals(180_000L, QuickTranslationDeployment.IDLE_MILLIS)
        var count = 0
        val lease = QuickTranslationDeployment(this, 1) { count++ }
        lease.session()
        lease.release()
        yield()
        assertEquals(0, count)
    }

    @Test fun activeRequestCancelsOldTimerAndRestartsIdleAfterCompletion() = runBlocking {
        val unloaded = CompletableDeferred<Unit>()
        val lease = QuickTranslationDeployment(this, 30) { unloaded.complete(Unit) }
        val id = lease.session()
        lease.run(id) { "first" }
        lease.run(id) {
            delay(70)
            assertFalse(unloaded.isCompleted)
        }
        assertFalse(unloaded.isCompleted)
        withTimeout(1000) { unloaded.await() }
        Unit
    }

    @Test fun interruptCancelsOnlyActiveTurnAndInvalidatesQueuedAndLaterChunks() = runBlocking {
        var count = 0
        val lease = QuickTranslationDeployment(this) { count++ }
        val old = lease.session()
        val started = CompletableDeferred<Unit>()
        val first = async {
            runCatching { lease.run(old) { started.complete(Unit); awaitCancellation() } }.exceptionOrNull()
        }
        started.await()
        val waiting = async { runCatching { lease.run(old) { error("stale turn") } }.exceptionOrNull() }
        yield()
        lease.release()
        val stale = runCatching { lease.run(old) { error("stale chunk") } }.exceptionOrNull()
        for (error in listOf(first.await(), waiting.await(), stale)) {
            assertEquals(PageTranslationIssue.INTERRUPTED, (error as TranslationServiceException).issue)
        }
        yield()
        assertEquals(1, count)
        assertEquals("new", lease.run(lease.session()) { "new" })
        lease.release()
        yield()
        assertEquals(2, count)
    }

    @Test fun screenCancellationPropagatesAndTemporaryModelCanStillExpire() = runBlocking {
        val unloaded = CompletableDeferred<Unit>()
        val lease = QuickTranslationDeployment(this, 1) { unloaded.complete(Unit) }
        val started = CompletableDeferred<Unit>()
        val page = launch {
            lease.run(lease.session()) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        page.cancelAndJoin()
        assertTrue(page.isCancelled)
        withTimeout(1000) { unloaded.await() }
        Unit
    }

    @Test fun releaseCannotUnloadANewerTranslation() = runBlocking {
        var count = 0
        val lease = QuickTranslationDeployment(this) { count++ }
        lease.run(lease.session()) { "old" }
        lease.release()
        lease.run(lease.session()) { "new" }
        yield()
        assertEquals(0, count)
        lease.release()
        yield()
        assertEquals(1, count)
    }
}
