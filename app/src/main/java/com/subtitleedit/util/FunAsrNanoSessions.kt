package com.subtitleedit.util

import java.io.Closeable

/** One sequential recognition task owns the sessions. Audio, outputs and KV caches stay per segment. */
internal class FunAsrNanoSessions<T : AutoCloseable>(
    private val open: (String) -> T,
) : Closeable {
    private val loaded = mutableMapOf<String, T>()
    private var closed = false

    operator fun get(name: String): T {
        check(!closed) { "Fun-ASR-Nano sessions are closed" }
        return loaded.getOrPut(name) { open(name) }
    }

    override fun close() {
        if (closed) return
        closed = true
        var failure: Exception? = null
        for (session in loaded.values) {
            try {
                session.close()
            } catch (error: Exception) {
                if (failure == null) failure = error else failure.addSuppressed(error)
            }
        }
        loaded.clear()
        failure?.let { throw it }
    }
}
