package com.subtitleedit.editor

import androidx.recyclerview.widget.LinearLayoutManager
import com.subtitleedit.adapter.SubtitleAdapter

/** Coordinates editor controller cleanup and state preservation across lifecycle changes. */
internal class EditorLifecycleCoordinator(
    private val document: EditorDocumentViews,
    private val subtitleAdapter: SubtitleAdapter,
    private val source: EditorSourceSession,
    private val sourceWaveformSync: EditorSourceWaveformSyncController,
    private val subtitlePreview: EditorSubtitlePreviewController?,
    private val playback: EditorPlaybackController,
    private val waveform: EditorWaveformController,
    private val tts: EditorTtsController,
    private val translation: EditorTranslationController,
    private val transcribe: EditorTranscribeController,
    private val videoFullscreen: EditorVideoFullscreenController,
    private val mediaRelease: () -> Unit,
    private val isSourceMode: () -> Boolean,
    private val savePlaybackState: (Long, Float) -> Unit,
    private val saveSelectedIndices: (Set<Int>) -> Unit,
    private val saveScroll: (Int, Int) -> Unit
) {
    fun onStop() {
        waveform.finishSubtitleDrag()
        sourceWaveformSync.flushNow()
        source.onStop()
        subtitlePreview?.cancelPending()
        saveSelectedIndices(subtitleAdapter.getSelectedPositions())
        val visible = if (isSourceMode()) document.source else document.list
        val manager = visible.layoutManager as? LinearLayoutManager
        val position = manager?.findFirstVisibleItemPosition() ?: -1
        if (manager != null && position >= 0) {
            val top = manager.findViewByPosition(position)?.let { manager.getDecoratedTop(it) - visible.paddingTop }
            saveScroll(position, top ?: 0)
        }
        savePlaybackState(playback.currentPositionMs, playback.playbackSpeed)
        playback.pauseForLifecycle()
    }

    fun onStart() = source.onStart()

    fun onDestroy() {
        waveform.finishSubtitleDrag()
        sourceWaveformSync.flushNow()
        source.close()
        sourceWaveformSync.cancel()
        tts.release()
        subtitlePreview?.release()
        mediaRelease()
        playback.release()
        waveform.release()
        translation.release()
        transcribe.release()
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        videoFullscreen.onWindowFocusChanged(hasFocus)
    }

    fun onConfigurationChanged() {
        videoFullscreen.onConfigurationChanged()
    }
}
