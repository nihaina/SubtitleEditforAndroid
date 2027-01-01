package com.subtitleedit.online

import java.net.IDN
import java.net.URI
import java.net.URLEncoder

internal enum class SiteMode(val label: String) {
    AUTO("自动选择"), MOBILE("手机版"), DESKTOP("电脑版")
}

internal object OnlineNavigation {
    const val TEST_URL = "https://appassets.androidplatform.net/online/sound-check"
    const val NETEASE = "https://music.163.com/"
    const val QQ = "https://y.qq.com/n/ryqq/"
    const val QQ_PLAYER = "https://y.qq.com/n/ryqq/player"
    const val BILIBILI = "https://m.bilibili.com/"

    fun desktop(url: String, mode: SiteMode): Boolean = when (mode) {
        SiteMode.DESKTOP -> true
        SiteMode.MOBILE -> false
        SiteMode.AUTO -> origin(url) in setOf("https://music.163.com", "https://y.music.163.com",
            "https://y.qq.com", "https://i2.y.qq.com")
    }

    // Keep the installed Chromium major version when requesting a browser page.
    fun userAgent(original: String, desktop: Boolean): String {
        val version = Regex("Chrome/([0-9]+)").find(original)?.groupValues?.get(1) ?: return original
        val device = if (desktop) "X11; Linux x86_64" else "Linux; Android 10; K"
        val mobile = if (desktop) "" else " Mobile"
        return "Mozilla/5.0 ($device) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version.0.0.0$mobile Safari/537.36"
    }

    fun siteUrl(url: String, mode: SiteMode): String {
        val host = origin(url) ?: return url
        if (host == "https://m.bilibili.com" || host == "https://www.bilibili.com") {
            if (mode == SiteMode.AUTO) return url
            val uri = URI(url)
            val target = if (mode == SiteMode.DESKTOP) "https://www.bilibili.com" else "https://m.bilibili.com"
            return target + url.substring(uri.scheme.length + 3 + uri.rawAuthority.length)
        }
        if (!desktop(url, mode)) return url
        return when (url) {
            "https://y.qq.com", "https://y.qq.com/", "https://i2.y.qq.com/n3/other/pages/myqq/index.html" -> QQ
            "https://y.music.163.com/m/", "https://music.163.com/m/" -> NETEASE
            else -> url
        }
    }

    /** Both address entry and WebView redirects use this policy. Never dispatch external intents. */
    fun origin(url: String): String? {
        if (url.length > 8192 || '\\' in url || url.any { it.isISOControl() }) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.host.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        return "https://" + uri.host.lowercase() + if (uri.port == -1 || uri.port == 443) "" else ":" + uri.port
    }

    fun resolve(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 8192 || text.any { it.isISOControl() }) return null
        // Some Chinese input methods emit full-width punctuation even in URI fields.
        val normalized = text.replace('：', ':').replace('／', '/').replace('。', '.').replace('．', '.')
        val secure = normalized.startsWith("https://", ignoreCase = true)
        val address = if (secure) normalized.drop(8) else normalized
        val host = address.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        if (secure || ('.' in host && host.none(Char::isWhitespace))) {
            val ascii = runCatching { IDN.toASCII(host) }.getOrNull() ?: return null
            val url = "https://" + ascii + address.substring(host.length)
            return url.takeIf { origin(it) != null }
        }
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(normalized) || normalized.startsWith("//")) return null
        return "https://www.bing.com/search?q=" + URLEncoder.encode(text, "UTF-8")
    }
}
