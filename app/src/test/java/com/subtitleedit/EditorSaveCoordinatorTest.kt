package com.subtitleedit

import org.junit.Assert.assertEquals
import org.junit.Test

class EditorSaveCoordinatorTest {
    @Test
    fun successfulSaveReturnsPendingContinuationOnce() {
        val coordinator = EditorSaveCoordinator()
        coordinator.begin(SaveContinuation.FINISH)

        assertEquals(SaveContinuation.FINISH, coordinator.complete(success = true))
        assertEquals(SaveContinuation.NONE, coordinator.complete(success = true))
    }

    @Test
    fun failedSaveClearsContinuationWithoutExecutingIt() {
        val coordinator = EditorSaveCoordinator()
        coordinator.begin(SaveContinuation.FINISH)

        assertEquals(SaveContinuation.NONE, coordinator.complete(success = false))
        assertEquals(SaveContinuation.NONE, coordinator.pending)
    }

    @Test
    fun pickerCallbackCanOnlyBeAcceptedOnceForTheCurrentSave() {
        val coordinator = EditorSaveCoordinator()
        coordinator.begin(SaveContinuation.FINISH, chooseDestination = true)
        assertEquals(true, coordinator.consumeDestination())
        assertEquals(false, coordinator.consumeDestination())
        assertEquals(SaveContinuation.FINISH, coordinator.complete(success = true))
        coordinator.begin(SaveContinuation.NONE, chooseDestination = true)
        coordinator.cancel()
        assertEquals(false, coordinator.consumeDestination())
        coordinator.begin(SaveContinuation.NONE)
        assertEquals(false, coordinator.consumeDestination())
    }

    @Test
    fun cancelledDocumentCreationClearsContinuation() {
        val coordinator = EditorSaveCoordinator()
        coordinator.begin(SaveContinuation.FINISH)

        coordinator.cancel()

        assertEquals(SaveContinuation.NONE, coordinator.pending)
    }
}
