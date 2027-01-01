package com.subtitleedit.online

import com.subtitleedit.player.PlayerSystemVolume
import com.subtitleedit.player.PlayerUsbVolumeMode
import com.subtitleedit.player.PlayerVolumeController
import com.subtitleedit.player.PlayerVolumePolicy
import com.subtitleedit.player.SystemMediaVolume
import org.junit.Assert.*
import org.junit.Test

class OnlineMediaTest {
    private class Stream(var value: Int, val max: Int = 20) : PlayerSystemVolume {
        override fun read() = SystemMediaVolume(value, 0, max)
        override fun setIndex(index: Int) { this.value = index }
    }

    @Test fun androidVolumeIsNotAttenuatedTwiceAndBoostResetsOnKeyPress() {
        val stream = Stream(6)
        val controller = PlayerVolumeController(stream)
        fun gain() = OnlineGain(controller.refresh(), PlayerUsbVolumeMode.SOFTWARE, muted = false)
        assertEquals(30, gain().volume.percent)
        assertEquals(100.0, gain().mpv(OnlineRoute.MPV, null), 0.0001)
        assertEquals(PlayerVolumePolicy.mpvVolume(30), gain().mpv(OnlineRoute.USB, null), 0.0001)
        controller.setVolume(160)
        assertEquals(20, stream.value)
        assertEquals(PlayerVolumePolicy.mpvVolume(160), gain().mpv(OnlineRoute.MPV, null), 0.0001)
        assertEquals(100.0, gain().mpv(OnlineRoute.USB, null), 0.0001)
        stream.value = 10
        assertEquals(50, gain().volume.percent)
        assertEquals(100.0, gain().mpv(OnlineRoute.MPV, null), 0.0001)
    }

    @Test fun usbUsesConfirmedDacLevelAndFallsBackToSoftwareWhenMissing() {
        val settings = PlayerVolumeController(Stream(5))
        val gain = OnlineGain(settings.snapshot, PlayerUsbVolumeMode.HARDWARE, false)
        assertEquals(PlayerVolumePolicy.mpvVolume(25), gain.mpv(OnlineRoute.USB, null), .0001)
        assertEquals(100.0, gain.mpv(OnlineRoute.USB, 20), .0001)
        assertEquals(0.0, gain.mpv(OnlineRoute.USB, 0), .0001)
        assertEquals(100.0, gain.copy(mode = PlayerUsbVolumeMode.FIXED).mpv(OnlineRoute.USB, null), .0001)
        assertEquals(0.0, gain.copy(muted = true).mpv(OnlineRoute.USB, 40), .0001)
        assertEquals(0.0, gain.copy(muted = true).mpv(OnlineRoute.MPV, null), .0001)
    }

    @Test fun transportMessagesAreBoundedAndContainNoRemotePlaybackCommands() {
        val live = requireNotNull(OnlineMedia.parse("""media:{"id":2,"playing":true,"duration":-8,"pos":6000,"speed":80}"""))
        assertEquals(0L, live.durationMs)
        assertEquals(6000L, live.positionMs)
        assertEquals(1f, live.speed)
        val ended = requireNotNull(OnlineMedia.parse("""media:{"id":4,"playing":true,"ended":true,"title":"Song\n1","duration":2200,"pos":6000}"""))
        assertEquals("Song1", ended.title)
        assertFalse(ended.playing)
        assertEquals(2200L, ended.positionMs)
        assertNull(OnlineMedia.parse("media:".plus("x".repeat(3100))))
        assertNull(OnlineMedia.parse("media:{not-json}"))
        assertNull(OnlineMedia.parse("play"))
    }
}
