package com.subtitleedit

import kotlinx.coroutines.sync.Mutex

internal enum class SaveContinuation {
    NONE,
    FINISH
}

internal class EditorSaveCoordinator {
    // A manual save can arrive during an automatic write, even across activity recreation.
    val writes = Mutex()

    var pending: SaveContinuation = SaveContinuation.NONE
        private set

    var awaitingDestination = false
        private set

    fun begin(continuation: SaveContinuation, chooseDestination: Boolean = false) {
        pending = continuation
        awaitingDestination = chooseDestination
    }

    /** Only the document which launched the picker may consume its result. */
    fun consumeDestination(): Boolean {
        if (!awaitingDestination) return false
        awaitingDestination = false
        return true
    }

    fun cancel() {
        awaitingDestination = false
        pending = SaveContinuation.NONE
    }

    fun complete(success: Boolean): SaveContinuation {
        val continuation = pending
        cancel()
        return if (success) continuation else SaveContinuation.NONE
    }
}
