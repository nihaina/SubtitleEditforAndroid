package com.subtitleedit.util

import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Serializes scans and event batches so cancelling a screen request cannot lose file changes. */
internal class DirectorySnapshotLoader(
    scope: CoroutineScope,
    private val cache: BrowserDirectoryCache,
    private val onLoaded: (BrowserDirectorySnapshot, Boolean) -> Unit,
    private val worker: CoroutineDispatcher = Dispatchers.IO
) {
    private sealed interface Request {
        data class Load(val directory: File, var restoreScrollPosition: Boolean, val generation: Long,
            val attributeGeneration: Long,
            val prefetch: (suspend (BrowserDirectorySnapshot) -> Unit)?) : Request {
            @Volatile var ready: BrowserDirectorySnapshot? = null
        }
        data class Change(val changes: DirectoryChanges, val generation: Long) : Request
    }

    private val requests = Channel<Request>(Channel.UNLIMITED)
    private val pendingLoads = mutableMapOf<String, Request.Load>()
    private var generation = 0L

    init {
        scope.launch {
            for (request in requests) {
                when (request) {
                    is Request.Load -> {
                        if (request.generation != generation) {
                            if (pendingLoads[request.directory.absolutePath] === request) {
                                pendingLoads.remove(request.directory.absolutePath)
                            }
                            continue
                        }
                        withContext(worker) {
                            request.ready = scan(request.directory) {
                                val loaded = cache.load(request.directory, retryFailedListing = true)
                                if (loaded.listingSucceeded) request.prefetch?.invoke(loaded)
                                loaded
                            }
                        }
                        deliver(request)
                    }
                    is Request.Change -> {
                        if (request.generation != generation) continue
                        val changes = request.changes
                        val snapshot = withContext(worker) {
                            val directory = File(changes.directoryPath)
                            scan(directory) {
                                cache.update(directory, changes.changedNames,
                                    changes.countChangedDirectories, changes.fullRefresh)
                            }
                        }
                        if (request.generation == generation) onLoaded(snapshot, false)
                    }
                }
            }
        }.invokeOnCompletion { requests.close() }
    }

    // Keep the serialized worker alive for the next navigation after a failed request.
    private inline fun scan(directory: File, block: () -> BrowserDirectorySnapshot): BrowserDirectorySnapshot =
        directoryReadOrNull(block) ?: BrowserDirectorySnapshot(directory, emptyList(), listingSucceeded = false)

    // The first traversal can run before a completed load's main-thread continuation.
    // Both paths consume the same result once, without waiting for the worker.
    fun deliverIfReady(directory: File) {
        pendingLoads[directory.absolutePath]?.let(::deliver)
    }

    private fun deliver(request: Request.Load) {
        val snapshot = request.ready ?: return
        request.ready = null
        val path = request.directory.absolutePath
        if (pendingLoads[path] === request) pendingLoads.remove(path)
        if (request.generation == generation) onLoaded(snapshot, request.restoreScrollPosition)
    }

    // Requests originate on the UI thread; cache IO is confined to the serial worker above.
    fun load(
        directory: File,
        restoreScrollPosition: Boolean = false,
        prefetch: (suspend (BrowserDirectorySnapshot) -> Unit)? = null
    ) {
        val path = directory.absolutePath
        val attributeGeneration = cache.attributes.generation
        pendingLoads[path]?.takeIf { it.generation == generation &&
            it.attributeGeneration == attributeGeneration }?.let {
            it.restoreScrollPosition = it.restoreScrollPosition || restoreScrollPosition
            return
        }
        val request = Request.Load(directory, restoreScrollPosition, generation, attributeGeneration, prefetch)
        pendingLoads[path] = request
        requests.trySend(request)
    }

    fun update(changes: DirectoryChanges) {
        requests.trySend(Request.Change(changes, generation))
    }

    fun invalidate(path: String) {
        // This only marks the cache dirty. It must survive Activity-scope cancellation.
        generation++
        cache.invalidate(path)
    }
}
