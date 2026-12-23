package com.subtitleedit.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.subtitleedit.EditorWaveformDragEvent
import com.subtitleedit.audio.FfmpegWaveformChunkLoader
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.repository.MediaRepository
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.view.WaveformTimelineView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

internal class EditorWaveformController(
    private val context: Context,
    private val timeline: WaveformTimelineView,
    private val scope: CoroutineScope,
    private var hasPlayableMedia: Boolean,
    private val appCacheDir: File,
    private val mediaRepository: MediaRepository,
    private val currentPlaybackPositionMs: () -> Long,
    private val onSubtitleDrag: (EditorWaveformDragEvent) -> Boolean,
    private val onSelectedIndexChanged: (Int) -> Unit,
    private val onTimestampInserted: (Long, Long) -> Unit,
    private val onCollapsed: () -> Unit,
    private val showMessage: (String) -> Unit
) {
    private var chunkLoader: FfmpegWaveformChunkLoader? = null
    private var cacheIndexJob: Job? = null
    private var cacheIndexGeneration = 0L
    private var audioFile: File? = null
    private var audioCacheKey: String? = null
    private var durationMs = 0L
    private var audioStreamIndex: Int? = null
    private var hasAudioTrack = true
    var expanded by mutableStateOf(true)
        private set
    var currentDisplayMode by mutableStateOf(WaveformTimelineView.DisplayMode.WAVEFORM)
        private set
    data class CacheButton(val label: String, val enabled: Boolean = false)
    var cacheButton by mutableStateOf<CacheButton?>(null)
        private set
    private var timestampStartMs = 0L
    private var spectrogramTotalChunks = 0
    private var spectrogramDoneChunks = 0
    private var spectrogramIsGenerating = false
    private var isWaveformGenerated = false
    private var isSpectrogramGenerationStarted = false
    private var isWaveformGenerating = false
    private var isPreparingCacheIndex = false
    private var cacheIndexFailure: String? = null
    private val spectrogramStateLock = Any()
    private val spectrogramGenerationSemaphore = Semaphore(MAX_CONCURRENT_SPECTROGRAM_GENERATIONS)
    private val spectrogramJobs = mutableMapOf<SpectrogramChunkKey, Job>()
    private val spectrogramReadyChunks = mutableSetOf<Int>()
    private var spectrogramGenerationVersion = 0L
    private var spectrogramCacheDimensions: Pair<Int, Int>? = null

    private data class SpectrogramChunkKey(
        val chunkIndex: Int,
        val width: Int,
        val height: Int
    )

    fun bind() {
        timeline.onSubtitleDragListener = onSubtitleDrag
        timeline.onSelectedIndicesChangeListener = { indices ->
            indices.firstOrNull()?.let(onSelectedIndexChanged)
        }

        timeline.onSpectrogramChunkRequest =
            { chunkIndex, startMs, endMs, widthPx, heightPx ->
                if (isSpectrogramGenerationStarted) {
                    generateSpectrogramChunkAsync(
                        chunkIndex,
                        startMs,
                        endMs,
                        widthPx,
                        heightPx
                    )
                }
            }
    }

    fun toggleExpanded() = updateExpanded(!expanded)

    fun toggleDisplayMode() {
        currentDisplayMode =
            if (currentDisplayMode == WaveformTimelineView.DisplayMode.WAVEFORM) {
                WaveformTimelineView.DisplayMode.SPECTROGRAM
            } else {
                WaveformTimelineView.DisplayMode.WAVEFORM
            }
        timeline.setDisplayMode(currentDisplayMode)

        if (currentDisplayMode == WaveformTimelineView.DisplayMode.SPECTROGRAM) {
            if (isSpectrogramGenerationStarted) {
                spectrogramIsGenerating = spectrogramDoneChunks < spectrogramTotalChunks
                timeline.refreshVisibleChunks()
            } else {
                timeline.resetSpectrogramCache()
                spectrogramTotalChunks = calcTotalChunks()
                spectrogramDoneChunks = 0
                spectrogramIsGenerating = false
            }
        }

        updateGenerateButton()
    }

    fun zoomIn() = timeline.zoomInAmplitude()
    fun zoomOut() = timeline.zoomOutAmplitude()

    fun resetAmplitude() {
        timeline.resetAmplitudeScale()
        showMessage("振幅已重置")
    }

    fun generateCache() {
        if (cacheButton?.enabled != true) return
        if (currentDisplayMode == WaveformTimelineView.DisplayMode.WAVEFORM) {
            startWaveformGeneration()
        } else {
            startSpectrogramGeneration()
        }
    }

    fun beginTimestamp() {
        timestampStartMs = currentPlaybackPositionMs()
        timeline.startTimestamping(timestampStartMs)
    }

    fun endTimestamp() {
        if (timeline.isInTimestampingMode()) {
            onTimestampInserted(timestampStartMs, timeline.stopTimestamping())
        }
    }

    fun expand() {
        updateExpanded(true)
    }

    fun finishSubtitleDrag() = timeline.finishSubtitleDrag()

    private fun updateExpanded(expanded: Boolean) {
        if (this.expanded == expanded) return
        if (!expanded) onCollapsed()
        this.expanded = expanded
    }

    /** Makes the waveform/media panel available after opening media in subtitle-only mode. */
    fun setMediaAvailable(available: Boolean) {
        hasPlayableMedia = available
        if (!available) {
            release()
        }
    }

    fun load(
        audioFile: File,
        durationMs: Long,
        subtitles: List<SubtitleEntry>,
        audioStreamIndex: Int? = null
    ) {
        cancelSpectrogramJobs()
        spectrogramReadyChunks.clear()
        spectrogramCacheDimensions = null
        cacheIndexJob?.cancel()
        val cacheIndexRequest = ++cacheIndexGeneration
        this.audioFile = audioFile
        this.audioCacheKey = null
        this.durationMs = durationMs
        this.audioStreamIndex = audioStreamIndex
        hasAudioTrack = true
        isPreparingCacheIndex = true
        cacheIndexFailure = null
        isWaveformGenerated = false
        isSpectrogramGenerationStarted = false
        spectrogramIsGenerating = false
        chunkLoader?.release()
        chunkLoader = null
        timeline.initialize(durationMs, subtitles)
        updateGenerateButton()

        cacheIndexJob = scope.launch(Dispatchers.IO) {
            val cacheKey = runCatching { mediaRepository.getCacheKey(audioFile) }
            withContext(Dispatchers.Main) {
                if (cacheIndexRequest != cacheIndexGeneration) return@withContext

                isPreparingCacheIndex = false
                cacheKey.onSuccess { key ->
                    audioCacheKey = key
                    initializeMediaCache(
                        audioFile,
                        durationMs,
                        audioStreamIndex,
                        key,
                        cacheIndexRequest
                    )
                }.onFailure { error ->
                    cacheIndexFailure = error.message ?: error.javaClass.simpleName
                    Log.e(TAG, "计算媒体缓存索引失败", error)
                    showMessage("无法读取媒体文件")
                    updateGenerateButton()
                }
            }
        }
    }

    fun showNoAudioTrack(durationMs: Long, subtitles: List<SubtitleEntry>) {
        cancelSpectrogramJobs()
        spectrogramReadyChunks.clear()
        spectrogramCacheDimensions = null
        cacheIndexGeneration++
        cacheIndexJob?.cancel()
        cacheIndexJob = null
        this.audioFile = null
        this.audioCacheKey = null
        this.durationMs = durationMs
        this.audioStreamIndex = null
        hasAudioTrack = false
        isPreparingCacheIndex = false
        cacheIndexFailure = null
        chunkLoader?.release()
        chunkLoader = null
        isWaveformGenerated = false
        isSpectrogramGenerationStarted = false
        timeline.initialize(durationMs, subtitles)
        updateGenerateButton()
    }

    fun setSubtitles(subtitles: List<SubtitleEntry>) {
        if (!hasPlayableMedia) return
        timeline.setSubtitles(subtitles)
    }

    fun selectSubtitleIndex(index: Int): Boolean {
        if (!hasPlayableMedia) return false
        return timeline.selectSubtitleIndex(index)
    }

    fun updateSubtitleEntries(changes: Map<Int, SubtitleEntry>, totalCount: Int): Boolean {
        if (!hasPlayableMedia) return true
        return timeline.updateSubtitleEntries(changes, totalCount)
    }

    fun setSubtitlesPreserveSelection(subtitles: List<SubtitleEntry>) {
        if (!hasPlayableMedia) return
        timeline.setSubtitlesPreserveSelection(subtitles)
    }

    fun setSubtitlesKeepSelection(subtitles: List<SubtitleEntry>, selectedIndex: Int) {
        if (!hasPlayableMedia) return
        timeline.setSubtitlesKeepSelection(subtitles, selectedIndex)
    }

    fun getAudioCacheKey(file: File): String? =
        audioCacheKey.takeIf { audioFile?.absolutePath == file.absolutePath }

    fun replaceSubtitleRange(startIndex: Int, removedCount: Int, inserted: List<SubtitleEntry>): Boolean {
        if (!hasPlayableMedia) return true
        return timeline.replaceSubtitleRange(startIndex, removedCount, inserted)
    }

    fun setSubtitlesAfterDelete(subtitles: List<SubtitleEntry>, deletedIndices: Set<Int>) {
        if (!hasPlayableMedia) return
        timeline.setSubtitlesAfterDelete(subtitles, deletedIndices)
    }

    fun removeSubtitleIndices(deletedIndices: Set<Int>): Boolean {
        if (!hasPlayableMedia) return true
        return timeline.removeSubtitleIndices(deletedIndices)
    }

    fun release() {
        cancelSpectrogramJobs()
        timeline.release()
        cacheIndexGeneration++
        cacheIndexJob?.cancel()
        cacheIndexJob = null
        chunkLoader?.release()
        chunkLoader = null
        audioCacheKey = null
        isPreparingCacheIndex = false
        cacheIndexFailure = null
    }

    private fun initializeMediaCache(
        audioFile: File,
        durationMs: Long,
        audioStreamIndex: Int?,
        audioCacheKey: String,
        cacheIndexRequest: Long
    ) {
        if (cacheIndexRequest != cacheIndexGeneration) return

        restoreSpectrogramCacheState(audioFile)
        timeline.post {
            if (cacheIndexRequest != cacheIndexGeneration) return@post
            restoreSpectrogramCacheState(audioFile)
            if (isSpectrogramGenerationStarted &&
                currentDisplayMode == WaveformTimelineView.DisplayMode.SPECTROGRAM
            ) {
                timeline.resetSpectrogramCache()
            }
            updateGenerateButton()
        }

        val cacheDir = when (SettingsManager.getInstance(context).getWaveformCacheLocation()) {
            SettingsManager.WAVEFORM_CACHE_APP -> File(appCacheDir, "waveform")
            else -> null
        }

        chunkLoader = FfmpegWaveformChunkLoader(context, scope).also {
            it.prepare(audioFile.absolutePath, durationMs, cacheDir, audioStreamIndex, audioCacheKey)
        }

        if (chunkLoader?.isCacheReady() == true) {
            isWaveformGenerated = true
            connectWaveformLoader()
        } else {
            isWaveformGenerated = false
        }
        updateGenerateButton()
    }

    private fun calcTotalChunks(): Int {
        if (durationMs <= 0) return 0
        val chunkMs = WaveformTimelineView.CHUNK_DURATION_MS
        return ((durationMs + chunkMs - 1) / chunkMs).toInt()
    }

    private fun generateSpectrogramChunkAsync(
        chunkIndex: Int,
        startMs: Long,
        endMs: Long,
        widthPx: Int,
        heightPx: Int
    ) {
        val currentAudioFile = audioFile ?: return
        val requestDimensions = widthPx to heightPx
        if (spectrogramCacheDimensions != requestDimensions) {
            cancelSpectrogramJobs()
            spectrogramReadyChunks.clear()
            spectrogramDoneChunks = 0
            spectrogramCacheDimensions = requestDimensions
        }
        val cacheBaseDir = spectrogramCacheBaseDir(currentAudioFile) ?: return
        val currentAudioStreamIndex = audioStreamIndex
        val streamSuffix = currentAudioStreamIndex?.let { ".a$it" }.orEmpty()
        val specFile = File(
            cacheBaseDir,
            "${currentAudioFile.nameWithoutExtension}$streamSuffix.spec_${chunkIndex}_${widthPx}x${heightPx}.png"
        )
        val key = SpectrogramChunkKey(chunkIndex, widthPx, heightPx)

        synchronized(spectrogramStateLock) {
            if (spectrogramJobs.containsKey(key)) return
            val requestVersion = spectrogramGenerationVersion
            val job = scope.launch(
                context = Dispatchers.IO,
                start = CoroutineStart.LAZY
            ) {
                processSpectrogramChunk(
                    key = key,
                    requestVersion = requestVersion,
                    audioFile = currentAudioFile,
                    audioStreamIndex = currentAudioStreamIndex,
                    cacheFile = specFile,
                    startMs = startMs,
                    endMs = endMs
                )
            }
            spectrogramJobs[key] = job
            job.start()
        }
    }

    private suspend fun processSpectrogramChunk(
        key: SpectrogramChunkKey,
        requestVersion: Long,
        audioFile: File,
        audioStreamIndex: Int?,
        cacheFile: File,
        startMs: Long,
        endMs: Long
    ) {
        var bitmap: Bitmap? = null
        try {
            bitmap = spectrogramGenerationSemaphore.withPermit {
                decodeSpectrogramCache(cacheFile, key.width, key.height)
                    ?: generateSpectrogramCache(
                        audioFile = audioFile,
                        audioStreamIndex = audioStreamIndex,
                        cacheFile = cacheFile,
                        startMs = startMs,
                        endMs = endMs,
                        width = key.width,
                        height = key.height
                    )
            }
        } catch (error: CancellationException) {
            bitmap?.recycle()
            throw error
        } catch (error: Exception) {
            bitmap?.recycle()
            bitmap = null
            Log.e(TAG, "频谱图分块处理失败：chunk=${key.chunkIndex}", error)
        } finally {
            synchronized(spectrogramStateLock) {
                if (requestVersion == spectrogramGenerationVersion) {
                    spectrogramJobs.remove(key)
                }
            }
        }

        withContext(Dispatchers.Main) {
            if (requestVersion != spectrogramGenerationVersion ||
                this@EditorWaveformController.audioFile?.absolutePath != audioFile.absolutePath
            ) {
                bitmap?.recycle()
                return@withContext
            }

            if (bitmap == null) {
                timeline.markSpectrogramChunkFailed(key.chunkIndex)
                return@withContext
            }

            val accepted = timeline.updateSpectrogramChunk(key.chunkIndex, bitmap)
            if (!accepted) return@withContext
            if (spectrogramReadyChunks.add(key.chunkIndex)) {
                spectrogramDoneChunks = spectrogramReadyChunks.size
            }
            spectrogramIsGenerating = spectrogramDoneChunks < spectrogramTotalChunks
            if (!spectrogramIsGenerating && spectrogramTotalChunks > 0) {
                showMessage("频谱图缓存生成完成")
            }
        }
    }

    private suspend fun generateSpectrogramCache(
        audioFile: File,
        audioStreamIndex: Int?,
        cacheFile: File,
        startMs: Long,
        endMs: Long,
        width: Int,
        height: Int
    ): Bitmap? {
        val parent = cacheFile.parentFile ?: return null
        if (!parent.exists() && !parent.mkdirs()) {
            Log.e(TAG, "无法创建频谱缓存目录：${parent.absolutePath}")
            return null
        }
        val partFile = File(parent, ".spectrogram_part_${UUID.randomUUID()}.png")

        return try {
            val spectrumFilter = "showspectrumpic=s=${width}x${height}:" +
                "mode=combined:color=intensity:scale=log:legend=0"
            val arguments = mutableListOf(
                "-hide_banner",
                "-loglevel", "error",
                "-nostdin",
                "-y",
                "-ss", formatFfmpegSeconds(startMs),
                "-t", formatFfmpegSeconds(endMs - startMs),
                "-i", audioFile.absolutePath
            )
            if (audioStreamIndex != null) {
                arguments += listOf(
                    "-filter_complex", "[0:$audioStreamIndex]$spectrumFilter[spectrum]",
                    "-map", "[spectrum]"
                )
            } else {
                arguments += listOf("-lavfi", spectrumFilter)
            }
            arguments += listOf(
                "-frames:v", "1",
                "-f", "image2",
                "-c:v", "png",
                partFile.absolutePath
            )

            val session = executeFfmpeg(arguments.toTypedArray())
            if (session.getReturnCode()?.isValueSuccess() != true) {
                Log.e(TAG, "频谱图分块生成失败：${session.getOutput()}")
                return null
            }

            val bitmap = decodeSpectrogramCache(partFile, width, height) ?: return null
            try {
                publishSpectrogramCache(partFile, cacheFile)
                bitmap
            } catch (error: Exception) {
                bitmap.recycle()
                throw error
            }
        } finally {
            if (partFile.exists() && !partFile.delete()) {
                Log.w(TAG, "无法删除频谱临时文件：${partFile.absolutePath}")
            }
        }
    }

    private suspend fun executeFfmpeg(arguments: Array<String>): FFmpegSession {
        return suspendCancellableCoroutine { continuation ->
            val sessionRef = AtomicReference<FFmpegSession?>()
            continuation.invokeOnCancellation {
                sessionRef.get()?.cancel()
            }
            val session = FFmpegKit.executeWithArgumentsAsync(arguments) { completedSession ->
                if (continuation.isActive) {
                    continuation.resume(completedSession)
                }
            }
            sessionRef.set(session)
            if (!continuation.isActive) {
                session.cancel()
            }
        }
    }

    private fun decodeSpectrogramCache(file: File, width: Int, height: Int): Bitmap? {
        if (!file.isFile || file.length() <= 0L) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth != width || bounds.outHeight != height) {
            deleteInvalidSpectrogramCache(file)
            return null
        }

        val bitmap = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        )
        if (bitmap == null || bitmap.width != width || bitmap.height != height) {
            bitmap?.recycle()
            deleteInvalidSpectrogramCache(file)
            return null
        }
        return bitmap
    }

    private fun isSpectrogramCacheValid(file: File, width: Int, height: Int): Boolean {
        return readPngDimensions(file) == (width to height)
    }

    private fun readPngDimensions(file: File): Pair<Int, Int>? {
        if (!file.isFile || file.length() < 45L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { input ->
                val header = ByteArray(24)
                input.readFully(header)
                val signature = byteArrayOf(
                    0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
                )
                if (!header.copyOfRange(0, 8).contentEquals(signature) ||
                    header[12] != 'I'.code.toByte() ||
                    header[13] != 'H'.code.toByte() ||
                    header[14] != 'D'.code.toByte() ||
                    header[15] != 'R'.code.toByte()
                ) {
                    return@use null
                }

                input.seek(input.length() - 12L)
                val trailer = ByteArray(12)
                input.readFully(trailer)
                val iend = byteArrayOf(
                    0, 0, 0, 0,
                    'I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(),
                    0xae.toByte(), 0x42, 0x60, 0x82.toByte()
                )
                if (!trailer.contentEquals(iend)) return@use null

                val width =
                    ((header[16].toInt() and 0xff) shl 24) or
                        ((header[17].toInt() and 0xff) shl 16) or
                        ((header[18].toInt() and 0xff) shl 8) or
                        (header[19].toInt() and 0xff)
                val height =
                    ((header[20].toInt() and 0xff) shl 24) or
                        ((header[21].toInt() and 0xff) shl 16) or
                        ((header[22].toInt() and 0xff) shl 8) or
                        (header[23].toInt() and 0xff)
                if (width > 0 && height > 0) width to height else null
            }
        }.getOrNull()
    }

    private fun deleteInvalidSpectrogramCache(file: File) {
        if (file.exists() && !file.delete()) {
            Log.w(TAG, "无法删除损坏的频谱缓存：${file.absolutePath}")
        }
    }

    private fun publishSpectrogramCache(partFile: File, cacheFile: File) {
        try {
            Files.move(
                partFile.toPath(),
                cacheFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                partFile.toPath(),
                cacheFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun formatFfmpegSeconds(milliseconds: Long): String {
        val seconds = milliseconds / 1000L
        val remainder = milliseconds % 1000L
        return "$seconds.${remainder.toString().padStart(3, '0')}"
    }

    private fun restoreSpectrogramCacheState(audioFile: File) {
        spectrogramTotalChunks = calcTotalChunks()
        val dimensions = timeline.getSpectrogramCacheDimensions() ?: return
        val (width, height) = dimensions
        spectrogramCacheDimensions = dimensions
        val cacheBaseDir = spectrogramCacheBaseDir(audioFile) ?: return
        val streamSuffix = audioStreamIndex?.let { ".a$it" }.orEmpty()
        val prefix = "${audioFile.nameWithoutExtension}$streamSuffix.spec_"

        spectrogramReadyChunks.clear()
        cleanupStaleSpectrogramParts(cacheBaseDir)
        for (chunkIndex in 0 until spectrogramTotalChunks) {
            val file = File(cacheBaseDir, "${prefix}${chunkIndex}_${width}x${height}.png")
            if (isSpectrogramCacheValid(file, width, height)) {
                spectrogramReadyChunks.add(chunkIndex)
            } else if (file.exists()) {
                deleteInvalidSpectrogramCache(file)
            }
        }
        spectrogramDoneChunks = spectrogramReadyChunks.size
        isSpectrogramGenerationStarted = spectrogramDoneChunks > 0
        spectrogramIsGenerating =
            isSpectrogramGenerationStarted && spectrogramDoneChunks < spectrogramTotalChunks
    }

    private fun cleanupStaleSpectrogramParts(cacheDir: File) {
        val cutoff = System.currentTimeMillis() - STALE_SPECTROGRAM_PART_MAX_AGE_MS
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile &&
                file.name.startsWith(".spectrogram_part_") &&
                file.lastModified() < cutoff &&
                !file.delete()
            ) {
                Log.w(TAG, "无法删除过期频谱临时文件：${file.absolutePath}")
            }
        }
    }

    private fun spectrogramCacheBaseDir(audioFile: File): File? {
        val cacheKey = audioCacheKey.takeIf { this.audioFile?.absolutePath == audioFile.absolutePath }
            ?: return null
        val cacheRootDir = when (SettingsManager.getInstance(context).getWaveformCacheLocation()) {
            SettingsManager.WAVEFORM_CACHE_APP -> File(appCacheDir, "waveform")
            else -> audioFile.parentFile ?: File(appCacheDir, "waveform")
        }.apply { mkdirs() }
        return File(cacheRootDir, cacheKey).apply { mkdirs() }
    }

    private fun updateGenerateButton() {
        cacheButton = when {
            !hasAudioTrack -> CacheButton(context.getString(com.subtitleedit.R.string.editor_video_no_audio))
            isPreparingCacheIndex -> CacheButton("正在准备缓存...")
            cacheIndexFailure != null -> CacheButton("缓存准备失败")
            currentDisplayMode == WaveformTimelineView.DisplayMode.SPECTROGRAM ->
                if (isSpectrogramGenerationStarted) null else CacheButton("生成频谱图", true)
            isWaveformGenerated -> null
            isWaveformGenerating -> CacheButton("生成中...")
            else -> CacheButton("生成波形图", true)
        }
    }

    private fun startWaveformGeneration() {
        if (chunkLoader == null) return
        isWaveformGenerating = true
        updateGenerateButton()
        showMessage("已启用波形图按需生成")
        chunkLoader?.generateCache { success ->
            isWaveformGenerating = false
            if (success) {
                isWaveformGenerated = true
                showMessage("波形图将在浏览时按需生成")
                connectWaveformLoader()
            } else {
                showMessage("波形缓存生成失败")
            }
            updateGenerateButton()
        }
    }

    private fun startSpectrogramGeneration() {
        if (audioCacheKey == null) return
        isSpectrogramGenerationStarted = true
        spectrogramTotalChunks = calcTotalChunks()
        spectrogramDoneChunks = spectrogramReadyChunks.size
        spectrogramIsGenerating = spectrogramDoneChunks < spectrogramTotalChunks
        updateGenerateButton()
        showMessage("频谱图将在浏览时按需生成")
        timeline.resetSpectrogramCache()
    }

    private fun cancelSpectrogramJobs() {
        val jobs = synchronized(spectrogramStateLock) {
            spectrogramGenerationVersion++
            val activeJobs = spectrogramJobs.values.toList()
            spectrogramJobs.clear()
            activeJobs
        }
        jobs.forEach { it.cancel() }
    }

    private fun connectWaveformLoader() {
        timeline.onChunkLoadRequest =
            { chunkIndex, startMs, endMs, targetSamples ->
                chunkLoader?.requestChunk(
                    chunkIndex,
                    startMs,
                    endMs,
                    targetSamples
                ) { index, data ->
                    timeline.post {
                        timeline.updateChunk(index, data)
                    }
                }
            }
        timeline.refreshVisibleChunks()
    }

    private companion object {
        const val TAG = "EditorWaveformController"
        const val MAX_CONCURRENT_SPECTROGRAM_GENERATIONS = 2
        const val STALE_SPECTROGRAM_PART_MAX_AGE_MS = 24L * 60L * 60L * 1000L
    }
}
