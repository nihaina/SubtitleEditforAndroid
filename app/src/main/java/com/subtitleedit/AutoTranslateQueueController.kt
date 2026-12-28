package com.subtitleedit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class AutoTranslateRunConfiguration(
    val translation: PersistedTranslationConfig?,
    val batchSize: Int?,
    val punctuationProvider: String?,
    val punctuationEnabled: Boolean,
    val translationEnabled: Boolean,
    val overwriteOutput: Boolean
)

/** Single owner of durable queue mutations and the jobs actually processing each file. */
internal class AutoTranslateQueueController(
    read: () -> AutoTranslateQueueSnapshot?,
    private val write: (AutoTranslateQueueSnapshot) -> Unit
) {
    private val lock = Any()
    private val workerMutex = Mutex()
    @Volatile private var state = read() ?: AutoTranslateQueueSnapshot(false, true, emptyList())
    private var workerActive = false
    private val executions = mutableMapOf<String, Execution>()
    private val queueChanged = Channel<Unit>(Channel.CONFLATED)

    enum class StopReason { PAUSED, REMOVED }

    class Execution internal constructor(
        val initial: AutoTranslateFileSnapshot,
        internal val job: Job,
        internal val onStop: (StopReason) -> Unit
    ) {
        @Volatile internal var stopReason: StopReason? = null
    }

    fun snapshot(): AutoTranslateQueueSnapshot = state

    fun add(file: AutoTranslateFileSnapshot): Boolean = addAll(listOf(file))

    fun addAll(candidates: List<AutoTranslateFileSnapshot>): Boolean = synchronized(lock) {
        if (candidates.isEmpty()) return false
        val uris = state.files.mapTo(hashSetOf()) { it.uri }
        val sessionIds = state.files.mapTo(hashSetOf()) { it.sessionId }
        val additions = buildList {
            for (file in candidates) {
                if (file.uri in uris || file.sessionId in sessionIds) continue
                uris.add(file.uri)
                sessionIds.add(file.sessionId)
                add(file)
            }
        }
        if (additions.isEmpty()) return false
        commit(state.copy(files = state.files + additions))
        true
    }

    fun setOptions(punctuationEnabled: Boolean? = null, translationEnabled: Boolean? = null) =
        synchronized(lock) {
            commit(state.copy(
                punctuationPredictionEnabled = punctuationEnabled ?: state.punctuationPredictionEnabled,
                translationEnabled = translationEnabled ?: state.translationEnabled
            ))
        }

    /** Changes run configuration, never the progress held by the authoritative queue. */
    fun prepare(sessionIds: Set<String>, configuration: AutoTranslateRunConfiguration): Boolean =
        synchronized(lock) {
            var prepared = false
            val files = state.files.map { file ->
                if (file.sessionId !in sessionIds || file.sessionId in executions || file.queuedForRun ||
                    file.status == "COMPLETED" || file.status == "RUNNING") return@map file
                prepared = true
                val resuming = file.status == "PAUSED"
                file.copy(
                    queuedForRun = true,
                    processingStage = if (resuming) file.processingStage else "READING",
                    message = if (resuming) file.message else "",
                    translationConfig = if (resuming) file.translationConfig else configuration.translation,
                    translationBatchSize = if (resuming) file.translationBatchSize else configuration.batchSize,
                    punctuationProvider = if (resuming) file.punctuationProvider else configuration.punctuationProvider,
                    punctuationEnabled = if (resuming) file.punctuationEnabled else configuration.punctuationEnabled,
                    translationEnabled = if (resuming) file.translationEnabled else configuration.translationEnabled,
                    overwriteOutput = if (resuming) file.overwriteOutput else configuration.overwriteOutput
                )
            }
            if (prepared) {
                commit(state.withFiles(files).copy(legacyScheduling = false))
                queueChanged.trySend(Unit)
            }
            prepared
        }

    fun clearPending(sessionIds: Set<String>) = synchronized(lock) {
        val files = state.files.map { file ->
            if (file.queuedForRun && file.sessionId in sessionIds) file.copy(queuedForRun = false) else file
        }
        commit(state.withFiles(files))
    }

    fun pause(sessionId: String) = stop(setOf(sessionId), StopReason.PAUSED)

    fun pauseAll() = stop(null, StopReason.PAUSED)

    fun remove(sessionId: String) = stop(setOf(sessionId), StopReason.REMOVED)

    private fun stop(sessionIds: Set<String>?, reason: StopReason) {
        val active = synchronized(lock) {
            val ids = sessionIds ?: state.files.filter { it.queuedForRun || it.status == "RUNNING" }
                .mapTo(mutableSetOf()) { it.sessionId }
            val files = if (reason == StopReason.REMOVED) {
                state.files.filterNot { it.sessionId in ids }
            } else {
                state.files.map { file ->
                    if (file.sessionId !in ids || (!file.queuedForRun && file.status != "RUNNING")) file else file.copy(
                        status = if (sessionIds != null || file.status == "RUNNING") "PAUSED" else file.status,
                        queuedForRun = false
                    )
                }
            }
            commit(state.withFiles(files))
            ids.mapNotNull { executions[it] }.onEach { it.stopReason = reason }
        }
        active.forEach { execution ->
            // Cancel the real API/native request before cancellation unwinds its awaiting coroutine.
            try {
                execution.onStop(reason)
            } finally {
                execution.job.cancel(CancellationException("字幕任务已${if (reason == StopReason.REMOVED) "移除" else "暂停"}"))
            }
        }
    }

    suspend fun runPendingFiles(
        concurrency: Int,
        legacyTarget: String? = null,
        usesLocalModel: (AutoTranslateFileSnapshot) -> Boolean = { false },
        run: suspend (sessionId: String) -> Unit
    ) = withWorker {
        prepareLegacyWork(legacyTarget)
        try {
            coroutineScope {
                val capacity = if (concurrency == 0) Int.MAX_VALUE else concurrency
                val active = mutableMapOf<String, Job>()
                var localOwner: String? = null
                while (true) {
                    currentCoroutineContext().ensureActive()
                    active.values.removeAll { it.isCompleted }
                    // Reserve the local slot for the entire file, including both stages and output.
                    if (localOwner !in active) localOwner = null
                    for (file in snapshot().files) {
                        if (active.size >= capacity) break
                        val id = file.sessionId
                        if (id in active || (!file.queuedForRun && file.status != "RUNNING")) continue
                        if (usesLocalModel(file)) {
                            if (localOwner != null) break
                            localOwner = id
                        }
                        active[id] = launch(start = CoroutineStart.UNDISPATCHED) { run(id) }.also { job ->
                            job.invokeOnCompletion { queueChanged.trySend(Unit) }
                        }
                    }
                    if (active.isEmpty()) break
                    queueChanged.receive()
                }
            }
        } catch (error: Exception) {
            pauseAll()
            throw error
        }
    }

    private fun prepareLegacyWork(target: String?) = synchronized(lock) {
        if (state.legacyScheduling) {
            val files = state.files.map { file ->
                val queued = if (target != null) {
                    file.sessionId == target && (file.status == "RUNNING" || file.status == "PAUSED")
                } else state.workRunning && (file.status == "WAITING" || file.status == "RUNNING")
                if (queued) file.copy(queuedForRun = true) else file
            }
            commit(state.withFiles(files).copy(legacyScheduling = false))
        }
    }

    suspend fun <T> withWorker(block: suspend () -> T): T = workerMutex.withLock {
        synchronized(lock) { workerActive = true }
        try {
            block()
        } finally {
            synchronized(lock) {
                workerActive = false
                val stopped = state.withFiles(state.files)
                if (stopped.workRunning != state.workRunning) commit(stopped)
            }
        }
    }

    /** A removed child is cancelled independently so later queued files can still run. */
    suspend fun runFile(
        sessionId: String,
        requirePrepared: Boolean = false,
        onStop: (StopReason) -> Unit,
        block: suspend (Execution) -> Unit
    ): Boolean = supervisorScope {
        var execution: Execution? = null
        val task = async(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().ensureActive()
            val job = currentCoroutineContext().job
            val owned = synchronized(lock) {
                val initial = state.files.firstOrNull { it.sessionId == sessionId } ?: return@async
                if (!initial.queuedForRun && initial.status != "RUNNING" &&
                    (requirePrepared || initial.status != "WAITING")) return@async
                if (sessionId in executions) return@async
                val files = state.files.map {
                    if (it === initial) it.copy(status = "RUNNING", queuedForRun = false) else it
                }
                state = state.withFiles(files)
                Execution(initial, job, onStop).also { executions[sessionId] = it }
            }
            execution = owned
            try {
                block(owned)
            } catch (error: CancellationException) {
                synchronized(lock) {
                    if (state.files.any { it.sessionId == sessionId && it.status != "PAUSED" }) {
                        val files = state.files.map {
                            if (it.sessionId == sessionId) it.copy(status = "PAUSED") else it
                        }
                        commit(state.withFiles(files))
                    }
                }
                throw error
            } catch (error: Exception) {
                synchronized(lock) {
                    commit(state.withFiles(state.files.map {
                        if (it.sessionId == sessionId) it.copy(status = "STOPPED", message = error.message.orEmpty()) else it
                    }))
                }
            } finally {
                synchronized(lock) { executions.remove(sessionId) }
            }
        }
        try {
            task.await()
            execution != null
        } catch (error: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (execution?.stopReason != StopReason.REMOVED) throw error
            false
        }
    }

    fun progress(execution: Execution, file: AutoTranslateFileSnapshot): Unit = synchronized(lock) {
        val id = execution.initial.sessionId
        if (executions[id] !== execution || state.files.none { it.sessionId == id }) return
        require(file.sessionId == id)
        val updated = if (execution.stopReason == StopReason.PAUSED) file.copy(status = "PAUSED") else file
        val files = if (updated.status == "COMPLETED") state.files.filterNot { it.sessionId == id }
            else state.files.map { if (it.sessionId == id) updated else it }
        commit(state.withFiles(files))
    }

    fun liveProgress(execution: Execution, processedLines: Int, totalLines: Int, message: String): Unit = synchronized(lock) {
        val id = execution.initial.sessionId
        if (executions[id] !== execution || execution.stopReason != null) return
        state = state.copy(files = state.files.map {
            if (it.sessionId == id) it.copy(processedLines = processedLines, totalLines = totalLines, message = message) else it
        })
    }

    /** Serialize output naming and commit completion before another action can stop the file. */
    fun writeOutputAndComplete(execution: Execution, writeResult: () -> Unit) = synchronized(lock) {
        val id = execution.initial.sessionId
        if (executions[id] !== execution || execution.stopReason != null || !execution.job.isActive ||
            state.files.none { it.sessionId == id }) {
            throw CancellationException("字幕任务已停止")
        }
        writeResult()
        commit(state.withFiles(state.files.filterNot { it.sessionId == id }))
    }

    private fun commit(snapshot: AutoTranslateQueueSnapshot) {
        write(snapshot)
        state = snapshot
    }

    private fun AutoTranslateQueueSnapshot.withFiles(files: List<AutoTranslateFileSnapshot>) =
        copy(files = files, workRunning = workerActive || files.any { it.queuedForRun || it.status == "RUNNING" })
}
