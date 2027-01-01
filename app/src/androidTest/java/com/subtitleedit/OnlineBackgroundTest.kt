package com.subtitleedit

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import com.subtitleedit.online.*
import com.subtitleedit.player.PlayerMediaNotifications
import com.subtitleedit.player.PlayerOutputHandoff
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerViewModel
import com.subtitleedit.player.PlayerTrack
import com.subtitleedit.player.PlayerLibraryWriter
import com.subtitleedit.player.MainPlayerSessionStore
import com.subtitleedit.library.MediaLibraryRepository
import kotlinx.coroutines.runBlocking
import com.subtitleedit.mpv.MPVLib
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises the actual directory host, not a mock playback activity. */
@RunWith(AndroidJUnit4::class)
class OnlineBackgroundTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var host: MainActivity
    private val session get() = host.online
    private val browser get() = requireNotNull(session.browser)

    private fun snapshot(tag: String, name: String) {
        if (InstrumentationRegistry.getArguments().getString("onlinePreview") != "true") return
        compose.waitForIdle()
        val image = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        java.io.File(host.cacheDir, "online-$name.png").outputStream().use {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it)
        }
    }

    private fun waitFor(label: String, limit: Long = 9000L, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + limit
        while (SystemClock.elapsedRealtime() < end) {
            compose.mainClock.advanceTimeByFrame()
            if (compose.runOnUiThread(condition)) return
            SystemClock.sleep(100)
        }
        fail("Timed out: $label. " + compose.runOnUiThread {
            "visible=${session.visible}, width=${browser.view?.width}, progress=${browser.progress}, connected=${session.browser?.bridgeReady}, " +
                "playing=${session.state?.playing}, pos=${session.state?.positionMs}, signal=${session.browser?.signal}"
        })
    }

    private fun js(code: String): String {
        var value = ""
        val done = CountDownLatch(1)
        compose.runOnUiThread { requireNotNull(browser.view).evaluateJavascript(code) { value = it; done.countDown() } }
        assertTrue(done.await(3, TimeUnit.SECONDS))
        return value
    }

    private fun click() {
        val web = compose.runOnUiThread { requireNotNull(browser.view) }
        val position = js("""
            (() => {
              const start = document.querySelector('button');
              start.scrollIntoView({block:'center'});
              const rect = start.getBoundingClientRect();
              return (rect.top + rect.height/2) / innerHeight;
            })()
        """.trimIndent()).toFloat()
        val ready = CountDownLatch(1)
        compose.runOnUiThread {
            web.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) = ready.countDown()
            })
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            compose.runOnUiThread {
                val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                    web.width * 0.5f, web.height * position, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { web.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            SystemClock.sleep(80)
        }
    }

    private fun scenario(route: OnlineRoute, block: (ActivityScenario<MainActivity>) -> Unit) {
        assumeTrue(instrumentation.targetContext.packageName.endsWith(".ci"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            scenario.onActivity {
                host = it
                session.show()
                browser.volume.setMuted(true)
                browser.select(route)
                browser.open(OnlineNavigation.TEST_URL)
            }
            compose.waitForIdle()
            waitFor("online page") { browser.bridgeReady && browser.progress == 100 }
            try { block(scenario) } finally {
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { session.stop() }
            }
        }
    }

    @Test fun idleDocumentSurvivesExitAndReentry() = scenario(OnlineRoute.MPV) {
        val first = compose.runOnUiThread { browser.view }
        js("document.body.dataset.marker = 'retained'")
        compose.runOnUiThread { host.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertFalse(PlayerOutputHandoff.hasExclusiveOwner)
        assertNull(session.state)
        compose.onNodeWithTag("directory-online").performClick()
        compose.waitForIdle()
        assertSame(first, browser.view)
        assertEquals("\"retained\"", js("document.body.dataset.marker"))
        click()
        waitFor("resumed mpv") { browser.signal.hasSignal }
    }

    @Test fun audioPlaysWhenHiddenAndControlledByNotification() = scenario(OnlineRoute.MPV) { scenario ->
        val initial = compose.runOnUiThread { browser.view }
        js("document.querySelector('audio').loop = true; document.title='本地后台播放验证'")
        click()
        waitFor("audio started") { browser.signal.hasSignal && browser.signal.blocks > 50 && session.state?.playing == true }
        val id = requireNotNull(PlayerMediaNotifications.state.value).sessionId
        val start = compose.runOnUiThread { browser.signal.blocks }
        compose.onNodeWithContentDescription("收起在线模式").performClick()
        waitFor("hide from browser UI") { !session.visible }
        compose.onNodeWithTag("mini-player").assertIsDisplayed()
        waitFor("hidden source still producing audio") { browser.signal.blocks > start + 130 }
        snapshot("mini-player", "dock")
        compose.onNodeWithTag("mini-player-play-pause").performClick()
        waitFor("pause via mini") { !session.state!!.playing }
        compose.runOnUiThread {
            PlayerMediaNotifications.dispatch(id, "seek", 2500)
            PlayerMediaNotifications.dispatch(id, PlayerMediaNotifications.ACTION_PLAY)
        }
        waitFor("play via notification") { session.state?.playing == true && session.state!!.positionMs >= 2500 }
        val before = compose.runOnUiThread { browser.signal.blocks }
        scenario.moveToState(Lifecycle.State.CREATED)
        SystemClock.sleep(2500)
        val after = compose.runOnUiThread { browser.signal.blocks }
        Log.i("OnlineBackground", "PCM before=$before after=$after")
        assertTrue("PCM stalled on stop $before -> $after", after > before + 90)
        scenario.moveToState(Lifecycle.State.RESUMED)
        val open = Intent(host, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(PlayerMediaNotifications.EXTRA_OPEN_PLAYER, true)
        compose.runOnUiThread { host.startActivity(open) }
        waitFor("open from notification") { session.expanded }
        compose.onNodeWithTag("online-player").assertIsDisplayed()
        snapshot("online-player", "expanded")
        compose.onNodeWithContentDescription("返回网页").performClick()
        waitFor("return to online") { session.visible }
        assertSame(initial, browser.view)
        assertTrue(browser.bridgeReady)
        compose.runOnUiThread {
            session.hide()
            PlayerMediaNotifications.dispatch(id, PlayerMediaNotifications.ACTION_STOP)
        }
        waitFor("release online") { session.state == null && !PlayerOutputHandoff.hasExclusiveOwner }
        assertFalse(PlayerMediaNotifications.state.value?.sessionId == id)
    }

    @Test fun handingMpvToALocalPlayerKeepsThePageAndInvalidatesOldControls() = scenario(OnlineRoute.MPV) {
        val initial = compose.runOnUiThread { browser.view }
        click()
        waitFor("mpv started") { browser.signal.hasSignal && session.state?.playing == true }
        val old = requireNotNull(PlayerMediaNotifications.state.value).sessionId
        compose.runOnUiThread {
            session.hide()
            PlayerOutputHandoff.beforeLocalPlayback()
            assertFalse(PlayerOutputHandoff.hasExclusiveOwner)
            assertNull(session.state)
            assertEquals("", browser.signal.output)
            assertSame(initial, browser.view)
            session.show()
        }
        waitFor("previous session paused") { session.state?.playing != true }
        compose.waitForIdle()
        assertEquals("true", js("document.querySelector('audio').paused"))
        click()
        waitFor("web can reclaim mpv") { browser.signal.hasSignal && session.state?.playing == true }
        compose.runOnUiThread {
            assertNotEquals(old, PlayerMediaNotifications.state.value?.sessionId)
            PlayerMediaNotifications.dispatch(old, PlayerMediaNotifications.ACTION_STOP)
            assertTrue(session.state?.playing == true)
        }
    }

    @Test fun naturalEndReleasesTheSessionButPreservesTheWebPage() = scenario(OnlineRoute.MPV) {
        val first = browser.view
        click()
        waitFor("started") { browser.signal.hasSignal && session.state?.playing == true }
        val id = requireNotNull(PlayerMediaNotifications.state.value).sessionId
        compose.runOnUiThread { session.hide(); browser.seek(11300L) }
        waitFor("release on end") { session.state == null && !PlayerOutputHandoff.hasExclusiveOwner }
        assertNotEquals(id, PlayerMediaNotifications.state.value?.sessionId)
        assertEquals("", browser.signal.output)
        compose.runOnUiThread { session.show() }
        assertSame(first, browser.view)
        assertEquals(OnlineNavigation.TEST_URL, browser.url)
    }

    @Test fun directHandoffToLocalAudioAndBackWithoutASecondMpv() {
        val app = instrumentation.targetContext
        assumeTrue(app.packageName.endsWith(".ci"))
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineLocal") == "true")
        val library = MediaLibraryRepository.getInstance(app)
        val stored = MainPlayerSessionStore(app)
        assumeTrue("Requires an empty isolated queue", stored.read() == null && library.getCurrentQueue().first.isEmpty())
        val preferences = PlayerPreferences.getInstance(app)
        val enabled = preferences.playerModeEnabled
        val usb = preferences.usbExclusiveEnabled
        val file = java.io.File.createTempFile("online-silent-", ".wav", app.cacheDir)
        try {
            preferences.playerModeEnabled = true
            preferences.usbExclusiveEnabled = false
            file.outputStream().use { out ->
                val bytes = 48000 * 8 * 12
                val header = OnlinePcmFormat.wavHeader(48000)
                java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .putInt(4, bytes + 36).putInt(40, bytes)
                out.write(header)
                out.write(ByteArray(bytes))
            }
            scenario(OnlineRoute.MPV) {
                click()
                waitFor("website plays") { browser.signal.hasSignal && session.state?.playing == true }
                val web = browser.view
                val player = compose.runOnUiThread { ViewModelProvider(host)[PlayerViewModel::class.java] }
                compose.runOnUiThread {
                    session.hide()
                    assertTrue(player.outputSuspended.value)
                    player.openQueue(listOf(PlayerTrack(file.path, file.name, false)), 0)
                }
                waitFor("local audio reclaims output", 12000) {
                    !player.outputSuspended.value && player.state.value.ready && player.state.value.positionMs > 300
                }
                compose.runOnUiThread {
                    assertNull(session.state)
                    assertEquals(file.path, player.state.value.currentTrack?.path)
                    assertEquals(file.path, PlayerMediaNotifications.state.value?.track?.path)
                    session.show()
                    assertTrue(player.outputSuspended.value)
                    assertSame(web, browser.view)
                }
                compose.waitForIdle()
                click()
                waitFor("online resumes") { browser.signal.hasSignal && session.state?.playing == true }
                compose.runOnUiThread { session.hide(); session.stop() }
                waitFor("local queue preserved paused") {
                    !player.outputSuspended.value && player.state.value.ready && !player.state.value.playing
                }
                compose.runOnUiThread {
                    assertEquals(file.path, player.state.value.currentTrack?.path)
                    player.closeSession()
                }
            }
        } finally {
            preferences.usbExclusiveEnabled = usb
            preferences.playerModeEnabled = enabled
            runBlocking {
                PlayerLibraryWriter.execute {
                    library.removePlaybackHistory(file.path)
                    if (library.getCurrentQueue().first.all { it.path == file.path }) library.saveCurrentQueue(emptyList(), 0)
                }
            }
            if (stored.read()?.paths == listOf(file.path)) stored.clear()
            file.delete()
        }
    }

    @Test fun authorizedUsbBackgroundRetainsDac() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineUsb") == "true" && connectedOnlineDac())
        scenario(OnlineRoute.USB) { scenario ->
            js("document.querySelector('audio').loop=true")
            click()
            waitFor("authorized DAC", 40000) { browser.signal.hasSignal && browser.signal.output == "android-usb" }
            compose.runOnUiThread { session.hide() }
            waitFor("foreground USB") { PlayerMediaNotifications.state.value?.usbDirect == true }
            val before = browser.signal.blocks
            scenario.moveToState(Lifecycle.State.CREATED)
            SystemClock.sleep(2500)
            val after = browser.signal.blocks
            Log.i("OnlineBackground", "USB silent PCM before=$before after=$after")
            assertTrue(after > before + 100)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.runOnUiThread { session.stop() }
            assertNull(session.state)
            assertFalse(PlayerOutputHandoff.hasExclusiveOwner)
        }
    }

    @Test fun sustainedPlaybackAfterMovingTaskToBackground() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineSustained") == "true")
        scenario(OnlineRoute.MPV) { scenario ->
            js("document.querySelector('audio').loop = true")
            click()
            waitFor("audio with PCM") { browser.signal.hasSignal && browser.signal.blocks > 100 }
            compose.runOnUiThread { session.hide() }
            val start = SystemClock.elapsedRealtime()
            val playerClock = requireNotNull(MPVLib.getPropertyDouble("audio-pts"))
            val before = browser.signal.blocks
            val token = requireNotNull(PlayerMediaNotifications.state.value).sessionId
            scenario.moveToState(Lifecycle.State.CREATED)
            repeat(8) {
                SystemClock.sleep(5000)
                val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
                val played = requireNotNull(MPVLib.getPropertyDouble("audio-pts")) - playerClock
                val status = compose.runOnUiThread { browser.signal }
                val count = status.blocks - before
                Log.i("OnlineBackground", "background time=$seconds mpv=$played blocks=$count dropped=${status.dropped}")
                assertTrue("player stalled after $seconds seconds", played > seconds * .90)
                assertTrue("pipeline stalled after $seconds seconds", count > 110 * seconds)
                assertEquals(token, PlayerMediaNotifications.state.value?.sessionId)
                assertTrue(PlayerMediaNotifications.state.value?.playing == true)
            }
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.runOnUiThread { session.stop() }
        }
    }

    @Test fun videoFrameSurvivesDockExpandAndReturnToBrowser() = scenario(OnlineRoute.MPV) {
        val movie = instrumentation.context.assets.open("online-sync-check.mp4")
            .use { android.util.Base64.encodeToString(it.readBytes(), android.util.Base64.NO_WRAP) }
        js("""
             (() => {
               const v = document.createElement("video");
               v.loop = true;
               v.style = 'width:90%;height:140px';
               v.src = 'data:video/mp4;base64,$movie';
               document.querySelector('audio').replaceWith(v);
               document.querySelector('button').onclick = () => v.play();
               return true;
             })()
        """.trimIndent())
        click()
        waitFor("video") { session.state?.isVideo == true && browser.signal.hasSignal }
        compose.runOnUiThread { session.hide() }
        compose.onNodeWithTag("mini-player").assertIsDisplayed()
        compose.onNodeWithTag("mini-player").performClick()
        waitFor("video expanded") { session.expanded && browser.staged && session.videoBounds != null }
        assertEquals("\"fixed\"", js("document.querySelector('video').style.position"))
        val old = browser.signal.blocks
        waitFor("video output in expanded sheet") { browser.signal.blocks > old + 80 }
        snapshot("online-player", "screen")
        compose.runOnUiThread { session.show() }
        waitFor("video restored") { !browser.staged }
        assertEquals("\"\"", js("document.querySelector('video').style.position"))
        assertTrue(session.state?.playing == true)
    }

    @Test fun webOriginalAudioControlsStayConnected() = scenario(OnlineRoute.WEB) {
        compose.runOnUiThread { WebViewCompat.setAudioMuted(browser.view!!, true) }
        click()
        waitFor("web original starts") { session.state?.playing == true }
        compose.runOnUiThread { session.hide() }
        waitFor("web original advances") { (session.state?.positionMs ?: 0L) > 1100L }
        compose.runOnUiThread { browser.pause() }
        waitFor("web paused") { session.state?.playing == false }
        assertEquals("", browser.signal.output)
    }
}
