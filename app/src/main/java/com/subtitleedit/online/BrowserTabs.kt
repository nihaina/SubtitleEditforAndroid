package com.subtitleedit.online

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

internal class BrowserTab(
    val id: Long,
    val isPrivate: Boolean,
    mode: SiteMode,
    page: WebPage = WebPage("", ""),
) {
    var url by mutableStateOf(page.url)
    var title by mutableStateOf(page.title)
    var mode by mutableStateOf(mode)
    var icon by mutableStateOf<Bitmap?>(null)
    var preview by mutableStateOf<Bitmap?>(null)
    var state: Bundle? = null
    var beforeHome by mutableStateOf<WebPage?>(null)
    var opener: Long? = null
    val page get() = WebPage(url, title)
    val label get() = if (url.isEmpty()) "新标签页" else page.name
}

/** There is one live WebView and mpv instance. Older tabs fall back to their URL. */
internal class BrowserTabs(private val browser: OnlineBrowser) {
    private val data get() = browser.data
    private var nextId = 0L
    private fun tab(isPrivate: Boolean = false, page: WebPage = WebPage("", "")) =
        BrowserTab(++nextId, isPrivate, data.options.mode, page)

    val all = mutableStateListOf(tab())
    var current by mutableStateOf(all.first())
        private set
    private val recent = ArrayDeque<BrowserTab>()
    private val normal get() = all.filterNot { it.isPrivate }
    private var closed by mutableStateOf<BrowserTab?>(null)
    val canReopen get() = closed != null
    val group get() = all.filter { it.isPrivate == current.isPrivate }
    private val temporary = TemporaryProfile()
    val supportsPrivate get() = temporary.supported

    fun attachProfile(web: WebView) {
        if (current.isPrivate) temporary.attach(web)
    }

    fun restore() {
        val (pages, active) = data.session()
        if (pages.isEmpty()) return
        all.clear()
        all.addAll(pages.map { tab(page = it) })
        activate(all[active])
    }

    fun save() {
        if (!data.options.restoreTabs) return
        val tabs = normal.filter { OnlineNavigation.publicAddress(it.url) }
        data.saveSession(tabs.map { it.page }, tabs.indexOf(current).coerceAtLeast(0))
    }

    fun capture() {
        val web = browser.view ?: return
        if (current.isPrivate || web.width < 1 || web.height < 1) return
        // Downsample at draw time. Never capture the status bar, keyboard or other apps.
        val width = minOf(256, web.width)
        val scale = width.toFloat() / web.width
        val height = (web.height * scale).toInt().coerceIn(1, 320)
        current.preview = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).also { bitmap ->
                Canvas(bitmap).apply {
                    scale(scale, scale)
                    translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
                    web.draw(this)
                }
            }
        }.getOrNull()
    }

    private fun suspendCurrent(savePreview: Boolean = true) {
        val web = browser.view ?: return browser.releaseView()
        if (savePreview) capture()
        val state = Bundle()
        current.state = if (runCatching { web.saveState(state) }.getOrNull() != null) state else null
        recent.remove(current)
        recent.addFirst(current)
        while (recent.size > 6) {
            recent.removeLast().apply { preview = null; this.state = null }
        }
        browser.releaseView()
    }

    private fun activate(tab: BrowserTab) {
        current = tab
        if (tab.url.isEmpty()) return
        recent.remove(tab)
        browser.open(tab.url, tab.state)
        tab.state = null
    }

    fun showHome() {
        if (browser.atHome) return
        current.beforeHome = current.page
        suspendCurrent(savePreview = false)
        current.url = ""
        current.title = ""
        current.icon = null
        current.preview = null
    }

    fun backFromHome() {
        val original = current.beforeHome ?: return
        current.beforeHome = null
        current.url = original.url
        current.title = original.title
        activate(current)
    }

    fun newTab(isPrivate: Boolean = current.isPrivate, address: String? = null, fromLink: Boolean = false) {
        if (isPrivate && !supportsPrivate) return
        suspendCurrent()
        val next = tab(isPrivate)
        if (fromLink && current.isPrivate == isPrivate) next.opener = current.id
        all.add(next)
        activate(next)
        if (address != null) browser.open(address)
    }

    fun select(tab: BrowserTab) {
        if (tab === current || tab !in all) return
        suspendCurrent()
        activate(tab)
    }

    fun adjacent(delta: Int) {
        val tabs = group
        tabs.getOrNull(tabs.indexOf(current) + delta)?.let(::select)
    }

    fun remove(tab: BrowserTab) {
        if (tab !in all) return
        val index = group.indexOf(tab)
        if (tab === current) browser.releaseView()
        all.remove(tab)
        recent.remove(tab)
        if (!tab.isPrivate && OnlineNavigation.publicAddress(tab.url)) {
            tab.preview = null
            tab.state = null
            tab.beforeHome = null
            closed = tab
        }
        if (tab.isPrivate && all.none { it.isPrivate }) clearPrivateSession()
        if (all.isEmpty() || (tab === current && !tab.isPrivate && normal.isEmpty())) all.add(tab())
        if (tab === current) {
            val peers = group
            val source = peers.find { it.id == tab.opener }
            activate(source ?: peers.getOrNull(index) ?: peers.lastOrNull() ?: all.last())
        }
    }

    fun reopen() {
        val tab = closed ?: return
        closed = null
        suspendCurrent()
        all.add(tab)
        activate(tab)
    }

    fun closeGroup(isPrivate: Boolean) {
        val closing = current.isPrivate == isPrivate
        if (closing) browser.releaseView()
        all.removeAll { it.isPrivate == isPrivate }
        recent.removeAll { it.isPrivate == isPrivate }
        if (isPrivate) clearPrivateSession() else closed = null
        if (all.isEmpty() || (closing && !isPrivate)) all.add(tab())
        if (closing) activate(all.last())
    }

    fun forgetNavigation() {
        closed = null
        for (tab in normal) {
            tab.state = null
            tab.preview = null
            tab.beforeHome = null
        }
        if (!current.isPrivate) browser.view?.clearHistory()
    }

    private fun clearPrivateSession() {
        browser.forgetPrivateAudioSites()
        temporary.clear()
    }

    fun dispose() {
        browser.releaseView()
        clearPrivateSession()
        recent.clear()
        all.clear()
        closed = null
    }
}

/**
 * WebView can only delete an unloaded profile. Wipe its storage when the
 * last private tab closes and prune abandoned profiles in the next process.
 * Never reuse a profile or silently substitute the default cookie store.
 */
private class TemporaryProfile {
    val supported by lazy {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)
    }
    private var name: String? = null

    fun attach(web: WebView) {
        check(supported)
        val id = name ?: run {
            val store = ProfileStore.getInstance()
            for (stale in store.allProfileNames.filter { it.startsWith(PREFIX) }) {
                runCatching { store.deleteProfile(stale) }
            }
            (PREFIX + UUID.randomUUID()).also { name = it }
        }
        WebViewCompat.setProfile(web, id)
    }

    fun clear() {
        val id = name ?: return
        name = null
        val store = ProfileStore.getInstance()
        val profile = store.getProfile(id) ?: return
        WebStorageCompat.deleteBrowsingData(profile.webStorage) {
            runCatching { store.deleteProfile(id) }
        }
    }

    private companion object {
        const val PREFIX = "ts_private_"
    }
}
