package com.subtitleedit.online

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.doOnLayout
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebMessagePortCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

/** The WebView is created on first navigation, never on the native start page. */
internal class OnlineBrowser(private val context: Context) : AutoCloseable {
    var view by mutableStateOf<WebView?>(null)
        private set
    var url by mutableStateOf("")
        private set
    var progress by mutableIntStateOf(0)
        private set
    var canForward by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var route by mutableStateOf(OnlineRoute.WEB)
        private set
    var mode by mutableStateOf(SiteMode.AUTO)
        private set
    private var desktop = false
    private val defaultAgent by lazy { WebSettings.getDefaultUserAgent(context) }
    var signal by mutableStateOf(OnlineSignal())
        private set
    var volume by mutableIntStateOf(25)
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
    val supportsCapture by lazy {
        listOf(WebViewFeature.MUTE_AUDIO, WebViewFeature.CREATE_WEB_MESSAGE_CHANNEL,
            WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER, WebViewFeature.WEB_MESSAGE_PORT_CLOSE,
            WebViewFeature.POST_WEB_MESSAGE, WebViewFeature.WEB_MESSAGE_PORT_SET_MESSAGE_CALLBACK
        ).all(WebViewFeature::isFeatureSupported)
    }

    fun changeVolume(percent: Int) {
        volume = percent.coerceIn(0, 100)
        output?.setVolume(volume)
    }

    fun select(route: OnlineRoute) {
        if (this.route == route || (route != OnlineRoute.WEB && !supportsCapture)) return
        this.route = route
        // Rebuild the document graph when switching back. A media element cannot be
        // disconnected from its MediaElementAudioSourceNode by removing its listeners.
        view?.let { web ->
            disconnect()
            WebViewCompat.setAudioMuted(web, route != OnlineRoute.WEB)
            web.reload()
        }
    }

    fun changeMode(next: SiteMode) {
        if (next == mode) return
        mode = next
        if (view != null) open(url)
    }

    fun open(address: String) {
        if (OnlineNavigation.origin(address) == null) return
        val target = OnlineNavigation.siteUrl(address, mode)
        val web = view ?: createView().also { view = it }
        error = null
        url = target
        desktop = OnlineNavigation.desktop(target, mode)
        web.settings.userAgentString = OnlineNavigation.userAgent(defaultAgent, desktop)
        web.doOnLayout {
            if (web === view && url == target) web.loadUrl(target)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createView() = WebView(context).apply {
        // AndroidView defaults to WRAP_CONTENT, for which WebView can report a
        // zero CSS viewport to pages using height:100%, vh and vw units.
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(false)
        }
        if (route != OnlineRoute.WEB) WebViewCompat.setAudioMuted(this, true)
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(web: WebView, newProgress: Int) {
                if (web === view) this@OnlineBrowser.progress = newProgress
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val target = request.url.toString()
                if (OnlineNavigation.origin(target) == null) return true
                if (web === view && request.hasGesture() && request.method == "GET" &&
                    desktop != OnlineNavigation.desktop(target, mode)) {
                    open(target)
                    return true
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
                disconnect()
                error = null
                this@OnlineBrowser.url = address
            }

            override fun doUpdateVisitedHistory(web: WebView, address: String, isReload: Boolean) {
                if (web !== view) return
                this@OnlineBrowser.url = address
                canForward = web.canGoForward()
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
                preparePage(web, address)
            }
        }
    }

    private fun preparePage(web: WebView, address: String) {
        if (web !== view || error != null) return
        val current = web.url ?: return
        val origin = OnlineNavigation.origin(current) ?: return
        if (origin != OnlineNavigation.origin(address)) return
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
        if (!attached && route != OnlineRoute.WEB) attach(web, current)
    }

    private fun attach(web: WebView, address: String) {
        val origin = OnlineNavigation.origin(address) ?: return
        attached = true
        val request = generation
        val key = UUID.randomUUID().toString()
        web.evaluateJavascript(script.replace("__TS_CHANNEL__", key)) { installed ->
            if (web !== view || generation != request || OnlineNavigation.origin(web.url.orEmpty()) != origin)
                return@evaluateJavascript
            if (installed != "true") {
                signal = OnlineSignal("此页无法运行音频脚本")
                return@evaluateJavascript
            }
            val session = OnlinePcmOutput(context, route, volume) {
                if (request == generation) signal = it
            }
            output = session
            val ports = WebViewCompat.createWebMessageChannel(web)
            receiver = ports[0]
            ports[0].setWebMessageCallback(session.handler, object : WebMessagePortCompat.WebMessageCallbackCompat() {
                override fun onMessage(port: WebMessagePortCompat, message: WebMessageCompat?) {
                    if (message == null) return
                    when (message.type) {
                        WebMessageCompat.TYPE_ARRAY_BUFFER -> session.pcm(message.arrayBuffer)
                        WebMessageCompat.TYPE_STRING -> message.data?.takeIf { it.length <= 32 }?.let(session::control)
                    }
                }
            })
            // Target only the committed HTTPS main frame. No JavascriptInterface, remote
            // method calls, filesystem or loopback server is exposed to browsing content.
            WebViewCompat.postWebMessage(web, WebMessageCompat(key, arrayOf(ports[1])), Uri.parse(origin))
        }
    }

    private fun disconnect() {
        generation++
        attached = false
        receiver?.close()
        receiver = null
        output?.close()
        output = null
        signal = OnlineSignal()
    }

    fun back() {
        val web = view ?: return
        if (web.canGoBack()) web.goBack() else close()
    }

    override fun close() {
        val web = view ?: return
        view = null
        disconnect()
        web.stopLoading()
        web.webChromeClient = null
        web.webViewClient = WebViewClient()
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        url = ""
        error = null
        progress = 0
        canForward = false
        mode = SiteMode.AUTO
    }
}
