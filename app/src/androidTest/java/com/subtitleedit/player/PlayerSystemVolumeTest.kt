package com.subtitleedit.player

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.R
import com.subtitleedit.library.MediaLibraryRepository
import com.subtitleedit.library.MediaLibraryTrack
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** View-model integration uses a media-stream stand-in so these assertions never alter the phone. */
@RunWith(AndroidJUnit4::class)
class PlayerSystemVolumeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application

    private class MediaStream : PlayerSystemVolume {
        var actual = SystemMediaVolume(index = 3, minIndex = 0, maxIndex = 15)
        var ceiling = 15

        override fun read(): SystemMediaVolume = actual

        override fun setIndex(index: Int) {
            val accepted = index.coerceIn(0, ceiling)
            actual = actual.copy(index = accepted, muted = accepted == 0)
        }
    }

    @Test fun gestureHintShowsTheAcceptedSystemStepAndStopsBeingPinnedAfterRelease() = Fixture().use { fixture ->
        onMain {
            assertEquals("Initial player volume mirrors the phone", 20, fixture.model.state.value.volumePercent)
            fixture.model.setVolumeFromGesture(50)
            val state = fixture.model.state.value
            assertEquals(8, fixture.stream.actual.index)
            assertEquals(53, state.volumePercent)
            assertEquals(app.getString(R.string.player_volume_percent, 53), state.gestureHint?.text)
            assertEquals(R.drawable.ic_player_volume, state.gestureHint?.iconRes)
            assertTrue(state.volumeGestureActive)

            fixture.model.endVolumeGesture()
            assertFalse(fixture.model.state.value.volumeGestureActive)
            assertEquals(state.gestureHint, fixture.model.state.value.gestureHint)
        }
    }

    @Test fun boostingAndExternalSystemChangesKeepTheDisplayedPercentInSync() = Fixture().use { fixture ->
        onMain {
            fixture.model.setVolumeFromGesture(160)
            var state = fixture.model.state.value
            assertEquals(15, fixture.stream.actual.index)
            assertEquals(160, state.volumePercent)
            assertEquals(app.getString(R.string.player_volume_boost_percent, 160), state.gestureHint?.text)

            // Simulate a hardware key or Android's media-volume slider changing the actual stream.
            fixture.stream.actual = fixture.stream.actual.copy(index = 6)
            assertEquals(40, fixture.model.refreshSystemVolume())
            assertEquals(40, fixture.model.state.value.volumePercent)
            fixture.model.setVolumeFromGesture(60)
            state = fixture.model.state.value
            assertEquals(9, fixture.stream.actual.index)
            assertEquals(app.getString(R.string.player_volume_percent, 60), state.gestureHint?.text)
        }
    }

    @Test fun rejectedSystemMaximumDoesNotOfferSoftwareBoostAndMuteReadsBackAsZero() = Fixture().use { fixture ->
        onMain {
            fixture.stream.ceiling = 9
            fixture.model.setVolumeFromGesture(200)
            var state = fixture.model.state.value
            assertEquals(9, fixture.stream.actual.index)
            assertEquals(60, state.volumePercent)
            assertEquals(app.getString(R.string.player_volume_percent, 60), state.gestureHint?.text)

            fixture.model.setVolumeFromGesture(0)
            state = fixture.model.state.value
            assertEquals(0, state.volumePercent)
            assertTrue(fixture.stream.actual.muted)
            assertEquals(app.getString(R.string.player_volume_percent, 0), state.gestureHint?.text)
        }
    }

    @Test fun aSameLevelOutputChangeClearsAnEarlierBoostWarningAcknowledgement() = Fixture().use { fixture ->
        onMain {
            fixture.model.setVolume(100)
            fixture.model.beginVolumeGesture()
            assertTrue(fixture.model.adjustVolumeGesture(1f).blockedAtUnity)
            fixture.model.endVolumeGesture(completed = true)
            assertEquals(100, fixture.model.refreshSystemVolume(resetBoost = true))
            fixture.model.beginVolumeGesture()
            val result = fixture.model.adjustVolumeGesture(1f)
            assertTrue(result.blockedAtUnity)
            assertEquals(PlayerVolumeFeedback.NONE, result.feedback)
            assertEquals(100, fixture.model.state.value.volumePercent)
            assertEquals(app.getString(R.string.player_volume_boost_warning), fixture.model.state.value.gestureHint?.text)
        }
    }

    @Test fun loweringSystemVolumeToZeroPausesOnceAndAllowsManualPlayAtZero() = Fixture().use { fixture ->
        val prefs = app.getSharedPreferences("player_settings", Context.MODE_PRIVATE)
        val keys = listOf("pause_at_zero_volume", "usb_exclusive_enabled")
        val saved = keys.associateWith { prefs.all[it] as? Boolean }
        val media = File.createTempFile("zero-volume-", ".wav", app.cacheDir)
        val view = mainValue { PlayerMpvView(app) }
        try {
            val sampleRate = 8_000
            val dataSize = sampleRate * 2 * 30
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(dataSize + 36).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
                .putShort(2).putShort(16).put("data".toByteArray()).putInt(dataSize)
            RandomAccessFile(media, "rw").use {
                it.write(header.array())
                it.setLength(44L + dataSize)
            }
            onMain {
                prefs.edit().putBoolean("pause_at_zero_volume", true).putBoolean("usb_exclusive_enabled", false).apply()
                fixture.model.setVolume(0)
                fixture.model.configure(listOf(PlayerTrack(media.path, media.name, false)), 0)
                fixture.model.attach(view)
            }
            awaitPlayback(fixture.model) { it.ready && it.pauseAtZeroVolume && it.volumePercent == 0 && it.playing }

            onMain { fixture.model.setVolume(40) }
            awaitPlayback(fixture.model) { it.volumePercent == 40 && it.playing && it.positionMs > 100L }

            onMain {
                fixture.stream.setIndex(0)
                fixture.model.refreshSystemVolume()
            }
            awaitPlayback(fixture.model) { it.ready && it.volumePercent == 0 && !it.playing }
            val firstPausePosition = fixture.model.state.value.positionMs
            onMain { fixture.model.play() }
            awaitPlayback(fixture.model) { it.volumePercent == 0 && it.playing && it.positionMs > firstPausePosition }

            val resumedPosition = fixture.model.state.value.positionMs
            onMain { fixture.model.setVolume(0) }
            awaitPlayback(fixture.model) { it.playing && it.positionMs > resumedPosition + 150L }

            onMain { fixture.model.setPauseAtZeroVolume(false) }
            awaitPlayback(fixture.model) { !it.pauseAtZeroVolume }
            val positionBeforeEnabling = fixture.model.state.value.positionMs
            onMain { fixture.model.setPauseAtZeroVolume(true) }
            awaitPlayback(fixture.model) {
                it.pauseAtZeroVolume && it.playing && it.positionMs > positionBeforeEnabling + 150L
            }

            onMain { fixture.model.setVolume(40) }
            awaitPlayback(fixture.model) { it.volumePercent == 40 && it.playing }
            onMain { fixture.model.setVolume(0) }
            awaitPlayback(fixture.model) { it.volumePercent == 0 && !it.playing }

            onMain { fixture.model.setVolume(40) }
            awaitPlayback(fixture.model) { it.volumePercent == 40 && !it.playing }
            val pausedPosition = fixture.model.state.value.positionMs
            SystemClock.sleep(350L)
            assertEquals(pausedPosition, fixture.model.state.value.positionMs)
        } finally {
            onMain {
                fixture.model.detach(view)
                val editor = prefs.edit().remove("last_position_${media.path}")
                saved.forEach { (key, value) -> if (value == null) editor.remove(key) else editor.putBoolean(key, value) }
                editor.apply()
            }
            media.delete()
        }
    }

    private fun awaitPlayback(model: PlayerViewModel, condition: (PlayerUiState) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        while (!condition(model.state.value) && model.state.value.error == null &&
            SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
        assertTrue("Unexpected playback state: ${model.state.value}", condition(model.state.value))
    }

    private inner class Fixture : Closeable {
        private val databaseName = "player-system-volume-${System.nanoTime()}.db"
        private val repository = MediaLibraryRepository.open(app, databaseName) { snapshot, duration ->
            val file = snapshot.file
            MediaLibraryTrack(file.path, file.nameWithoutExtension, durationMs = duration)
        }
        val stream = MediaStream()
        private val store = ViewModelStore()
        val model = mainValue {
            ViewModelProvider(store, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    PlayerViewModel(app, repository, stream) as T
            })[PlayerViewModel::class.java]
        }

        override fun close() {
            onMain { store.clear() }
            repository.close()
            app.deleteDatabase(databaseName)
        }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync { action() }

    private fun <T> mainValue(action: () -> T): T {
        val result = AtomicReference<T>()
        onMain { result.set(action()) }
        return result.get()
    }
}
