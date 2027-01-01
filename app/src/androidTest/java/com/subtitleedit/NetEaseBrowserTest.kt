package com.subtitleedit

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import com.subtitleedit.online.OnlineRoute
import com.subtitleedit.online.AudioRequestState
import com.subtitleedit.online.AudioCompatibility
import com.subtitleedit.online.audioOrigin
import java.util.concurrent.atomic.AtomicInteger
import com.subtitleedit.online.OnlineNavigation
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin

/** Media is always a generated local tone. The opt-in public site case loads
 * the real homepage and scripts, the other cases also use local HTML.
 */
@RunWith(AndroidJUnit4::class)
class NetEaseBrowserTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun testTone(): ByteArray {
        val n = 48000 * 6
        val buf = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(48000).putInt(96000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(n * 2)
        repeat(n) { buf.putShort((420 * sin(it * 440 * Math.PI / 24000)).toInt().toShort()) }
        return buf.array()
    }

    @Test fun detachedAnonymousAudioDeliversRealSamples() = checkMedia(true)
    @Test fun deniedAnonymousAudioDoesNotFallbackToSpeakers() = checkMedia(false)
    @Test fun sameOriginFrameDeliversRealSamples() = checkMedia(true, frame = true)
    @Test fun audioConstructorHonorsCorsBeforeTheFirstLoad() = checkMedia(true, constructor = true)
    @Test fun unrelatedSiteRetriesSilentCrossOriginMediaOnce() = checkMedia(true, generic = true)
    @Test fun unrelatedSiteRestoresAfterDenial() = checkMedia(false, generic = true)
    @Test fun explicitAnonymousOnOtherHostRunsBeforeSourceAssignment() =
        checkMedia(true, generic = true, constructor = true, policy = AudioCompatibility.ANONYMOUS)
    @Test fun keepOriginalDisablesEvenPresetOnNetEase() =
        checkMedia(true, policy = AudioCompatibility.ORIGINAL)
    @Test fun genericRetryInSameOriginFrame() = checkMedia(true, frame = true, generic = true)
    @Test fun approvedExplicitRequestIsNotRetried() = checkMedia(true, generic = true, explicit = "anonymous")
    @Test fun credentialedMediaIsNeverChangedToAnonymous() =
        checkMedia(true, generic = true, explicit = "use-credentials", policy = AudioCompatibility.ANONYMOUS)
    @Test fun ordinarySameOriginSilenceIsNotAReasonToReload() =
        checkMedia(true, generic = true, sameOrigin = true)
    @Test fun mutedCrossOriginElementIsNotRetried() = checkMedia(true, generic = true, muted = true)
    @Test fun webOriginalNeverInstallsAnonymousLoader() =
        checkMedia(true, generic = true, policy = AudioCompatibility.ANONYMOUS, webOriginal = true)
    @Test fun deniedSingleSourceChildRestoresOriginal() =
        checkMedia(false, generic = true, nested = true)
    @Test fun failureOfBothRequestsStopsAfterOneRecovery() =
        checkMedia(false, generic = true, broken = true, policy = AudioCompatibility.ANONYMOUS)
    @Test fun changingPolicyOnLoadedDocumentRefreshesOnlyThatSite() =
        checkMedia(true, generic = true, verifyRefresh = true)
    @Test fun nextTrackOnVerifiedPlayerAvoidsAnotherSilentIntro() =
        checkMedia(true, generic = true, nextTrack = true)
    @Test fun stalledAnonymousLoadRecoversOriginalRequest() =
        checkMedia(false, generic = true, stalled = true)
    @Test fun retryRestoresCurrentTimeAndPlaybackSpeed() =
        checkMedia(true, generic = true, timeline = true)
    @Test fun delayedFailureRespectsUserPause() =
        checkMedia(false, generic = true, pauseDuringRetry = true)
    @Test fun detachedPlayerStopsWhenItsSourceChangesDuringRetry() =
        checkMedia(false, generic = true, changeDuringRetry = true)

    @Test fun realSiteScriptsWithLocalMediaAndAnonymousHeaders() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineSites") == "true")
        checkMedia(true, publicSite = true)
    }

    private fun checkMedia(
        allowed: Boolean,
        frame: Boolean = false,
        constructor: Boolean = false,
        publicSite: Boolean = false,
        generic: Boolean = false,
        policy: AudioCompatibility? = null,
        explicit: String? = null,
        sameOrigin: Boolean = false,
        muted: Boolean = false,
        webOriginal: Boolean = false,
        nested: Boolean = false,
        broken: Boolean = false,
        verifyRefresh: Boolean = false,
        nextTrack: Boolean = false,
        stalled: Boolean = false,
        timeline: Boolean = false,
        pauseDuringRetry: Boolean = false,
        changeDuringRetry: Boolean = false,
    ) {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        val sound = testTone().apply { if (sameOrigin) fill(0, 44) }
        val fixture = if (generic) "https://player.test/fixture" else "https://music.163.com/online-local-fixture"
        val audio = when {
            sameOrigin -> "https://player.test/tone.wav"
            generic -> "https://cdn.test/tone.wav"
            else -> "https://m701.music.126.net/online-local-fixture.wav"
        }
        val requests = AtomicInteger()
        val pageRequests = AtomicInteger()
        val player = """
            <!doctype html><meta name="viewport" content="width=device-width">
            <title>本地跨域测试</title><button style="position:fixed;inset:0;width:100%">播放</button>
            <script>
              const clip = $constructor ? new Audio('$audio') : new Audio();
              clip.muted = $muted;
              window.plays = [];
              clip.addEventListener('playing', () => window.plays.push([clip.currentTime,clip.playbackRate,
                  clip.seekable.length ? clip.seekable.end(0) : null,clip.duration]));
              if (${explicit != null}) clip.crossOrigin = '$explicit';
              window.initialMode = clip.crossOrigin;
              if ($frame) document.body.append(clip);
              const other = new Audio();
              other.crossOrigin='use-credentials';
              other.src = '';
              document.querySelector('button').onclick = () => {
                if ($nested) {
                  const source = document.createElement('source');
                  source.src = '$audio';
                  clip.appendChild(source);
                } else if ($frame) clip.setAttribute("src", "$audio");
                else if (!$constructor) clip.src = '$audio';
                window.initialMode = clip.crossOrigin;
                if ($timeline) {
                  clip.currentTime = 1.5;
                  clip.playbackRate = 1.25;
                }
                clip.play().catch(() => {});
              };
            </script>
        """.trimIndent()
        val page = if (frame) """<!doctype html><meta name="viewport" content="width=device-width">
            <iframe style="position:fixed;inset:0;width:100%;height:100%" src="$fixture/frame"></iframe>""" else player
        ActivityScenario.launch(OnlineBrowserActivity::class.java).use { scenario ->
            lateinit var host: OnlineBrowserActivity
            lateinit var web: WebView
            scenario.onActivity {
                host = it
                val b = it.browser
                b.volume.setMuted(true)
                b.select(if (webOriginal) OnlineRoute.WEB else OnlineRoute.MPV)
                if (b.tabs.supportsPrivate) b.tabs.newTab(isPrivate = true)
                if (policy != null) {
                    assumeTrue(b.isPrivate)
                    b.setSiteCompatibility(requireNotNull(audioOrigin(fixture)), policy)
                }
                b.open(if (publicSite) OnlineNavigation.NETEASE else fixture)
                web = requireNotNull(b.view)
                if (webOriginal) androidx.webkit.WebViewCompat.setAudioMuted(web, true)
                val original = web.webViewClient
                web.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        if (!publicSite && request.url.toString() == fixture) {
                            pageRequests.incrementAndGet()
                            return WebResourceResponse("text/html", "utf-8", 200, "OK",
                                mapOf("Cache-Control" to "no-store"), page.byteInputStream())
                        }
                        if (frame && request.url.toString() == "$fixture/frame") {
                            return WebResourceResponse("text/html", "utf-8", player.byteInputStream())
                        }
                        if (request.url.toString() == audio || nextTrack && request.url.toString() == "$audio?next") {
                            val count = requests.incrementAndGet()
                            if (stalled && count == 2) SystemClock.sleep(9500)
                            if ((pauseDuringRetry || changeDuringRetry) && count == 2) SystemClock.sleep(1500)
                            if (broken) return WebResourceResponse("audio/wav", null, 404, "Missing",
                                mapOf("Cache-Control" to "no-store"), "".byteInputStream())
                            val headers = mutableMapOf("Cache-Control" to "no-store", "Content-Length" to sound.size.toString())
                            if (explicit == "use-credentials") {
                                headers["Access-Control-Allow-Origin"] = "https://player.test"
                                headers["Access-Control-Allow-Credentials"] = "true"
                            } else if (allowed) headers["Access-Control-Allow-Origin"] = "*"
                            if (timeline) {
                                headers["Accept-Ranges"] = "bytes"
                                val range = request.requestHeaders.entries.firstOrNull { it.key.equals("range", true) }?.value
                                val start = range?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull()
                                if (start != null && start in sound.indices) {
                                    headers["Content-Range"] = "bytes $start-${sound.lastIndex}/${sound.size}"
                                    headers["Content-Length"] = (sound.size - start).toString()
                                    return WebResourceResponse("audio/wav", null, 206, "Partial Content", headers,
                                        sound.inputStream(start, sound.size - start))
                                }
                            }
                            return WebResourceResponse("audio/wav", null, 200, "OK", headers, sound.inputStream())
                        }
                        if (publicSite) return original.shouldInterceptRequest(view, request)
                        return WebResourceResponse("text/plain", "utf-8", 404, "Missing", emptyMap(), "".byteInputStream())
                    }
                    override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) =
                        original.onPageStarted(view, url, icon)
                    override fun onPageFinished(view: WebView, url: String) = original.onPageFinished(view, url)
                    override fun onPageCommitVisible(view: WebView, url: String) = original.onPageCommitVisible(view, url)
                }
            }
            compose.waitUntil(if (publicSite) 30000 else 8000) {
                compose.runOnUiThread { host.browser.bridgeReady && web.progress == 100 }
            }
            fun js(code: String): String {
                val done = CountDownLatch(1)
                var result = ""
                compose.runOnUiThread {
                    web.evaluateJavascript(if (frame) "frames[0].eval('$code')" else code) { result = it; done.countDown() }
                }
                assertTrue(done.await(3, TimeUnit.SECONDS))
                return result
            }
            if (verifyRefresh) {
                val site = requireNotNull(audioOrigin(fixture))
                val b = host.browser
                compose.runOnUiThread {
                    b.setSiteCompatibility("https://different.test", AudioCompatibility.ORIGINAL)
                    b.setSiteCompatibility(site, AudioCompatibility.AUTO)
                }
                compose.waitForIdle()
                assertEquals(1, pageRequests.get())
                compose.runOnUiThread { b.setSiteCompatibility(site, AudioCompatibility.ANONYMOUS) }
                compose.waitUntil(10000) { compose.runOnUiThread { pageRequests.get() == 2 && b.bridgeReady && b.progress == 100 } }
                assertEquals("true", js("(() => { const a=new Audio(); a.src='https://cdn.test/check'; return a.crossOrigin==='anonymous' })()"))
                compose.runOnUiThread { b.setSiteCompatibility(site, null) }
                compose.waitUntil(10000) { compose.runOnUiThread { pageRequests.get() == 3 && b.bridgeReady && b.progress == 100 } }
                assertEquals("true", js("(() => { const a=new Audio(); a.src='https://cdn.test/check'; return a.crossOrigin===null })()"))
                assertEquals(OnlineRoute.MPV, b.route)
            }
            if (publicSite) {
                assertEquals("true", js("""
                    (() => {
                      if (location.hostname !== "music.163.com") return false;
                      window.clip = new Audio();
                      const test = document.createElement('button');
                      test.textContent = '本地音频验证';
                      test.style = 'position:fixed;inset:30% 0;width:100%;z-index:2147483647';
                      test.onclick = () => {
                        window.clip.src='$audio';
                        window.clip.play().then(() => window.testResult='playing', error => window.testResult=error.name);
                      };
                      document.body.append(test);
                      return document.elementFromPoint(innerWidth/2, innerHeight/2) === test;
                    })()
                """.trimIndent()))
            } else assertEquals("\"use-credentials\"", js("other.crossOrigin"))
            assertEquals("true", js("clip instanceof HTMLAudioElement"))
            val frameReady = CountDownLatch(1)
            compose.runOnUiThread {
                web.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) = frameReady.countDown()
                })
            }
            assertTrue(frameReady.await(5, TimeUnit.SECONDS))
            val start = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                compose.runOnUiThread {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                        web.width / 2f, web.height / 2f, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { web.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                SystemClock.sleep(100)
            }
            if (publicSite) {
                SystemClock.sleep(700)
                Log.i("OnlineNetEase", "current test player " + js("""
                   [clip.src === '$audio', clip.error?.code, clip.paused, clip.crossOrigin, window.testResult,
                   document.elementFromPoint(innerWidth/2,innerHeight/2)?.tagName, location.hostname]
                """.trimIndent()))
            }
            if (generic && policy == null && explicit == null) assertEquals("null", js("window.initialMode"))
            if (pauseDuringRetry || changeDuringRetry) {
                compose.waitUntil(4000) { requests.get() == 2 }
                if (pauseDuringRetry) {
                    js("clip.pause()")
                } else {
                    js("clip.src = 'blob:https://player.test/other'")
                }
                SystemClock.sleep(2300)
                assertEquals("true", js("clip.paused && clip.crossOrigin === null"))
                assertEquals("1", js("window.plays.length"))
                assertEquals(if (pauseDuringRetry) 3 else 2, requests.get())
                assertFalse(host.browser.signal.hasSignal)
            } else if (broken) {
                compose.waitUntil(6000) { host.browser.signal.request == AudioRequestState.FAILED }
                assertFalse(host.browser.signal.hasSignal)
                assertEquals(2, requests.get())
            } else if (webOriginal || muted || sameOrigin) {
                compose.waitUntil(5000) { js("clip.currentTime > 1.3") == "true" }
                assertEquals("null", js("clip.crossOrigin"))
                assertEquals(1, requests.get())
                assertFalse(host.browser.signal.hasSignal)
                if (webOriginal) assertEquals(0L, host.browser.signal.blocks)
            } else if (explicit != null) {
                compose.waitUntil(4500) { host.browser.signal.hasSignal && host.browser.signal.blocks > 100 }
                assertEquals("\"$explicit\"", js("clip.crossOrigin"))
                assertEquals(AudioRequestState.NORMAL, host.browser.signal.request)
                assertEquals(1, requests.get())
            } else if (policy == AudioCompatibility.ORIGINAL) {
                compose.waitUntil(5000) { js("clip.currentTime > 1.25") == "true" }
                assertEquals("null", js("clip.crossOrigin"))
                assertEquals(AudioRequestState.ORIGINAL, host.browser.signal.request)
                assertEquals(1, requests.get())
                assertFalse(host.browser.signal.hasSignal)
            } else if (allowed) {
                compose.waitUntil(6000) { compose.runOnUiThread {
                    val status = host.browser.signal
                    status.hasSignal && status.blocks > 100 && status.output.isNotEmpty()
                } }
                assertEquals("\"anonymous\"", js("clip.crossOrigin"))
                if (policy == AudioCompatibility.ANONYMOUS) assertEquals("\"anonymous\"", js("window.initialMode"))
                assertEquals(AudioRequestState.ANONYMOUS, host.browser.signal.request)
                if (generic && policy == null && !timeline) assertEquals(2, requests.get())
                assertEquals(0L, host.browser.signal.dropped)
                if (timeline) {
                    val history = js("window.plays")
                    Log.i("OnlineNetEase", "seekable source plays=$history")
                    assertEquals(history, "true", js("clip.currentTime >= 2 && clip.playbackRate === 1.25"))
                    assertEquals(history, "true", js("window.plays.length >= 2 && window.plays[0][0] >= 1.4 && window.plays.at(-1)[0] >= 2"))
                }
                if (nextTrack) {
                    assertEquals("true", js("""
                        (() => {
                          const other = new Audio('$audio?separate');
                          const unchanged = other.crossOrigin == null;
                          clip.src = '$audio?next';
                          clip.play().catch(() => {});
                          return clip.crossOrigin === 'anonymous' && unchanged;
                        })()
                    """.trimIndent()))
                    compose.waitUntil(5000) { js("clip.currentTime > 1.0") == "true" }
                    assertEquals(3, requests.get())
                    assertTrue(host.browser.signal.hasSignal)
                }
                if (generic && !frame) {
                    // Reusing an element for another origin must not leak an injected attribute.
                    assertEquals("null", js("clip.pause(); clip.src = 'blob:https://player.test/unused'; clip.crossOrigin"))
                }
            } else {
                compose.waitUntil(if (stalled) 16000 else 6000) { host.browser.signal.request == AudioRequestState.RESTORED }
                assertEquals("true", js("!clip.error && !clip.hasAttribute(\"crossorigin\")"))
                assertFalse(host.browser.signal.hasSignal)
                assertTrue(host.browser.signal.message.contains("恢复网页请求"))
                val restored = requests.get()
                SystemClock.sleep(1000)
                assertEquals("no retry loop", restored, requests.get())
                assertEquals(if (generic) 3 else 2, restored)
            }
            Log.i("OnlineNetEase", "site=$publicSite generic=$generic policy=$policy requests=${requests.get()} allowed=$allowed status=${host.browser.signal}")
            assertTrue(compose.runOnUiThread { androidx.webkit.WebViewCompat.isAudioMuted(web) })
        }
    }
}
