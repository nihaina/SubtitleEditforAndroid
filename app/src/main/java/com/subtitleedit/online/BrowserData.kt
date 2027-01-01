package com.subtitleedit.online

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

internal enum class BrowserTheme(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色")
}

internal enum class ToolbarAction(val label: String) {
    HOME("主页"), BACK("后退"), FORWARD("前进"), NEW("新建标签页"),
    SEARCH("搜索"), FIND("在网页中查找"), BOOKMARKS("书签"), HISTORY("历史记录"),
    AUDIO("音频输出"), RELOAD("刷新"), SHARE("分享")
}

internal val defaultButtons = listOf(ToolbarAction.HOME, ToolbarAction.BACK, ToolbarAction.NEW)

internal data class BrowserOptions(
    val engine: SearchEngine = SearchEngine.BING,
    val theme: BrowserTheme = BrowserTheme.SYSTEM,
    val home: String = "",
    val mode: SiteMode = SiteMode.AUTO,
    val siteModes: Map<String, SiteMode> = emptyMap(),
    val addressBottom: Boolean = false,
    val compact: Boolean = false,
    val swipeTabs: Boolean = true,
    val buttons: List<ToolbarAction> = defaultButtons,
    val tabList: Boolean = false,
    val newWindows: Boolean = true,
    val restoreTabs: Boolean = false,
    val history: Boolean = true,
    val clearOnExit: Boolean = false,
    val script: Boolean = true,
    val images: Boolean = true,
    val thirdPartyCookies: Boolean = false,
    val textZoom: Int = 100,
    val darkPages: Boolean = false,
    val audio: OnlineRoute = OnlineRoute.WEB,
    val compatibility: AudioCompatibility = AudioCompatibility.AUTO,
    val audioSites: Map<String, AudioCompatibility> = emptyMap(),
) {
    fun withButton(slot: Int, action: ToolbarAction): BrowserOptions {
        val updated = buttons.toMutableList()
        val other = buttons.indexOf(action)
        if (other >= 0) updated[other] = buttons[slot]
        updated[slot] = action
        return copy(buttons = updated)
    }

    fun encode(): String = JSONObject()
        .put("engine", engine.name).put("theme", theme.name).put("home", home).put("mode", mode.name)
        .put("siteModes", JSONObject(siteModes.mapValues { it.value.name }))
        .put("bottom", addressBottom).put("compact", compact).put("swipe", swipeTabs)
        .put("buttons", buttons.joinToString(",") { it.name })
        .put("tabList", tabList).put("restoreTabs", restoreTabs)
        .put("newWindows", newWindows)
        .put("history", history).put("clearOnExit", clearOnExit)
        .put("script", script).put("images", images).put("thirdPartyCookies", thirdPartyCookies)
        .put("textZoom", textZoom).put("darkPages", darkPages)
        .put("audio", audio.name)
        .put("compatibility", compatibility.name)
        .put("audioSites", JSONObject(audioSites.filterKeys { audioOrigin(it) == it }.mapValues { it.value.name }))
        .toString()

    companion object {
        fun decode(value: String?): BrowserOptions {
            val data = value?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return BrowserOptions()
            val keys = data.optString("buttons").split(',').mapNotNull { name ->
                ToolbarAction.entries.find { it.name == name }
            }
            val sites = data.optJSONObject("siteModes")
            val audioSites = data.optJSONObject("audioSites")
            val audioOverrides = buildMap {
                if (audioSites != null) for (origin in audioSites.keys()) {
                    if (audioOrigin(origin) != origin) continue
                    val mode = AudioCompatibility.entries.find { it.name == audioSites.optString(origin) } ?: continue
                    put(origin, mode)
                }
            }
            val overrides = buildMap {
                if (sites != null) for (site in sites.keys()) {
                    if (OnlineNavigation.siteKey(site) != site) continue
                    val mode = SiteMode.entries.find { it.name == sites.optString(site) } ?: continue
                    put(site, mode)
                }
            }
            return BrowserOptions(
                engine = SearchEngine.entries.find { it.name == data.optString("engine") } ?: SearchEngine.BING,
                theme = BrowserTheme.entries.find { it.name == data.optString("theme") } ?: BrowserTheme.SYSTEM,
                home = data.optString("home").takeIf(OnlineNavigation::publicAddress).orEmpty(),
                mode = SiteMode.entries.find { it.name == data.optString("mode") } ?: SiteMode.AUTO,
                siteModes = overrides,
                addressBottom = data.optBoolean("bottom"),
                compact = data.optBoolean("compact"),
                swipeTabs = data.optBoolean("swipe", true),
                buttons = keys.takeIf { it.size == 3 && it.distinct().size == 3 } ?: defaultButtons,
                tabList = data.optBoolean("tabList"),
                newWindows = data.optBoolean("newWindows", true),
                restoreTabs = data.optBoolean("restoreTabs"),
                history = data.optBoolean("history", true),
                clearOnExit = data.optBoolean("clearOnExit"),
                script = data.optBoolean("script", true),
                images = data.optBoolean("images", true),
                thirdPartyCookies = data.optBoolean("thirdPartyCookies"),
                textZoom = data.optInt("textZoom", 100).coerceIn(50, 200),
                darkPages = data.optBoolean("darkPages"),
                audio = OnlineRoute.entries.find { it.name == data.optString("audio") } ?: OnlineRoute.WEB,
                compatibility = AudioCompatibility.entries.find { it.name == data.optString("compatibility") }
                    ?: AudioCompatibility.AUTO,
                audioSites = audioOverrides,
            )
        }
    }
}

internal data class WebPage(val url: String, val title: String, val time: Long = 0L) {
    val name get() = title.ifBlank { OnlineNavigation.display(url) }
    fun matches(query: String) = title.contains(query, true) || url.contains(query, true)
}

internal val defaultShortcuts = listOf(
    WebPage(OnlineNavigation.NETEASE, "网易云音乐"),
    WebPage(OnlineNavigation.QQ, "QQ 音乐"),
    WebPage(OnlineNavigation.BILIBILI, "哔哩哔哩"),
    WebPage("https://m.youtube.com/", "YouTube"),
)

internal object PageLists {
    const val MAX_HISTORY = 250

    fun encode(pages: List<WebPage>) = JSONArray().apply {
        for (page in pages) if (OnlineNavigation.publicAddress(page.url)) {
            put(JSONArray().put(page.url).put(page.title.take(200)).put(page.time))
        }
    }.toString()

    fun decode(value: String?, fallback: List<WebPage> = emptyList()): List<WebPage> {
        val array = value?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return fallback
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONArray(i) ?: continue
                val url = item.optString(0)
                if (OnlineNavigation.publicAddress(url)) add(WebPage(url, item.optString(1).take(200), item.optLong(2)))
            }
        }
    }

    fun save(pages: List<WebPage>, page: WebPage, original: String?): List<WebPage> {
        if (!OnlineNavigation.publicAddress(page.url)) return pages
        val clean = page.copy(title = page.title.trim().take(200))
        val target = pages.indexOfFirst { it.url == (original ?: page.url) }
        if (target < 0) return pages + clean
        return pages.mapIndexedNotNull { index, item ->
            when {
                index == target -> clean
                item.url == page.url -> null
                else -> item
            }
        }
    }

    fun visit(pages: List<WebPage>, page: WebPage): List<WebPage> {
        if (!OnlineNavigation.publicAddress(page.url)) return pages
        return (listOf(page) + pages.filterNot { it.url == page.url }).take(MAX_HISTORY)
    }
}

/** Only the normal profile writes visits and session URLs. WebView state stays in memory. */
internal class BrowserData(private val storage: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("online_browser", Context.MODE_PRIVATE))
    var options by mutableStateOf(BrowserOptions.decode(storage.getString("options", null)))
        private set
    var bookmarks by mutableStateOf(PageLists.decode(storage.getString("bookmarks", null)))
        private set
    var shortcuts by mutableStateOf(PageLists.decode(storage.getString("shortcuts", null), defaultShortcuts))
        private set
    var visits by mutableStateOf(PageLists.decode(storage.getString("visits", null)))
        private set

    fun configure(next: BrowserOptions) {
        if (next == options) return
        val previous = options
        options = next
        val editor = storage.edit().putString("options", next.encode())
        if (next.clearOnExit) editor.remove("visits")
        else if (previous.clearOnExit) editor.putString("visits", PageLists.encode(visits))
        if (!next.restoreTabs || next.clearOnExit) editor.remove("tabs").remove("active")
        editor.apply()
    }

    fun record(page: WebPage) {
        if (!options.history || !OnlineNavigation.publicAddress(page.url)) return
        visits = PageLists.visit(visits, page)
        if (!options.clearOnExit) save("visits", visits)
    }

    fun removeVisit(url: String) {
        visits = visits.filterNot { it.url == url }
        if (!options.clearOnExit) save("visits", visits)
    }

    fun clearHistory() {
        visits = emptyList()
        storage.edit().remove("visits").apply()
        forgetSession()
    }

    fun bookmark(page: WebPage, original: String? = null) {
        bookmarks = PageLists.save(bookmarks, page, original)
        save("bookmarks", bookmarks)
    }

    fun removeBookmark(url: String) {
        bookmarks = bookmarks.filterNot { it.url == url }
        save("bookmarks", bookmarks)
    }

    fun shortcut(page: WebPage, original: String? = null) {
        updateShortcuts(PageLists.save(shortcuts, page, original))
    }

    fun updateShortcuts(next: List<WebPage>) {
        shortcuts = next
        save("shortcuts", shortcuts)
    }

    fun saveSession(tabs: List<WebPage>, active: Int) {
        if (!options.restoreTabs || options.clearOnExit) return
        storage.edit().putString("tabs", PageLists.encode(tabs)).putInt("active", active).apply()
    }

    fun session(): Pair<List<WebPage>, Int> {
        if (!options.restoreTabs || options.clearOnExit) return emptyList<WebPage>() to 0
        val pages = PageLists.decode(storage.getString("tabs", null))
        return pages to storage.getInt("active", 0).coerceIn(0, pages.lastIndex.coerceAtLeast(0))
    }

    private fun save(key: String, pages: List<WebPage>) {
        storage.edit().putString(key, PageLists.encode(pages)).apply()
    }

    private fun forgetSession() {
        storage.edit().remove("tabs").remove("active").apply()
    }
}
