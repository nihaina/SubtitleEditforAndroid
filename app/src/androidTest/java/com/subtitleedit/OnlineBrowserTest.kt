package com.subtitleedit

import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import com.subtitleedit.mpv.MPVLib
import com.subtitleedit.online.OnlineNavigation
import com.subtitleedit.online.OnlineRoute
import com.subtitleedit.online.OnlineSignal
import com.subtitleedit.player.hasAudioOutput
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun connectedOnlineDac(): Boolean {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val manager = context.getSystemService(android.hardware.usb.UsbManager::class.java)
    return manager?.deviceList?.values?.any { it.hasAudioOutput() } == true
}

@RunWith(AndroidJUnit4::class)
class OnlineBrowserTest {
    // These assertions deliberately exercise real layouts, not just page load
    // completion. Streaming and signed-in accounts are not required.
    @Test fun publicSiteLayouts() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineSites") == "true")
        val checks = listOf(
            OnlineNavigation.NETEASE to """
                const frame = document.querySelector('#g_iframe');
                const bar = document.querySelector('.m-playbar')?.getBoundingClientRect();
                return frame?.clientHeight > 100 && frame.contentDocument?.links.length > 0 &&
                    bar?.height > 0 && bar.top < innerHeight - 20;
            """,
            OnlineNavigation.QQ to "return document.querySelectorAll('a[href*=song]').length > 0;",
            OnlineNavigation.QQ_PLAYER to "return document.querySelector('.player__ft')?.clientHeight > 0;",
            OnlineNavigation.BILIBILI to """
                const label = document.createElement('span');
                label.style.fontSize = '4vw';
                document.body.appendChild(label);
                const font = parseFloat(getComputedStyle(label).fontSize);
                label.remove();
                return font > 0 && document.querySelectorAll('a[href*="/video/"]').length > 0;
            """
        )
        ActivityScenario.launch(OnlineBrowserActivity::class.java).use { scenario ->
            for ((url, check) in checks) {
                scenario.onActivity {
                    it.browser.volume.setMuted(true)
                    it.browser.select(OnlineRoute.MPV)
                    it.browser.open(url)
                }
                await(20000) {
                    var rendered = false
                    val latch = CountDownLatch(1)
                    scenario.onActivity { activity ->
                        activity.browser.view!!.evaluateJavascript("(() => { $check })()") {
                            rendered = it == "true" && activity.browser.bridgeReady
                            latch.countDown()
                        }
                    }
                    latch.await(2, TimeUnit.SECONDS) && rendered
                }
                Log.i("OnlineSites", "$url rendered")
                scenario.onActivity { it.browser.close() }
            }
        }
    }

    @Test fun localMediaReachesMpvWithoutAudiblePlayback() = checkRoute(OnlineRoute.MPV)

    @Test fun localMediaReachesAuthorizedDac() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineUsb") == "true")
        checkRoute(OnlineRoute.USB)
    }

    @Test fun remoteAudioOutsideDocumentReachesMpv() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineNetwork") == "true")
        checkRoute(OnlineRoute.MPV, remote = true)
    }

    @Test fun publicAudioPageReachesAuthorizedDac() {
        val options = InstrumentationRegistry.getArguments()
        assumeTrue(options.getString("onlineNetwork") == "true" && options.getString("onlineUsb") == "true")
        checkRoute(OnlineRoute.USB, publicPage = true)
    }

    @Test fun videoSyncOnSystemOutput() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineVideo") == "true")
        checkRoute(OnlineRoute.MPV, probe = true)
    }

    @Test fun videoSyncOnAuthorizedDac() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("onlineVideo") == "true" && args.getString("onlineUsb") == "true")
        checkRoute(OnlineRoute.USB, probe = true)
    }

    private fun checkRoute(
        route: OnlineRoute,
        remote: Boolean = false,
        publicPage: Boolean = false,
        probe: Boolean = false,
    ) {
        if (route == OnlineRoute.USB) assumeTrue("An attached USB audio device is required", connectedOnlineDac())
        // Generated 18 s H.264/AAC clip with a white frame group and a quiet tone each second.
        // Both video tests are muted. Compare frame timestamps to the mpv playout clock.

        val movie = if (probe) InstrumentationRegistry.getInstrumentation().context.assets.open("online-sync-check.mp4")
            .use { android.util.Base64.encodeToString(it.readBytes(), android.util.Base64.NO_WRAP) } else ""
        ActivityScenario.launch(OnlineBrowserActivity::class.java).use { scenario ->
            var supported = false
            scenario.onActivity {
                assertNull(it.browser.view)
                supported = it.browser.supportsCapture
            }
            assumeTrue(supported)
            scenario.onActivity {
                it.browser.volume.setMuted(true)
                if (route == OnlineRoute.USB) it.browser.select(route)
                it.browser.open(if (publicPage) "https://www.w3schools.com/html/html5_audio.asp" else OnlineNavigation.TEST_URL)
            }
            await(if (publicPage) 35000 else 8000) {
                var ready = false
                scenario.onActivity {
                    ready = it.browser.progress == 100 && (it.browser.view?.width ?: 0) > 0 &&
                        (route == OnlineRoute.MPV || it.browser.bridgeReady)
                }
                ready
            }
            if (route == OnlineRoute.MPV) {
                scenario.onActivity { it.browser.select(route) }
                await(8000) {
                    var installed = false
                    scenario.onActivity { installed = it.browser.bridgeReady }
                    installed
                }
            }
            val gotCoords = CountDownLatch(1)
            var x = 0f
            var y = 0f
            scenario.onActivity { activity ->
                val web = requireNotNull(activity.browser.view)
                assertTrue(WebViewCompat.isAudioMuted(web))
                val offset = IntArray(2)
                web.getLocationOnScreen(offset)
                web.evaluateJavascript("""
                    (() => {
                      if ($publicPage) {
                        const clip = document.querySelector('audio');
                        if (!clip || !clip.querySelector('source[src="horse.ogg"]')) return -1;
                        clip.loop = true;
                        // Use a real touch to start the page's native player without hitting ads or links.
                        const start = document.createElement('button');
                        start.style = "position:fixed;inset:40% 0;width:100%;z-index:2147483647";
                        start.textContent = "播放网页音频测试";
                        start.onclick = () => clip.play();
                        document.body.appendChild(start);
                        return document.elementFromPoint(innerWidth/2, innerHeight/2) === start ? 0.5 : -1;
                      }
                      const el = document.querySelector('button'); el.scrollIntoView({block:'center'});
                      if ($probe) {
                        const video = document.createElement('video');
                        video.style = 'width:100%;height:130px';
                        video.src = 'data:video/mp4;base64,$movie';
                        document.querySelector('audio').replaceWith(video);
                        const onframe = (now,meta) => { window.lastFrame=meta.mediaTime; video.requestVideoFrameCallback(onframe); };
                        video.requestVideoFrameCallback(onframe);
                        window.testAudio=video;
                        el.onclick=()=>video.play();
                      }
                      if ($remote) {
                        const remote = new Audio();
                        remote.crossOrigin = 'anonymous';
                        remote.loop = true;
                        remote.src = 'https://developer.mozilla.org/shared-assets/audio/t-rex-roar.mp3';
                        el.onclick = () => remote.play();
                        window.testAudio = remote;
                      }
                      const b = el.getBoundingClientRect(); return (b.y+b.height/2)/innerHeight; })()
                """.trimIndent()) {
                    x = offset[0] + web.width / 2f
                    y = offset[1] + web.height * (it.toFloatOrNull() ?: -1f)
                    gotCoords.countDown()
                }
            }
            assertTrue(gotCoords.await(5, TimeUnit.SECONDS))
            assertTrue(y > 0)
            SystemClock.sleep(200)
            val clock = SystemClock.uptimeMillis()
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
                val event = MotionEvent.obtain(clock, SystemClock.uptimeMillis(), action, x, y, 0)
                InstrumentationRegistry.getInstrumentation().sendPointerSync(event)
                event.recycle()
            }
            var last = OnlineSignal()
            await(if (route == OnlineRoute.USB) 45000 else if (remote) 25000 else 12000) {
                scenario.onActivity { last = it.browser.signal }
                Log.i("OnlineTest", last.toString())
                last.hasSignal && last.blocks >= (if (route == OnlineRoute.USB) 500 else 120) && last.output.isNotEmpty()
            }
            if (route == OnlineRoute.USB) assertEquals("android-usb", last.output)
            else assertTrue(last.output == "audiotrack" || last.output == "opensles")
            assertTrue(last.sampleRate > 0)
            assertEquals("PCM packets dropped on $route", 0L, last.dropped)
            if (!remote && !publicPage) {
                val lag = mutableListOf<Int>()
                repeat(if (probe) 32 else 15) {
                    val result = CountDownLatch(1)
                    scenario.onActivity { activity ->
                        activity.browser.view!!.evaluateJavascript(if (probe) "window.lastFrame" else "document.querySelector('audio').currentTime") { value ->
                            val seconds = value.toDoubleOrNull()
                            val pts = MPVLib.getPropertyDouble("audio-pts")
                            if (seconds != null && pts != null) lag.add(((seconds - pts) * 1000).toInt())
                            result.countDown()
                        }
                    }
                    assertTrue(result.await(2, TimeUnit.SECONDS))
                    SystemClock.sleep(if (probe) 241 else 117)
                }
                assertTrue(lag.size >= 10)
                val median = lag.sorted()[lag.size / 2]
                Log.i("OnlineLag", "$route video=$probe web vs mpv audio-pts ms=$lag median=$median")
                if (probe) assertTrue("Video clock offset: $median ms", median in -250..250)
                scenario.onActivity { last = it.browser.signal }
                assertEquals("PCM packets dropped on $route", 0L, last.dropped)
            }
            if (route == OnlineRoute.MPV) {
                scenario.onActivity {
                    it.browser.view!!.evaluateJavascript("(window.testAudio || document.querySelector('audio')).pause()", null)
                }
                await(4000) {
                    scenario.onActivity { last = it.browser.signal }
                    last.message == "已暂停"
                }
            }
            scenario.onActivity {
                if (publicPage) it.browser.close() else it.browser.back()
                assertNull(it.browser.view)
                assertEquals(OnlineSignal(), it.browser.signal)
            }
        }
    }

    private fun await(timeout: Long, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < end) {
            if (done()) return
            SystemClock.sleep(300)
        }
        fail("Timed out waiting for online audio")
    }
}
