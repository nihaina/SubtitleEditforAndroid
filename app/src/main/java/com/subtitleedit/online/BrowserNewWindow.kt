package com.subtitleedit.online

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Chromium supplies the initial popup URL through a WebViewTransport, not
 * through onCreateWindow. A short-lived resolver accepts a single navigation.
 * Only a confirmed HTTPS address reaches the real tab and its audio bridge.
 */
internal class BrowserNewWindow(private val browser: OnlineBrowser) {
    private val main = Handler(Looper.getMainLooper())
    private var pending: WebView? = null
    private val expire = Runnable { cancel() }

    fun request(source: WebView, gesture: Boolean, message: Message): Boolean {
        if (!gesture || browser.view !== source || pending != null || !browser.options.newWindows) return false
        val transport = message.obj as? WebView.WebViewTransport ?: return false
        val resolver = WebView(source.context)
        browser.tabs.attachProfile(resolver)
        pending = resolver
        resolver.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            javaScriptEnabled = false
        }
        resolver.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame && request.method == "GET") {
                    val url = request.url.toString()
                    if (OnlineNavigation.origin(url) != null) main.post {
                        if (pending === web && browser.view === source) {
                            cancel()
                            browser.tabs.newTab(address = url, fromLink = true)
                        }
                    }
                }
                return true
            }

            override fun onRenderProcessGone(web: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (pending === web) cancel()
                return true
            }
        }
        main.postDelayed(expire, 4_000L)
        transport.webView = resolver
        message.sendToTarget()
        return true
    }

    fun cancel() {
        main.removeCallbacks(expire)
        val previous = pending
        pending = null
        previous?.destroy()
    }
}
