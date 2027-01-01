package com.subtitleedit.online

import android.content.Context
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

internal enum class AudioCompatibility(val label: String, val help: String) {
    AUTO("自动检测", "检测到跨域媒体持续静音时尝试一次匿名加载。网易云的已知音源会提前处理。"),
    ANONYMOUS("优先匿名加载", "尽早请求跨域访问许可。适合首次加载就需要声明跨域的音源。"),
    ORIGINAL("保留网页请求", "保留网站的加载方式，适合依赖登录状态的播放器。仍尝试接管可读取的音频。"),
}

/** Match on exact origin, including nonstandard ports. Never store paths, queries or media URLs. */
internal fun audioOrigin(url: String): String? =
    OnlineNavigation.origin(url)?.takeUnless { it == "https://appassets.androidplatform.net" }

/**
 * The early hook has no native interface. WebView limits each override to its
 * own origin so a page never receives the user's list of saved site settings.
 */
internal class AudioCompatibilityScripts(private val context: Context) {
    private val handles = mutableListOf<ScriptHandler>()
    private val install by lazy {
        context.assets.open("online/media-compat.js").bufferedReader().use { it.readText().trim() }
    }

    val earlySupported by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }

    fun prepare(web: WebView, enabled: Boolean, default: AudioCompatibility, sites: Map<String, AudioCompatibility>) {
        clear()
        if (!enabled || !earlySupported) return
        // Registration order matters. The first policy installed in a document wins.
        val overrides = sites.entries.filter { it.value != default && audioOrigin(it.key) == it.key }
        for ((mode, entries) in overrides.groupBy { it.value }) {
            val origins = entries.mapTo(linkedSetOf()) { it.key }
            handles += WebViewCompat.addDocumentStartJavaScript(web, code(mode), origins)
        }
        // The bootstrap itself is inert in non-HTTPS and cross-origin frames.
        handles += WebViewCompat.addDocumentStartJavaScript(web, code(default), setOf("*"))
    }

    private fun code(mode: AudioCompatibility) = "($install)(window, '${mode.name}')"

    fun bridge(script: String, policy: AudioCompatibility, capture: Boolean): String =
        script.replace("__TS_COMPAT_INSTALL__", if (capture) install else "null")
            .replace("__TS_COMPAT_MODE__", policy.name)

    fun clear(rendererGone: Boolean = false) {
        if (!rendererGone) handles.forEach { it.remove() }
        handles.clear()
    }
}
