package com.subtitleedit.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.EditorWaveformDragEvent
import com.subtitleedit.audio.FfmpegWaveformChunkLoader
import com.subtitleedit.audio.WaveformAudioSource
import com.subtitleedit.audio.executeWaveformFfmpeg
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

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
    private val onSelectedIndicesChanged: (Set<Int>) -> Unit = {},
    private val onTimestampInserted: (Long, Long) -> Unit,
    private val onCollapsed: () -> Unit,
    private val showMessage: (String) -> Unit
) {
    private var chunkLoader: FfmpegWaveformChunkLoader? = null
    private var transcriptionKeyJob: Job? = null
    private var transcriptionKey: String? = null
    private var durationMs = 0L
    private var audioSource: WaveformAudioSource? = null
    private var hasAudioTrack = true
    var expanded by mutableStateOf(true)
        private set
    var currentDisplayMode by mutableStateOf(WaveformTimelineView.DisplayMode.WAVEFORM)
        private set
    data class CacheButton(val label: String, val enabled: Boolean = false)
    var cacheButton by mutableStateOf<CacheButton?>(null)
        private set
    private var timestampStartMs = 0L
    private var spectrogramEnabled = false
    private val spectrogramGenerationSemaphore = Semaphore(2)
    private val spectrogramJobs = mutableMapOf<SpectrogramChunkKey, Job>()

    private data class SpectrogramChunkKey(
        val chunkIndex: Int,
        val width: Int,
        val height: Int
    )

    fun refreshSettings() {
        val options = SettingsManager.getInstance(context).editorWaveform
        val previous = timeline.options
        timeline.options = options
        val source = audioSource
        if (source != null && !previous.sameExtraction(options)) {
            load(source.file, durationMs, timeline.getSubtitles(), source.streamIndex)
        } else updateGeneration()
    }

    private fun updateGeneration() {
        if (timeline.options.autoGenerate) generateVisibleMode()
        cacheButton = when {
            !hasAudioTrack -> CacheButton(context.getString(com.subtitleedit.R.string.editor_video_no_audio))
            audioSource == null -> null
            currentDisplayMode == WaveformTimelineView.DisplayMode.SPECTROGRAM ->
                if (spectrogramEnabled) null else CacheButton("生成频谱图", true)
            chunkLoader == null -> CacheButton("生成波形图", true)
            else -> null
        }
    }

    private fun generateVisibleMode() {
        val source = audioSource ?: return
        if (currentDisplayMode == WaveformTimelineView.DisplayMode.SPECTROGRAM) {
            if (!spectrogramEnabled) {
                spectrogramEnabled = true
                timeline.resetSpectrogramCache()
            }
        } else if (chunkLoader == null) {
            val loader = FfmpegWaveformChunkLoader(context, scope, source)
            chunkLoader = loader
            timeline.onChunkLoadRequest = { index, start, end, samples ->
                loader.requestChunk(index, start, end, samples) { chunk, data ->
                    if (chunkLoader === loader) timeline.updateChunk(chunk, data)
                }
            }
            timeline.refreshVisibleChunks()
        }
    }

    fun bind() {
        refreshSettings()
        timeline.onSubtitleDragListener = onSubtitleDrag
        timeline.onSelectedIndicesChangeListener = { indices ->
            onSelectedIndicesChanged(indices)
            indices.firstOrNull()?.let(onSelectedIndexChanged)
        }

        timeline.onSpectrogramChunkRequest =
            { chunkIndex, startMs, endMs, widthPx, heightPx ->
                if (spectrogramEnabled) {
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
        updateGeneration()
    }

    fun zoomIn() = timeline.zoomInAmplitude()
    fun zoomOut() = timeline.zoomOutAmplitude()

    fun resetAmplitude() {
        timeline.resetAmplitudeScale()
        showMessage("振幅已重置")
    }

    fun generateCache() {
        if (cacheButton?.enabled != true) return
        generateVisibleMode()
        updateGeneration()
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
        resetSession()
        this.durationMs = durationMs
        val source = WaveformAudioSource(audioFile, audioStreamIndex, timeline.options)
        audioSource = source
        hasAudioTrack = true
        timeline.initialize(durationMs, subtitles)
        onSelectedIndicesChanged(emptySet())
        updateGeneration()

        // Only quick transcription needs the file hash. It never gates timeline rendering.
        transcriptionKeyJob = scope.launch {
            try {
                val key = mediaRepository.getCacheKey(audioFile)
                if (audioSource === source) transcriptionKey = key
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "计算快速转录缓存索引失败", error)
            }
        }
    }

    fun showNoAudioTrack(durationMs: Long, subtitles: List<SubtitleEntry>) {
        resetSession()
        hasAudioTrack = false
        timeline.initialize(durationMs, subtitles)
        onSelectedIndicesChanged(emptySet())
        updateGeneration()
    }

    fun setSubtitles(subtitles: List<SubtitleEntry>) {
        if (!hasPlayableMedia) return
        timeline.setSubtitles(subtitles)
        onSelectedIndicesChanged(emptySet())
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
        onSelectedIndicesChanged(timeline.getSelectedIndices())
    }

    fun setSubtitlesKeepSelection(subtitles: List<SubtitleEntry>, selectedIndex: Int) {
        if (!hasPlayableMedia) return
        timeline.setSubtitlesKeepSelection(subtitles, selectedIndex)
        onSelectedIndicesChanged(timeline.getSelectedIndices())
    }

    fun getAudioCacheKey(file: File): String? =
        transcriptionKey.takeIf { audioSource?.file?.absolutePath == file.absolutePath }

    fun replaceSubtitleRange(startIndex: Int, removedCount: Int, inserted: List<SubtitleEntry>): Boolean {
        if (!hasPlayableMedia) return true
        return timeline.replaceSubtitleRange(startIndex, removedCount, inserted).also {
            if (it) onSelectedIndicesChanged(timeline.getSelectedIndices())
        }
    }

    fun setSubtitlesAfterDelete(subtitles: List<SubtitleEntry>, deletedIndices: Set<Int>) {
        if (!hasPlayableMedia) return
        timeline.setSubtitlesAfterDelete(subtitles, deletedIndices)
        onSelectedIndicesChanged(timeline.getSelectedIndices())
    }

    fun removeSubtitleIndices(deletedIndices: Set<Int>): Boolean {
        if (!hasPlayableMedia) return true
        return timeline.removeSubtitleIndices(deletedIndices).also {
            if (it) onSelectedIndicesChanged(timeline.getSelectedIndices())
        }
    }

    fun release() {
        resetSession()
        timeline.release()
        onSelectedIndicesChanged(emptySet())
    }

    private fun resetSession() {
        transcriptionKeyJob?.cancel()
        transcriptionKeyJob = null
        transcriptionKey = null
        timeline.onChunkLoadRequest = null
        chunkLoader?.release()
        chunkLoader = null
        audioSource = null
        spectrogramEnabled = false
        spectrogramJobs.values.toList().forEach { it.cancel() }
        spectrogramJobs.clear()
    }

    private fun generateSpectrogramChunkAsync(
        chunkIndex: Int, startMs: Long, endMs: Long, widthPx: Int, heightPx: Int
    ) {
        val source = audioSource ?: return
        val key = SpectrogramChunkKey(chunkIndex, widthPx, heightPx)
        if (key in spectrogramJobs) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    spectrogramGenerationSemaphore.withPermit {
                        renderSpectrogram(source, startMs, endMs, widthPx, heightPx)
                    }
                }
                if (audioSource === source) timeline.updateSpectrogramChunk(chunkIndex, bitmap)
                else bitmap.recycle()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "频谱图分块处理失败：$chunkIndex", error)
                if (audioSource === source) timeline.markSpectrogramChunkFailed(chunkIndex)
            } finally {
                if (audioSource === source) spectrogramJobs.remove(key)
            }
        }
        spectrogramJobs[key] = job
        job.start()
    }

    private suspend fun renderSpectrogram(
        source: WaveformAudioSource, startMs: Long, endMs: Long, width: Int, height: Int
    ): Bitmap = source.withChunk(appCacheDir, startMs, endMs) { audio ->
        // FFmpeg needs an image output. Discard it immediately after decoding this session's bitmap.
        val image = File.createTempFile("spectrum_", ".png", appCacheDir)
        try {
            val filter = "showspectrumpic=s=${width}x${height}:mode=combined:color=intensity:scale=log:legend=0"
            val result = executeWaveformFfmpeg(arrayOf(
                "-hide_banner", "-loglevel", "error", "-nostdin", "-y",
                "-i", audio.absolutePath, "-lavfi", filter,
                "-frames:v", "1", "-f", "image2", "-c:v", "png", image.absolutePath
            ))
            check(result.getReturnCode()?.isValueSuccess() == true) { result.getOutput().orEmpty().takeLast(500) }
            checkNotNull(BitmapFactory.decodeFile(image.absolutePath))
        } finally {
            image.delete()
        }
    }

    private companion object {
        const val TAG = "EditorWaveformController"
    }
}
