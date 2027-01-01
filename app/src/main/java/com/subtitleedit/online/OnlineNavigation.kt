package com.subtitleedit.online

import java.net.IDN
import java.net.URI
import java.net.URLEncoder

internal enum class SiteMode(val label: String) {
    AUTO("自动选择"), MOBILE("手机版"), DESKTOP("电脑版")
}

internal enum class SearchEngine(val label: String, private val prefix: String) {
    BING("必应", "https://www.bing.com/search?q="),
    BAIDU("百度", "https://www.baidu.com/s?wd="),
    GOOGLE("Google", "https://www.google.com/search?q="),
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q=");

    fun search(text: String) = prefix + URLEncoder.encode(text, "UTF-8")
}

internal object OnlineNavigation {
    const val TEST_URL = "https://appassets.androidplatform.net/online/sound-check"
    const val NETEASE = "https://music.163.com/"
    const val QQ = "https://y.qq.com/n/ryqq/"
    const val QQ_PLAYER = "https://y.qq.com/n/ryqq/player"
    const val BILIBILI = "https://m.bilibili.com/"
    private val netEasePages = setOf("song", "playlist", "album", "artist", "djradio", "program", "mv")

    fun desktop(url: String, mode: SiteMode): Boolean = when (mode) {
        SiteMode.DESKTOP -> true
        SiteMode.MOBILE -> false
        SiteMode.AUTO -> origin(url) in setOf("https://music.163.com", "https://y.music.163.com", "https://m.music.163.com",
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
        if (siteKey(url) == "https://music.163.com") {
            val uri = URI(url)
            val page = uri.rawPath.orEmpty().trim('/').removePrefix("m/")
            val query = uri.rawQuery
            if (page in netEasePages && query != null && query.split('&').any { it.matches(Regex("id=[0-9]+")) }) {
                return "${NETEASE}#/$page?$query"
            }
        }
        return when (url) {
            "https://y.qq.com", "https://y.qq.com/", "https://i2.y.qq.com/n3/other/pages/myqq/index.html" -> QQ
            "https://y.music.163.com/m/", "https://music.163.com/m/", "https://m.music.163.com/" -> NETEASE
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

    fun display(url: String): String = when (url) {
        TEST_URL -> "本地音频测试"
        else -> origin(url)?.removePrefix("https://").orEmpty()
    }

    fun publicAddress(url: String) = url != TEST_URL && origin(url) != null

    /** The mobile and desktop hosts here are two presentations of the same site. */
    fun siteKey(url: String): String? = when (val origin = origin(url)) {
        "https://m.bilibili.com" -> "https://www.bilibili.com"
        "https://i2.y.qq.com" -> "https://y.qq.com"
        "https://y.music.163.com", "https://m.music.163.com" -> "https://music.163.com"
        "https://appassets.androidplatform.net" -> null
        else -> origin
    }

    fun resolve(raw: String, engine: SearchEngine = SearchEngine.BING, allowSearch: Boolean = true): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 8192 || text.any { it.isISOControl() }) return null
        // Some Chinese input methods emit full-width punctuation even in URI fields.
        val normalized = text.replace('：', ':').replace('／', '/').replace('。', '.').replace('．', '.')
        val secure = normalized.startsWith("https://", ignoreCase = true)
        val address = if (secure) normalized.drop(8) else normalized
        val host = address.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        if (secure || ('.' in host && normalized.none(Char::isWhitespace))) {
            val ascii = runCatching { IDN.toASCII(host) }.getOrNull() ?: return null
            val url = "https://" + ascii + address.substring(host.length)
            return url.takeIf { origin(it) != null }
        }
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(normalized) || normalized.startsWith("//")) return null
        return if (allowSearch) engine.search(text) else null
    }
}
