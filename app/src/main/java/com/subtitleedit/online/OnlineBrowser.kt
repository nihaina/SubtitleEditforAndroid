package com.subtitleedit.online

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.doOnLayout
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebMessagePortCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

/** The WebView is created on first navigation, never on the native start page. */
internal class OnlineBrowser(
    private val context: Context,
    val data: BrowserData = BrowserData(context),
) : AutoCloseable {
    val options get() = data.options
    val tabs = BrowserTabs(this)
    val tab get() = tabs.current
    val page get() = tab.page
    val isPrivate get() = tab.isPrivate
    val mode get() = tab.mode
    val siteKey get() = OnlineNavigation.siteKey(url)
    val url get() = tab.url
    val atHome get() = tab.url.isEmpty()
    var fullScreen by mutableStateOf<View?>(null)
        private set
    private var fullScreenCallback: WebChromeClient.CustomViewCallback? = null
    var link by mutableStateOf<String?>(null)
    var download by mutableStateOf<BrowserDownload?>(null)
    var pickFiles: ((Boolean, Array<String>) -> Unit)? = null
    private var upload: ValueCallback<Array<Uri>>? = null
    private val windows = BrowserNewWindow(this)
    var findResult by mutableStateOf("")
        private set
    var clearing by mutableStateOf(false)
        private set
    var view by mutableStateOf<WebView?>(null)
        private set
    var progress by mutableIntStateOf(0)
        private set
    var canForward by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var route by mutableStateOf(OnlineRoute.WEB)
        private set
    private var desktop = false
    private val defaultAgent by lazy { WebSettings.getDefaultUserAgent(context) }
    var signal by mutableStateOf(OnlineSignal())
        private set
    val volume = OnlineVolume(context, this)
    var media by mutableStateOf<OnlineMedia?>(null)
        private set
    var onMediaChanged: ((OnlineMedia?) -> Unit)? = null
    private var frozen = false
    private val main = Handler(Looper.getMainLooper())
    private val audioScripts = AudioCompatibilityScripts(context)
    private var privateSites by mutableStateOf<Map<String, AudioCompatibility>>(emptyMap())
    val audioSites get() = if (isPrivate) privateSites else options.audioSites
    val currentAudioSite get() = audioOrigin(url)
    val siteCompatibility get() = audioSites[currentAudioSite]
    val compatibility get() = siteCompatibility ?: options.compatibility
    val hasEarlyAudioHook get() = audioScripts.earlySupported
    private var wantsStage = false
    var staged by mutableStateOf(false)
        private set
    private var output: OnlinePcmOutput? = null
    private var receiver: WebMessagePortCompat? = null
    val bridgeReady: Boolean get() = receiver != null
    private var generation = 0
    private var attached = false
    private val script by lazy {
        context.assets.open("online/audio.js").bufferedReader().use { it.readText() }
            .replace("__TS_FRAMES__", OnlinePcmFormat.FRAMES.toString())
    }
    private val supportsMessages by lazy {
        listOf(WebViewFeature.CREATE_WEB_MESSAGE_CHANNEL,
            WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER, WebViewFeature.WEB_MESSAGE_PORT_CLOSE,
            WebViewFeature.POST_WEB_MESSAGE, WebViewFeature.WEB_MESSAGE_PORT_SET_MESSAGE_CALLBACK,
            WebViewFeature.WEB_MESSAGE_PORT_POST_MESSAGE
        ).all(WebViewFeature::isFeatureSupported)
    }
    val supportsCapture by lazy { supportsMessages && WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO) }
    val supportsDarkPages by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) }
    private var lastRecordedUrl = ""
    val hasPrevious get() = !atHome || tab.beforeHome != null || tabs.all.size > 1 || isPrivate

    fun start() {
        if (options.audio != OnlineRoute.WEB && supportsCapture) route = options.audio
        tabs.restore()
    }

    fun configure(next: BrowserOptions) {
        val old = options
        if (next == old) return
        val previousPolicy = compatibility
        data.configure(next)
        val previousMode = mode
        if (next.mode != old.mode || next.siteModes != old.siteModes) {
            for (page in tabs.all) {
                val site = OnlineNavigation.siteKey(page.url)
                if (page.isPrivate || site == null || next.siteModes[site] == null) {
                    if (page.mode == old.mode || (!page.isPrivate && old.siteModes.containsKey(site))) page.mode = next.mode
                } else page.mode = next.siteModes.getValue(site)
                page.state = null
            }
        }
        val web = view ?: return
        applyOptions(web)
        if (old.script != next.script || old.compatibility != next.compatibility ||
            (old.audioSites != next.audioSites && !isPrivate)) prepareDocumentStart(web)
        if (previousMode != mode) open(url)
        else if ((route != OnlineRoute.WEB && previousPolicy != compatibility) ||
            next.script != old.script || next.images != old.images ||
            next.thirdPartyCookies != old.thirdPartyCookies || next.darkPages != old.darkPages) {
            disconnect()
            web.reload()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun applyOptions(web: WebView) {
        web.settings.apply {
            javaScriptEnabled = options.script
            setSupportMultipleWindows(options.newWindows)
            loadsImagesAutomatically = options.images
            textZoom = options.textZoom
            if (supportsDarkPages) WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, options.darkPages)
        }
        val cookies = if (isPrivate) WebViewCompat.getProfile(web).cookieManager else CookieManager.getInstance()
        cookies.setAcceptThirdPartyCookies(web, options.thirdPartyCookies && !isPrivate)
    }

    fun clearData(history: Boolean, sites: Boolean, cache: Boolean, complete: () -> Unit = {}) {
        if (history) {
            data.clearHistory()
            tabs.forgetNavigation()
        }
        if (cache || sites) {
            val active = view?.takeUnless { isPrivate }
            if (active != null) active.clearCache(true)
            else WebView(context).apply { clearCache(true); destroy() }
        }
        if (!sites) return complete()
        tabs.closeGroup(isPrivate = false)
        clearing = true
        val storage = WebStorage.getInstance()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            WebStorageCompat.deleteBrowsingData(storage) { clearing = false; complete() }
        } else {
            storage.deleteAllData()
            CookieManager.getInstance().removeAllCookies { clearing = false; complete() }
        }
    }

    fun goHome() {
        val home = options.home
        if (home.isEmpty()) tabs.showHome() else open(home)
    }

    fun reloadOrStop() {
        val web = view
        when {
            web == null || error != null -> open(url)
            progress in 1..99 -> { web.stopLoading(); progress = 100 }
            else -> web.reload()
        }
    }

    fun find(text: String) {
        findResult = ""
        if (text.isEmpty()) view?.clearMatches() else view?.findAllAsync(text)
    }

    fun exitFullScreen() {
        val callback = fullScreenCallback
        fullScreenCallback = null
        fullScreen = null
        callback?.onCustomViewHidden()
    }

    fun completePicker(selected: List<Uri>) {
        val result = upload ?: return
        upload = null
        val files = selected.filter { it.scheme == "content" }.toTypedArray()
        result.onReceiveValue(files.takeUnless { it.isEmpty() })
    }

    internal fun updateGain(gain: OnlineGain) { output?.updateGain(gain) }

    internal fun adjustDac(change: (Int) -> Int) { output?.adjustDac(change) }

    private fun command(value: String) {
        val port = receiver ?: return
        try { port.postMessage(WebMessageCompat(value)) } catch (_: IllegalStateException) {
            // The document was replaced before the WebView delivered its unload event.
        }
    }

    fun play() = command("play")
    fun pause() = command("pause")
    fun togglePlay() = if (media?.playing == true) pause() else play()
    fun seek(position: Long) {
        val duration = media?.durationMs ?: return
        if (duration > 0) command("seek:" + position.coerceIn(0L, duration))
    }
    fun speed(rate: Float) {
        if (rate in 0.25f..4f) command("speed:$rate")
    }
    fun stage(show: Boolean) {
        if (wantsStage == show) return
        wantsStage = show
        if (!show) staged = false
        command(if (show) "stage" else "page")
    }

    fun suspendPlayback() {
        if (frozen) return
        stage(false)
        frozen = true
        command("freeze")
        view?.evaluateJavascript("document.querySelectorAll('video,audio').forEach(el=>el.pause())", null)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            view?.let { WebViewCompat.setAudioMuted(it, true) }
        }
        output?.suspendOutput()
        volume.release()
        signal = OnlineSignal()
        media = null
        onMediaChanged?.invoke(null)
        view?.onPause()
    }

    fun resumePlayback() {
        volume.observe()
        if (!frozen) return
        frozen = false
        view?.onResume()
        output?.resumeOutput()
        output?.updateGain(volume.gain)
        command("resume")
        if (route == OnlineRoute.WEB && WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO))
            view?.let { WebViewCompat.setAudioMuted(it, false) }
    }

    private fun prepareDocumentStart(web: WebView) {
        audioScripts.prepare(web, route != OnlineRoute.WEB && options.script, options.compatibility, audioSites)
    }

    fun forgetPrivateAudioSites() { privateSites = emptyMap() }

    fun setSiteCompatibility(site: String, policy: AudioCompatibility?) {
        if (audioOrigin(site) != site || audioSites[site] == policy) return
        val updated = if (policy == null) audioSites - site else audioSites + (site to policy)
        if (!isPrivate) {
            configure(options.copy(audioSites = updated))
            return
        }
        val previousPolicy = compatibility
        privateSites = updated
        view?.let { web ->
            prepareDocumentStart(web)
            if (route != OnlineRoute.WEB && previousPolicy != compatibility) {
                disconnect()
                web.reload()
            }
        }
    }

    fun select(route: OnlineRoute) {
        if (this.route == route || (route != OnlineRoute.WEB && !supportsCapture)) return
        this.route = route
        volume.refresh(reset = true)
        // Rebuild the document graph when switching back. A media element cannot be
        // disconnected from its MediaElementAudioSourceNode by removing its listeners.
        view?.let { web ->
            disconnect()
            prepareDocumentStart(web)
            WebViewCompat.setAudioMuted(web, route != OnlineRoute.WEB || frozen)
            web.reload()
        }
    }

    fun changeMode(next: SiteMode, remember: Boolean = false) {
        val site = siteKey
        if (site != null && !isPrivate) {
            val overrides = if (remember) options.siteModes + (site to next) else options.siteModes - site
            data.configure(options.copy(siteModes = overrides))
            tabs.all.filter { !it.isPrivate && it !== tab && OnlineNavigation.siteKey(it.url) == site }.forEach {
                it.mode = if (remember) next else options.mode
                it.state = null
            }
        }
        if (next != mode) {
            tab.mode = next
            if (view != null) open(url)
        }
    }

    private fun modeFor(address: String): SiteMode {
        val site = OnlineNavigation.siteKey(address)
        if (site != null && !isPrivate) options.siteModes[site]?.let { return it }
        return if (site == siteKey && url.isNotEmpty()) mode else options.mode
    }

    fun open(address: String, restore: Bundle? = null) {
        if (OnlineNavigation.origin(address) == null) return
        tab.mode = modeFor(address)
        val target = OnlineNavigation.siteUrl(address, mode)
        val web = view ?: createView().also { view = it }
        error = null
        if (url != target) {
            tab.title = ""
            tab.icon = null
            tab.state = null
        }
        tab.url = target
        desktop = OnlineNavigation.desktop(target, mode)
        web.settings.userAgentString = OnlineNavigation.userAgent(defaultAgent, desktop)
        web.doOnLayout {
            if (web === view && url == target) {
                val restored = restore != null && runCatching { web.restoreState(restore) }.getOrNull() != null
                if (!restored) web.loadUrl(target)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createView() = WebView(context).apply {
        tabs.attachProfile(this)
        if (isPrivate) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        // AndroidView defaults to WRAP_CONTENT, for which WebView can report a
        // zero CSS viewport to pages using height:100%, vh and vw units.
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        settings.apply {
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
        }
        applyOptions(this)
        prepareDocumentStart(this)
        if (!frozen) volume.observe()
        setFindListener { index, count, done ->
            if (this === view && done) findResult = if (count == 0) "0/0" else "${index + 1}/$count"
        }
        setOnLongClickListener {
            val hit = hitTestResult
            val target = hit.extra
            when {
                hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val document = generation
                    val reply = Handler(Looper.getMainLooper()) { message ->
                        val href = message.data.getString("url")
                        if (view === this && document == generation && href != null &&
                            OnlineNavigation.publicAddress(href)) link = href
                        true
                    }
                    requestFocusNodeHref(reply.obtainMessage())
                    true
                }
                hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE && target != null &&
                    OnlineNavigation.publicAddress(target) -> { link = target; true }
                else -> false
            }
        }
        setDownloadListener { address, _, disposition, mime, size ->
            if (this === view && OnlineNavigation.publicAddress(address)) {
                download = BrowserDownload(address, disposition, mime, size)
            }
        }
        if (route != OnlineRoute.WEB || frozen && WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO))
            WebViewCompat.setAudioMuted(this, true)
        webChromeClient = object : WebChromeClient() {
            // Logcat is part of the app's diagnostics. Page scripts may include
            // URLs, tokens and account details in console output.
            override fun onConsoleMessage(consoleMessage: ConsoleMessage) = true

            override fun onCreateWindow(web: WebView, isDialog: Boolean, gesture: Boolean, message: android.os.Message) =
                windows.request(web, gesture, message)

            override fun onCloseWindow(web: WebView) {
                if (web === view && tab.opener != null) web.post {
                    if (web === view) tabs.remove(tab)
                }
            }

            override fun onShowFileChooser(
                web: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams,
            ): Boolean {
                val choose = pickFiles ?: return false
                if (web !== view || upload != null || !OnlineNavigation.publicAddress(web.url.orEmpty())) return false
                if (params.mode != FileChooserParams.MODE_OPEN && params.mode != FileChooserParams.MODE_OPEN_MULTIPLE)
                    return false
                val types = params.acceptTypes.orEmpty().flatMap { it.split(',') }.map { it.trim() }
                    .filter { it.contains('/') && it.length < 128 }.distinct().take(32)
                upload = callback
                choose(params.mode == FileChooserParams.MODE_OPEN_MULTIPLE, types.ifEmpty { listOf("*/*") }.toTypedArray())
                return true
            }

            override fun onReceivedTitle(web: WebView, title: String?) {
                if (web === view) tab.title = title.orEmpty().take(200)
            }

            override fun onReceivedIcon(web: WebView, icon: Bitmap?) {
                if (web === view && icon != null) tab.icon = Bitmap.createScaledBitmap(icon, 64, 64, true)
            }

            override fun onShowCustomView(custom: View, callback: CustomViewCallback) {
                if (this@apply !== view || fullScreen != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullScreenCallback = callback
                fullScreen = custom
            }

            override fun onHideCustomView() {
                if (this@apply === view) exitFullScreen()
            }

            override fun onProgressChanged(web: WebView, newProgress: Int) {
                if (web === view) this@OnlineBrowser.progress = newProgress
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val target = request.url.toString()
                if (OnlineNavigation.origin(target) == null) return true
                if (web === view && request.hasGesture() && request.method == "GET") {
                    val targetMode = modeFor(target)
                    if (desktop != OnlineNavigation.desktop(target, targetMode) ||
                        OnlineNavigation.siteUrl(target, targetMode) != target) {
                        open(target)
                        return true
                    }
                    tab.mode = targetMode
                }
                return false
            }

            override fun shouldInterceptRequest(web: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.isForMainFrame && request.url.toString() == OnlineNavigation.TEST_URL) {
                    return WebResourceResponse("text/html", "utf-8", context.assets.open("online/check.html"))
                }
                return null
            }

            override fun onPageStarted(web: WebView, address: String, favicon: Bitmap?) {
                if (web !== view) return
                completePicker(emptyList())
                link = null
                disconnect()
                error = null
                tab.url = address
                tab.title = ""
                tab.icon = null
                lastRecordedUrl = ""
                findResult = ""
            }

            override fun doUpdateVisitedHistory(web: WebView, address: String, isReload: Boolean) {
                if (web !== view) return
                tab.url = address
                canForward = web.canGoForward()
                if (web.progress == 100) recordVisit(web)
            }

            override fun onReceivedError(web: WebView, request: WebResourceRequest, reason: WebResourceError) {
                if (web === view && request.isForMainFrame && reason.description.toString() != "net::ERR_ABORTED") {
                    error = reason.description.toString()
                }
            }

            override fun onPageCommitVisible(web: WebView, address: String) {
                preparePage(web, address)
            }

            override fun onPageFinished(web: WebView, address: String) {
                if (web !== view) return
                canForward = web.canGoForward()
                recordVisit(web)
                preparePage(web, address)
            }

            override fun onRenderProcessGone(web: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (web === view) {
                    releaseView(rendererGone = true)
                    error = "网页进程已停止，请重新加载。"
                }
                return true
            }
        }
    }

    private fun recordVisit(web: WebView) {
        if (isPrivate || !options.history || error != null || web.url != url || lastRecordedUrl == url) return
        if (!OnlineNavigation.publicAddress(url)) return
        lastRecordedUrl = url
        data.record(WebPage(url, web.title.orEmpty().take(200), System.currentTimeMillis()))
    }

    private fun preparePage(web: WebView, address: String) {
        if (web !== view || error != null) return
        val current = web.url ?: return
        val origin = OnlineNavigation.origin(current) ?: return
        if (origin != OnlineNavigation.origin(address)) return
        if (!options.script) {
            if (route != OnlineRoute.WEB) signal = OnlineSignal("请在网站设置中启用 JavaScript")
            return
        }
        if (desktop && origin == "https://music.163.com") {
            // NetEase normally hides the play bar until mouse hover. Keep it
            // reachable on touch screens, including when the page rebuilds it.
            web.evaluateJavascript("""
                (() => {
                  if (location.origin !== 'https://music.163.com' || !document.head ||
                      document.getElementById('ts-touch-player')) return;
                  const css = document.createElement('style');
                  css.id = 'ts-touch-player';
                  css.textContent = '.m-playbar {top:-53px !important}';
                  document.head.appendChild(css);
                })()
            """.trimIndent(), null)
        }
        if (!attached && supportsMessages) attach(web, current)
    }

    private fun attach(web: WebView, address: String) {
        val origin = OnlineNavigation.origin(address) ?: return
        attached = true
        val request = generation
        val key = UUID.randomUUID().toString()
        val capture = route != OnlineRoute.WEB
        val policy = audioSites[audioOrigin(address)] ?: options.compatibility
        val code = audioScripts.bridge(script, policy, capture)
            .replace("__TS_CHANNEL__", key).replace("__TS_CAPTURE__", capture.toString())
        web.evaluateJavascript(code) { installed ->
            if (web !== view || generation != request || OnlineNavigation.origin(web.url.orEmpty()) != origin)
                return@evaluateJavascript
            if (installed != "true") {
                signal = OnlineSignal("此页无法运行音频脚本")
                return@evaluateJavascript
            }
            val session = if (capture) OnlinePcmOutput(context, route, volume.gain, ::pause) {
                if (request == generation && !frozen) {
                    signal = it
                    if (it.failed) pause()
                    onMediaChanged?.invoke(media)
                }
            } else null
            output = session
            if (frozen) session?.suspendOutput()
            val ports = WebViewCompat.createWebMessageChannel(web)
            receiver = ports[0]
            ports[0].setWebMessageCallback(session?.handler ?: main, object : WebMessagePortCompat.WebMessageCallbackCompat() {
                override fun onMessage(port: WebMessagePortCompat, message: WebMessageCompat?) {
                    if (message == null) return
                    when (message.type) {
                        WebMessageCompat.TYPE_ARRAY_BUFFER -> session?.pcm(message.arrayBuffer)
                        WebMessageCompat.TYPE_STRING -> {
                            val event = message.data ?: return
                            if (event.startsWith(OnlineMedia.PREFIX)) {
                                val next = OnlineMedia.parse(event) ?: return
                                main.post {
                                    if (generation != request || frozen || web !== view) return@post
                                    val previous = media
                                    media = next
                                    if (previous?.id != next.id && wantsStage) staged = false
                                    if (wantsStage && next.video && next.id != previous?.id) command("stage")
                                    onMediaChanged?.invoke(next)
                                }
                            } else if (event == "staged") {
                                main.post { if (generation == request && wantsStage) staged = true }
                            } else if (event == "blocked" && !capture) {
                                main.post { if (generation == request) signal = OnlineSignal("请返回网页点击播放") }
                            } else if (event.length <= 32) session?.control(event)
                        }
                    }
                }
            })
            // Target only the committed HTTPS main frame. No JavascriptInterface, remote
            // method calls, filesystem or loopback server is exposed to browsing content.
            WebViewCompat.postWebMessage(web, WebMessageCompat(key, arrayOf(ports[1])), Uri.parse(origin))
            if (frozen) command("freeze")
        }
    }

    private fun disconnect() {
        windows.cancel()
        generation++
        wantsStage = false
        staged = false
        attached = false
        receiver?.close()
        receiver = null
        output?.close()
        output = null
        signal = OnlineSignal()
        media = null
        onMediaChanged?.invoke(null)
    }

    fun back() {
        if (atHome) {
            tabs.backFromHome()
            return
        }
        val web = view
        when {
            web != null && web.canGoBack() -> web.goBack()
            tab.opener != null -> tabs.remove(tab)
            else -> close()
        }
    }

    fun moveInHistory(index: Int, expected: String) {
        val web = view ?: return
        val history = web.copyBackForwardList()
        if (index in 0 until history.size && history.getItemAtIndex(index).url == expected) {
            val delta = index - history.currentIndex
            if (delta != 0 && web.canGoBackOrForward(delta)) web.goBackOrForward(delta)
        }
    }

    internal fun releaseView(rendererGone: Boolean = false) {
        val web = view
        view = null
        if (rendererGone) upload = null else completePicker(emptyList())
        exitFullScreen()
        disconnect()
        audioScripts.clear(rendererGone)
        if (web != null) {
            if (!rendererGone) {
                web.stopLoading()
                web.webChromeClient = null
                web.webViewClient = WebViewClient()
            }
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        lastRecordedUrl = ""
        link = null
        download = null
        findResult = ""
        error = null
        progress = 0
        canForward = false
    }

    override fun close() {
        releaseView()
        tab.url = ""
        tab.title = ""
        tab.icon = null
        tab.preview = null
        tab.state = null
        tab.mode = options.mode
    }

    fun dispose() {
        pickFiles = null
        volume.release()
        tabs.save()
        tabs.dispose()
        if (options.clearOnExit) data.clearHistory()
    }
}

internal data class BrowserDownload(val url: String, val disposition: String?, val mime: String?, val size: Long)
