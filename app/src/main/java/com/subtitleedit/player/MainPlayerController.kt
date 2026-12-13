package com.subtitleedit.player

import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Lifecycle
import com.subtitleedit.MainActivity
import com.subtitleedit.MediaTagEditorActivity
import com.subtitleedit.filepicker.AppFilePickerContracts
import com.subtitleedit.filepicker.FilePickerMode
import com.subtitleedit.filepicker.FilePickerRequest
import com.subtitleedit.util.PickedUriAccess
import java.io.File

/** Activity integrations shared by the expanded player and the main window's mini player. */
internal class MainPlayerController(private val activity: MainActivity) : DefaultLifecycleObserver {
    private val viewModel by activity.viewModels<PlayerViewModel>()
    var connectedPlayer: PlayerViewModel? = null
        private set

    private val playbackOwnerChanged: () -> Unit = {
        if (PlayerOutputHandoff.hasExclusiveOwner) viewModel.suspendOutput()
        else if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) viewModel.resumeOutput()
    }
    private val audioManager by lazy { activity.getSystemService(AudioManager::class.java) }
    private var outputDeviceIds: Set<Int>? = null
    private var audioDevicesRegistered = false
    private val audioDevices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refreshAudioRoute()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refreshAudioRoute()
    }
    private val tagEditor = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        connectedPlayer?.resumeAfterTagEditing()
    }
    private var subtitlePickerTrackPath: String? = null
    private val subtitlePickerContract = AppFilePickerContracts.OpenDocument(SUBTITLE_EXTENSIONS)
    private val subtitlePicker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val expectedTrackPath = subtitlePickerTrackPath
        subtitlePickerTrackPath = null
        val uri = subtitlePickerContract.parseResult(result.resultCode, result.data)
        if (expectedTrackPath != null && connectedPlayer?.state?.value?.currentTrack?.path == expectedTrackPath) {
            uri?.let(PickedUriAccess::file)?.let { viewModel.importSubtitle(it, expectedTrackPath) }
        }
    }

    fun restoreState(savedInstanceState: Bundle?) {
        subtitlePickerTrackPath = savedInstanceState?.getString(STATE_SUBTITLE_PICKER_TRACK)
        if (PlayerPreferences.getInstance(activity).playerModeEnabled) {
            connect(savedInstanceState?.getBoolean(STATE_EXPANDED) == true)
        } else {
            if (savedInstanceState?.containsKey(STATE_EXPANDED) == true) viewModel.closeSession()
            MainPlayerSessionStore(activity).clear()
        }
    }

    // Register result launchers during creation, but attach audio callbacks only on first use.
    fun connect(expanded: Boolean = false): PlayerViewModel {
        connectedPlayer?.let { return it }
        connectedPlayer = viewModel
        PlayerOutputHandoff.addListener(playbackOwnerChanged)
        viewModel.connectMainPlayer()
        if (PlayerOutputHandoff.hasExclusiveOwner) viewModel.suspendOutput()
        viewModel.restoreMainSession(expanded)
        activity.lifecycle.addObserver(this)
        return viewModel
    }

    fun saveState(outState: Bundle) {
        subtitlePickerTrackPath?.let { outState.putString(STATE_SUBTITLE_PICKER_TRACK, it) }
        connectedPlayer?.let { outState.putBoolean(STATE_EXPANDED, it.expanded.value) }
    }

    fun cancelPlaybackActivityLaunch() {
        if (!PlayerOutputHandoff.hasExclusiveOwner) connectedPlayer?.resumeOutput()
    }

    fun openTagEditor() {
        val path = viewModel.prepareTagEditing() ?: return
        openTagEditorFiles(listOf(path))
    }

    fun openTagEditor(paths: List<String>) {
        val files = paths.distinct().map(::File).filter { it.isFile }
        if (files.isEmpty()) return
        if (files.any { it.path == viewModel.state.value.currentTrack?.path } &&
            viewModel.prepareTagEditing() == null) return
        openTagEditorFiles(files.map { it.path })
    }

    private fun openTagEditorFiles(paths: List<String>) {
        tagEditor.launch(Intent(activity, MediaTagEditorActivity::class.java).apply {
            putStringArrayListExtra(MediaTagEditorActivity.EXTRA_FILE_PATHS, ArrayList(paths))
        })
    }

    fun openSubtitlePicker() {
        val path = viewModel.state.value.currentTrack?.path ?: return
        if (subtitlePickerTrackPath != null) return
        subtitlePickerTrackPath = path
        viewModel.closePanel()
        subtitlePicker.launch(FilePickerRequest(
            mode = FilePickerMode.OPEN_FILE,
            mimeTypes = listOf("*/*"),
            initialPath = File(path).parent,
            allowedExtensions = SUBTITLE_EXTENSIONS.toList()
        ).toIntent(activity))
    }

    override fun onStart(owner: LifecycleOwner) {
        refreshAudioRoute()
        if (!audioDevicesRegistered) {
            audioManager.registerAudioDeviceCallback(audioDevices, Handler(Looper.getMainLooper()))
            audioDevicesRegistered = true
        }
    }

    override fun onResume(owner: LifecycleOwner) {
        viewModel.onPlayerWindowResumed()
        viewModel.refreshRestoredSettings()
        if (!PlayerOutputHandoff.hasExclusiveOwner) viewModel.resumeOutput()
        viewModel.refreshSystemVolume()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        PlayerOutputHandoff.removeListener(playbackOwnerChanged)
    }

    override fun onStop(owner: LifecycleOwner) {
        if (!activity.isChangingConfigurations && !activity.isFinishing && !activity.isInPictureInPictureMode) {
            viewModel.onPlayerWindowStopped()
        }
        if (audioDevicesRegistered) {
            audioManager.unregisterAudioDeviceCallback(audioDevices)
            audioDevicesRegistered = false
        }
        viewModel.endVolumeGesture()
        viewModel.saveProgress()
    }

    private fun refreshAudioRoute() {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapTo(mutableSetOf()) { it.id }
        val changed = outputDeviceIds?.let { outputs != it } ?: false
        outputDeviceIds = outputs
        viewModel.refreshSystemVolume(resetBoost = changed)
    }

    private companion object {
        const val STATE_EXPANDED = "main_player_expanded"
        const val STATE_SUBTITLE_PICKER_TRACK = "main_player_subtitle_picker_track"
        val SUBTITLE_EXTENSIONS = setOf("srt", "lrc", "vtt", "ass", "ssa")
    }
}
