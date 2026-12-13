package com.subtitleedit.util

import android.os.Build
import android.os.FileObserver
import java.io.Closeable
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Android's FileObserver has a process-wide observer thread. Two watches of the same
 * directory can share a kernel descriptor, so closing one can silence the other.
 */
internal object DirectoryFileEvents {
    private const val EVENTS = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or
        FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE or FileObserver.ATTRIB or
        FileObserver.DELETE_SELF or FileObserver.MOVE_SELF or FileObserver.MODIFY

    private val watches = mutableMapOf<String, Watch>()

    private class Watch(private val directory: File) {
        val listeners = CopyOnWriteArrayList<(Int, String?) -> Unit>()

        @Suppress("DEPRECATION")
        val observer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(directory, EVENTS) {
                override fun onEvent(event: Int, path: String?) = dispatch(event, path)
            }
        } else {
            object : FileObserver(directory.absolutePath, EVENTS) {
                override fun onEvent(event: Int, path: String?) = dispatch(event, path)
            }
        }

        private fun dispatch(event: Int, name: String?) {
            // The same path can already refer to a new directory before clients drain their queues.
            if (event and (FileObserver.DELETE_SELF or FileObserver.MOVE_SELF) != 0) {
                retire(directory.absolutePath, this)
            }
            for (listener in listeners) listener(event, name)
        }
    }

    @Synchronized
    private fun retire(path: String, watch: Watch) {
        if (watches[path] !== watch) return
        watches.remove(path)
        directoryReadOrNull { watch.observer.stopWatching() }
    }

    @Synchronized
    fun subscribe(directory: File, listener: (Int, String?) -> Unit): Closeable {
        val path = directory.absolutePath
        val watch = watches[path]?.also { it.listeners.add(listener) } ?: directoryReadOrNull {
            Watch(directory).also {
                it.listeners.add(listener)
                it.observer.startWatching()
                watches[path] = it
            }
        } ?: return Closeable {}
        return Closeable {
            synchronized(this) {
                if (watch.listeners.remove(listener) && watch.listeners.isEmpty()) retire(path, watch)
            }
        }
    }
}
