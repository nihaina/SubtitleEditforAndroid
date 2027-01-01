package com.subtitleedit

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import com.subtitleedit.online.*
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TestName
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class BrowserUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val name = TestName()
    private val storeName = "browser_test_" + UUID.randomUUID()
    private val preferences get() = compose.activity.getSharedPreferences(storeName, Context.MODE_PRIVATE)
    private lateinit var browser: OnlineBrowser
    private var restoreOrientation: Int? = null
    private val testUrl = OnlineNavigation.TEST_URL

    @Before fun openBrowser() {
        // The test host recreates on rotation, unlike OnlineBrowserActivity.
        if (name.methodName == "compactBarAndMenusWorkInLandscape") {
            compose.activityRule.scenario.onActivity {
                restoreOrientation = it.requestedOrientation
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            compose.waitUntil(6000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
        }
        val activity = compose.activity
        compose.runOnUiThread {
            browser = OnlineBrowser(activity, BrowserData(preferences))
            browser.start()
        }
        compose.setContent { SubtitleEditComposeTheme { BrowserScreen(activity, browser) } }
    }

    @After fun disposeBrowser() {
        if (::browser.isInitialized) compose.runOnUiThread { browser.dispose() }
        compose.activity.deleteSharedPreferences(storeName)
        restoreOrientation?.let { previous ->
            compose.activityRule.scenario.onActivity { it.requestedOrientation = previous }
        }
    }

    private fun menu(label: String) {
        compose.onNodeWithTag("online-menu").performSemanticsAction(SemanticsActions.OnClick)
        choose(label)
    }

    // Invoke the row action directly so the outgoing Android popup window
    // cannot intercept the next gesture while its dismiss animation runs.
    private fun choose(label: String) {
        compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun waitForPage() {
        compose.waitUntil(10000) {
            compose.runOnUiThread { browser.view?.width?.let { it > 0 } == true &&
                browser.progress == 100 && browser.view?.url == testUrl }
        }
    }

    private fun js(expression: String): String {
        val done = CountDownLatch(1)
        var result = ""
        compose.runOnUiThread {
            browser.view!!.evaluateJavascript(expression) { result = it; done.countDown() }
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        return result
    }

    private fun tapPageButton() {
        val location = js("""
           (() => {
             const button = document.querySelector('button');
             button.scrollIntoView({block: 'center'});
             const rect = button.getBoundingClientRect();
             return (rect.top + rect.height / 2) / innerHeight;
           })()
        """.trimIndent()).toFloat()
        assertTrue(location in 0f..1f)
        touchWeb(location)
    }

    private fun touchWeb(location: Float, hold: Boolean = false) {
        // WebView's long-press timer and compositor use real time, independent
        // of the Compose clock. Wait for the prior frame to reach the screen.
        val frame = CountDownLatch(1)
        compose.runOnUiThread {
            browser.view!!.postVisualStateCallback(1L, object : android.webkit.WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) { frame.countDown() }
            })
        }
        assertTrue(frame.await(4, TimeUnit.SECONDS))
        val web = compose.runOnUiThread { browser.view!! }
        val point = compose.runOnUiThread { web.width / 2f to web.height * location }
        val start = SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
            try {
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                compose.runOnUiThread { web.dispatchTouchEvent(event) }
            } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN)
        SystemClock.sleep(if (hold) ViewConfiguration.getLongPressTimeout() + 320L else 70L)
        send(MotionEvent.ACTION_UP)
    }

    @Test fun startPageSearchCustomShortcutsAndSettings() {
        compose.onNodeWithTag("online-address").performClick()
        compose.onNodeWithTag("online-edit-address").performTextReplacement("javascript:alert(1)")
        compose.onNodeWithTag("online-edit-address").performImeAction()
        compose.onNodeWithText("请输入 HTTPS 网址或搜索词").assertIsDisplayed()
        compose.onNodeWithContentDescription("取消输入").performClick()
        menu("添加快捷方式")
        compose.onNodeWithTag("online-entry-name").performTextInput("示例")
        compose.onNodeWithTag("online-entry-url").performTextInput("example.org")
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("示例").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("示例").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("向前移动").performClick()
        compose.runOnIdle { assertEquals("示例", BrowserData(preferences).shortcuts[3].title) }
        menu("设置")
        choose("搜索引擎")
        choose("DuckDuckGo")
        choose("地址栏和工具栏")
        choose("地址栏位置")
        choose("底部")
        choose("精简地址栏")
        choose("第 2 个按钮")
        choose("前进")
        compose.runOnIdle {
            val saved = BrowserData(preferences).options
            assertEquals(SearchEngine.DUCKDUCKGO, saved.engine)
            assertTrue(saved.addressBottom && saved.compact)
            assertEquals(ToolbarAction.FORWARD, saved.buttons[1])
        }
    }

    @Test fun tabSwitchAndFindPreserveAudioRouteAndNavigation() {
        compose.runOnIdle { browser.select(OnlineRoute.MPV); browser.volume.setMuted(true) }
        compose.onNodeWithTag("online-sound-check").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitForPage()
        compose.waitUntil(6000) { compose.runOnUiThread { browser.bridgeReady } }
        assertTrue(compose.runOnUiThread { WebViewCompat.isAudioMuted(browser.view!!) })
        menu("在网页中查找")
        compose.onNodeWithTag("online-find").performTextReplacement("立体声")
        compose.waitUntil(5000) { compose.runOnUiThread { browser.findResult == "1/1" } }
        compose.onNodeWithContentDescription("结束查找").performClick()
        compose.waitForIdle()
        compose.waitUntil(5000) {
            compose.runOnUiThread {
                val insets = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                insets?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) != true
            }
        }
        tapPageButton()
        compose.waitUntil(10000) { compose.runOnUiThread { browser.signal.output.isNotEmpty() && browser.signal.hasSignal } }
        compose.onNodeWithContentDescription("新建标签页").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertNull(browser.view)
            assertFalse(browser.bridgeReady)
            assertEquals(OnlineSignal(), browser.signal)
            assertEquals(2, browser.tabs.all.size)
        }
        compose.onNodeWithTag("online-tabs").performClick()
        compose.onNodeWithContentDescription("切换为列表").performClick()
        compose.onNodeWithTag("online-tab-1").performClick()
        waitForPage()
        compose.waitUntil(6000) { compose.runOnUiThread { browser.bridgeReady } }
        compose.runOnIdle {
            assertTrue(WebViewCompat.isAudioMuted(browser.view!!))
            assertTrue(browser.options.tabList)
            assertTrue(browser.data.visits.isEmpty())
        }
        compose.onNodeWithTag("online-tabs").performClick()
        compose.onNodeWithContentDescription("关闭新标签页").performClick()
        compose.onNodeWithContentDescription("返回浏览器").performClick()
        compose.runOnIdle { assertEquals(1, browser.tabs.all.size) }
    }

    @Test fun privateSitesHaveSeparateCookiesStorageAndNoSessionEntry() {
        assumeTrue(compose.runOnUiThread { browser.tabs.supportsPrivate })
        val key = "ts" + SystemClock.elapsedRealtime()
        compose.runOnIdle {
            browser.configure(browser.options.copy(restoreTabs = true))
            browser.open(testUrl)
        }
        waitForPage()
        js("localStorage.setItem('$key','regular');document.cookie='$key=regular; Secure; SameSite=Strict'")
        assertEquals("true", js("document.cookie.includes('$key=regular')"))
        compose.runOnIdle { browser.tabs.newTab(isPrivate = true, address = testUrl) }
        waitForPage()
        assertEquals("null", js("localStorage.getItem('$key')"))
        assertEquals("false", js("document.cookie.includes('$key=regular')"))
        js("localStorage.setItem('$key','private');document.cookie='$key=private; Secure; SameSite=Strict'")
        js("history.pushState({},'', '/online/private-test')")
        compose.waitUntil(4000) { compose.runOnUiThread { browser.url.endsWith("/private-test") } }
        compose.runOnIdle {
            browser.tabs.capture()
            assertNull(browser.tab.preview)
            browser.tabs.save()
            assertTrue(browser.data.visits.isEmpty())
            assertTrue(browser.data.session().first.isEmpty())
            browser.tabs.remove(browser.tab)
        }
        waitForPage()
        assertEquals("\"regular\"", js("localStorage.getItem('$key')"))
        js("localStorage.removeItem('$key'); document.cookie='$key=; Max-Age=0; Secure; SameSite=Strict'")
        compose.runOnIdle { browser.tabs.newTab(isPrivate = true, address = testUrl) }
        waitForPage()
        assertEquals("null", js("localStorage.getItem('$key')"))
        assertEquals("false", js("document.cookie.includes('$key=private')"))
        compose.runOnIdle {
            browser.tabs.closeGroup(true)
            assertFalse(browser.isPrivate)
            assertFalse(browser.tabs.canReopen)
        }
    }

    @Test fun switchingTabsReleasesAndReopensAuthorizedDac() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("onlineUsb") == "true")
        assumeTrue(connectedOnlineDac())
        assumeTrue(compose.runOnUiThread { browser.supportsCapture })
        compose.runOnIdle {
            browser.volume.setMuted(true)
            browser.select(OnlineRoute.USB)
            browser.open(testUrl)
        }
        repeat(2) { pass ->
            waitForPage()
            compose.waitUntil(6000) { compose.runOnUiThread { browser.bridgeReady } }
            tapPageButton()
            compose.waitUntil(45000) {
                compose.runOnUiThread {
                    browser.signal.output == "android-usb" && browser.signal.hasSignal && browser.signal.blocks > 120
                }
            }
            compose.runOnIdle {
                assertEquals(0L, browser.signal.dropped)
                assertTrue(WebViewCompat.isAudioMuted(browser.view!!))
                val initial = browser.tab
                browser.tabs.newTab()
                assertNull(browser.view)
                assertFalse(browser.bridgeReady)
                assertEquals(OnlineSignal(), browser.signal)
                if (pass == 0) browser.tabs.select(initial)
            }
        }
    }

    @Test fun disconnectedUsbNeverFallsBackToTheSpeaker() {
        assumeTrue(!connectedOnlineDac())
        assumeTrue(compose.runOnUiThread { browser.supportsCapture })
        compose.runOnIdle {
            browser.volume.setMuted(true)
            browser.select(OnlineRoute.USB)
            browser.open(testUrl)
        }
        waitForPage()
        compose.waitUntil(6000) { compose.runOnUiThread { browser.bridgeReady } }
        tapPageButton()
        compose.waitUntil(5000) { compose.runOnUiThread { browser.signal.sampleRate > 0 } }
        compose.waitUntil(5000) { js("document.querySelector('audio').currentTime > 0.7") == "true" }
        compose.runOnIdle {
            assertTrue(WebViewCompat.isAudioMuted(browser.view!!))
            assertEquals(OnlineRoute.USB, browser.route)
            assertEquals("", browser.signal.output)
            assertEquals(0L, browser.signal.blocks)
            assertTrue(browser.signal.message.contains("USB"))
        }
    }

    @Test fun siteOptionsClearOnExitAndDisabledHistory() {
        compose.runOnIdle {
            browser.configure(browser.options.copy(history = false, script = false, images = false,
                textZoom = 140, mode = SiteMode.DESKTOP))
            browser.open(testUrl)
        }
        waitForPage()
        compose.runOnIdle {
            val settings = browser.view!!.settings
            assertEquals(140, settings.textZoom)
            assertFalse(settings.javaScriptEnabled)
            assertFalse(settings.loadsImagesAutomatically)
            assertFalse(settings.userAgentString.contains(" Mobile"))
            assertFalse(browser.bridgeReady)
            browser.data.record(WebPage("https://example.org","Title"))
            assertTrue(browser.data.visits.isEmpty())
            browser.configure(browser.options.copy(history = true, clearOnExit = true))
            browser.data.record(WebPage("https://example.org","Title"))
            assertTrue(browser.data.visits.isNotEmpty())
            assertTrue(BrowserData(preferences).visits.isEmpty())
        }
    }

    @Test fun audioCompatibilityUsesDefaultAndCanRemoveAPinnedOrigin() {
        val site = "https://player.test:8443"
        val peer = "https://player.test"
        compose.runOnIdle {
            browser.tab.url = "$site/page?item=2"
            browser.select(OnlineRoute.MPV)
            browser.setSiteCompatibility(peer, AudioCompatibility.AUTO)
        }
        compose.onNodeWithTag("online-output").performClick()
        compose.onNodeWithTag("online-audio-policy").performScrollTo().performClick()
        choose("保留网页请求")
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertNull(browser.siteCompatibility) }
        compose.onNodeWithTag("online-audio-policy").performScrollTo().performClick()
        choose("优先匿名加载")
        compose.onNodeWithTag("online-save-audio-policy").performClick()
        compose.runOnIdle {
            val saved = BrowserData(preferences).options.audioSites
            assertEquals(mapOf(site to AudioCompatibility.ANONYMOUS, peer to AudioCompatibility.AUTO), saved)
            assertEquals(AudioCompatibility.ANONYMOUS, browser.compatibility)
        }
        compose.onNodeWithText("完成").performClick()
        menu("设置")
        choose("音频和播放")
        choose("默认策略")
        choose("保留网页请求")
        compose.onNodeWithTag("online-save-audio-policy").performClick()
        compose.runOnIdle {
            assertEquals(AudioCompatibility.ORIGINAL, BrowserData(preferences).options.compatibility)
            assertEquals(AudioCompatibility.ANONYMOUS, browser.compatibility)
        }
        choose("当前网站")
        choose("跟随默认 · 保留网页请求")
        compose.onNodeWithTag("online-save-audio-policy").performClick()
        compose.runOnIdle {
            assertNull(browser.siteCompatibility)
            assertEquals(AudioCompatibility.ORIGINAL, browser.compatibility)
            assertEquals(mapOf(peer to AudioCompatibility.AUTO), BrowserData(preferences).options.audioSites)
        }
    }

    @Test fun privateAudioOverridesAreNeverStoredOrMixedWithNormalSites() {
        assumeTrue(compose.runOnUiThread { browser.tabs.supportsPrivate })
        val site = "https://example.org"
        compose.runOnIdle {
            browser.setSiteCompatibility(site, AudioCompatibility.ORIGINAL)
            browser.tabs.newTab(isPrivate = true)
            assertTrue(browser.audioSites.isEmpty())
            browser.setSiteCompatibility(site, AudioCompatibility.ANONYMOUS)
            browser.tabs.newTab(isPrivate = true)
            assertEquals(AudioCompatibility.ANONYMOUS, browser.audioSites[site])
            browser.tabs.closeGroup(true)
            assertEquals(AudioCompatibility.ORIGINAL, browser.audioSites[site])
            browser.tabs.newTab(isPrivate = true)
            assertTrue(browser.audioSites.isEmpty())
            assertEquals(mapOf(site to AudioCompatibility.ORIGINAL), BrowserData(preferences).options.audioSites)
        }
    }

    @Test fun historySessionAndBookmarksAreIndependent() {
        compose.runOnIdle {
            browser.configure(browser.options.copy(restoreTabs = true))
            browser.open(testUrl)
        }
        waitForPage()
        js("history.pushState({}, '', '/online/nav-test')")
        compose.waitUntil(5000) { compose.runOnUiThread { browser.data.visits.isNotEmpty() } }
        menu("添加到主页")
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithTag("online-menu").performClick()
        compose.onNodeWithContentDescription("添加书签").performClick()
        compose.runOnIdle {
            browser.tabs.save()
            assertEquals(1, BrowserData(preferences).session().first.size)
            assertEquals(1, browser.data.bookmarks.size)
            assertEquals(defaultShortcuts, browser.data.shortcuts)
        }
        menu("历史记录")
        compose.onNodeWithText("删除浏览数据").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertEquals(1, browser.data.visits.size) }
        compose.onNodeWithText("删除浏览数据").performClick()
        compose.onNodeWithText("删除数据").performClick()
        compose.runOnIdle {
            assertTrue(browser.data.visits.isEmpty())
            assertTrue(browser.data.session().first.isEmpty())
            assertEquals(1, BrowserData(preferences).bookmarks.size)
        }
    }

    @Test fun userRequestedWindowReturnsToItsOriginalTab() {
        compose.runOnIdle { browser.open(testUrl) }
        waitForPage()
        val original = browser.tab.id
        val center = js("""
            (() => {
                const a = document.createElement('a');
                a.target = '_blank';
                a.textContent = 'Open';
                a.href = location.href;
                a.style = 'position:fixed;inset:25% 0;z-index:10;background:white';
                document.body.append(a);
                return 0.5;
            })()
        """.trimIndent()).toFloat()
        touchWeb(center)
        compose.waitUntil(6000) { compose.runOnUiThread { browser.tabs.all.size == 2 } }
        waitForPage()
        compose.runOnIdle {
            assertEquals(original, browser.tab.opener)
            assertNotEquals(original, browser.tab.id)
            browser.back()
            assertEquals(original, browser.tab.id)
            assertEquals(1, browser.tabs.all.size)
        }
        waitForPage()
    }

    @Test fun linkMenuAndDownloadCancellationDoNotChangePage() {
        compose.runOnIdle { browser.open(testUrl) }
        waitForPage()
        val location = js("""
            (() => {
              const anchor=document.createElement('a');
              anchor.textContent='Test Link';
              anchor.href='https://example.org/path';
              anchor.style='position:fixed;left:10%;width:80%;top:30%;height:48px;display:block;background:white';
              document.body.append(anchor);
              const b=anchor.getBoundingClientRect();
              return (b.top+b.height/2)/innerHeight;
            })()
        """.trimIndent()).toFloat()
        touchWeb(location, hold = true)
        compose.waitUntil(5000) { compose.runOnUiThread { browser.link != null } }
        compose.onNodeWithText("复制链接").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle {
            assertEquals(testUrl, browser.url)
            assertTrue(browser.tabs.all.size == 1)
            browser.download = BrowserDownload("https://example.org/audio.ogg", null, "audio/ogg", 4096)
        }
        compose.onNodeWithText("下载文件？").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle {
            assertNull(browser.download)
            assertEquals(testUrl, browser.url)
        }
    }

    @Test fun individualSiteModeAndSessionRestoration() {
        compose.runOnIdle {
            browser.configure(browser.options.copy(restoreTabs = true))
            // Set up stored tabs with no live document: only the active tab should be loaded.
            browser.tab.url = OnlineNavigation.QQ
            browser.changeMode(SiteMode.MOBILE, remember = true)
            browser.tabs.newTab(false)
            browser.tab.url = "https://example.org/"
            browser.tabs.save()
            val restored = BrowserData(preferences)
            assertEquals(SiteMode.MOBILE, restored.options.siteModes["https://y.qq.com"])
            assertEquals(listOf(OnlineNavigation.QQ, "https://example.org/"), restored.session().first.map { it.url })
            assertEquals(1, restored.session().second)
            val next = OnlineBrowser(compose.activity, restored)
            try {
                next.start()
                assertEquals(2, next.tabs.all.size)
                assertEquals("https://example.org/", next.url)
                next.tabs.select(next.tabs.all.first())
                assertEquals(SiteMode.MOBILE, next.mode)
                next.changeMode(SiteMode.AUTO)
                assertTrue(BrowserData(preferences).options.siteModes.isEmpty())
            } finally {
                next.dispose()
            }
        }
    }

    @Test fun homeBackToolbarPositionAndForwardRestoreSameTab() {
        compose.runOnIdle {
            browser.open(testUrl)
        }
        waitForPage()
        val first = compose.runOnUiThread { browser.view }
        compose.onNodeWithTag("online-address").performSemanticsAction(SemanticsActions.OnLongClick)
        choose("将地址栏移到底部")
        compose.runOnIdle {
            assertTrue(browser.options.addressBottom)
            assertSame(first, browser.view)
        }
        compose.onNodeWithContentDescription("主页").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("online-sound-check").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertNull(browser.view)
            assertEquals(1, browser.tabs.all.size)
            assertTrue(browser.hasPrevious)
        }
        compose.onNodeWithContentDescription("后退").performSemanticsAction(SemanticsActions.OnClick)
        waitForPage()
        // Trigger a user navigation. Chromium can skip history entries created
        // by script before the document receives its first interaction.
        assertEquals("true", js("""
            (() => {
                document.addEventListener('pointerdown', () =>
                  history.pushState({}, '', '/online/back-test'), {once:true});
                document.querySelector('button').onclick = null;
                return true;
            })()
        """.trimIndent()))
        touchWeb(0.35f)
        compose.waitUntil(4000) { compose.runOnUiThread { browser.url.endsWith("/back-test") } }
        compose.runOnIdle {
            browser.moveInHistory(0, "https://wrong.example.com/")
            assertTrue(browser.url.endsWith("/back-test"))
            assertTrue(browser.view!!.canGoBack())
            browser.back()
        }
        compose.waitUntil(5000) { compose.runOnUiThread { browser.canForward && browser.url == testUrl } }
        compose.runOnIdle { browser.view!!.goForward() }
        compose.waitUntil(5000) { compose.runOnUiThread { browser.url.endsWith("/back-test") } }
    }

    @Test fun lastNormalTabDoesNotRevealAPrivateTab() {
        assumeTrue(compose.runOnUiThread { browser.tabs.supportsPrivate })
        compose.runOnIdle {
            val normal = browser.tab
            browser.tabs.newTab(isPrivate = true)
            val privateTab = browser.tab
            browser.tabs.select(normal)
            browser.tabs.remove(normal)
            assertFalse(browser.isPrivate)
            assertTrue(browser.atHome)
            assertTrue(privateTab in browser.tabs.all)
            browser.tabs.closeGroup(false)
            assertFalse(browser.isPrivate)
            assertTrue(browser.atHome)
            browser.tabs.closeGroup(true)
            assertEquals(1, browser.tabs.all.size)
        }
    }

    @Test fun fullScreenVideoExitsBeforeThePage() {
        var exited = 0
        compose.runOnIdle { browser.open(testUrl) }
        waitForPage()
        compose.runOnIdle {
            browser.view!!.webChromeClient!!.onShowCustomView(View(compose.activity),
                WebChromeClient.CustomViewCallback { exited++ })
        }
        compose.runOnIdle {
            assertNotNull(browser.fullScreen)
            compose.activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(1, exited)
            assertNull(browser.fullScreen)
            assertEquals(testUrl, browser.url)
        }
    }

    @Test fun compactBarAndMenusWorkInLandscape() {
        compose.runOnIdle {
            browser.configure(browser.options.copy(addressBottom = true, compact = true))
            browser.open(testUrl)
        }
        waitForPage()
        compose.onNodeWithTag("online-address").assertIsDisplayed()
        compose.onNodeWithTag("online-output").assertIsDisplayed()
        compose.onNodeWithTag("online-tabs").assertIsDisplayed()
        menu("设置")
        choose("隐私和安全")
        compose.onNodeWithText("允许第三方 Cookie").performScrollTo().assertIsDisplayed()
    }
}
