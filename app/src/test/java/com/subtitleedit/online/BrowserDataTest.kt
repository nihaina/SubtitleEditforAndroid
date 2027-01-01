package com.subtitleedit.online

import org.junit.Assert.*
import org.junit.Test

class BrowserDataTest {
    @Test fun audioCompatibilityMigrationAndExactHttpsOrigins() {
        assertEquals(AudioCompatibility.AUTO, BrowserOptions.decode("""{"audio":"USB"}""").compatibility)
        assertEquals(AudioCompatibility.AUTO, BrowserOptions.decode("""{"compatibility":"invalid"}""").compatibility)
        val options = BrowserOptions(compatibility = AudioCompatibility.ORIGINAL, audioSites = mapOf(
            "https://a.example" to AudioCompatibility.ANONYMOUS,
            "https://a.example:8443" to AudioCompatibility.AUTO,
        ))
        assertEquals(options, BrowserOptions.decode(options.encode()))
        val invalid = BrowserOptions.decode("""{"audioSites":{
            "file:///tmp": "AUTO", "https://example.org/path?key=keep-out":"ORIGINAL",
            "https://appassets.androidplatform.net": "AUTO", "https://*.test":"ANONYMOUS",
            "https://user@foo.example":"AUTO", "https://other.example":"BAD_MODE"}}""")
        assertTrue(invalid.audioSites.isEmpty())
        assertNull(audioOrigin(OnlineNavigation.TEST_URL))
        assertEquals("https://y.music.163.com", audioOrigin("https://Y.music.163.com:443/m/song?id=1#part"))
        assertNotEquals(audioOrigin("https://m.bilibili.com/"), audioOrigin("https://www.bilibili.com/"))
        assertFalse(options.copy(audioSites = mapOf("https://some.test/?key=private" to AudioCompatibility.AUTO))
            .encode().contains("private"))
    }

    @Test fun optionsSurviveReopeningWithoutDrifting() {
        val options = BrowserOptions(
            engine = SearchEngine.BAIDU, theme = BrowserTheme.DARK, home = "https://example.org/a", mode = SiteMode.MOBILE,
            siteModes = mapOf("https://www.bilibili.com" to SiteMode.DESKTOP),
            newWindows = false,
            addressBottom = true, compact = true, swipeTabs = false, buttons = listOf(ToolbarAction.HISTORY,
                ToolbarAction.NEW, ToolbarAction.FIND), tabList = true, restoreTabs = true, history = false,
            script = false, images = false, thirdPartyCookies = true, textZoom = 130, darkPages = true,
            audio = OnlineRoute.USB
        )
        assertEquals(options, BrowserOptions.decode(options.encode()))
        assertEquals(BrowserOptions(), BrowserOptions.decode(null))
        assertEquals(BrowserOptions(), BrowserOptions.decode("oops"))
    }

    @Test fun unsupportedOptionsAndInvalidSavedUrlsDoNotReachWebView() {
        val restored = BrowserOptions.decode("""{"engine":"old","audio":"none","home":"file:///etc/passwd",
            "volume":301,"textZoom":0,"buttons":"SHARE,SHARE,NEW"}""")
        assertEquals(SearchEngine.BING, restored.engine)
        assertEquals("", restored.home)
        assertFalse(restored.encode().contains("\"volume\""))
        assertEquals(50, restored.textZoom)
        assertEquals(OnlineRoute.WEB, restored.audio)
        assertEquals(defaultButtons, restored.buttons)
        assertEquals(emptyList<WebPage>(), PageLists.decode("""[null,4,["javascript:0","x"],["https://u:p@foo.com","x"]]"""))
        assertEquals(defaultShortcuts, PageLists.decode("oops", defaultShortcuts))
        assertTrue(PageLists.decode("[]", defaultShortcuts).isEmpty())
    }

    @Test fun choosingAnExistingShortcutSwapsItsSlot() {
        val options = BrowserOptions()
        assertEquals(listOf(ToolbarAction.NEW, ToolbarAction.BACK, ToolbarAction.HOME),
            options.withButton(0, ToolbarAction.NEW).buttons)
        assertEquals(listOf(ToolbarAction.HOME, ToolbarAction.AUDIO, ToolbarAction.NEW),
            options.withButton(1, ToolbarAction.AUDIO).buttons)
    }

    @Test fun pageEditingKeepsTheOrderAndNeverDuplicatesUrls() {
        val page = WebPage("https://example.org/", "  网址  ")
        val all = PageLists.save(defaultShortcuts, page, defaultShortcuts[1].url)
        assertEquals(4, all.size)
        assertEquals("网址", all[1].name)
        assertEquals(all, PageLists.save(all, page, null))
        assertEquals(all, PageLists.decode(PageLists.encode(all)))
        assertEquals(all, PageLists.save(all, WebPage(OnlineNavigation.TEST_URL, "测试"), null))
    }

    @Test fun localSearchAndVisitListAreBounded() {
        val page = WebPage("https://example.org/", "Music", 3)
        var pages = emptyList<WebPage>()
        repeat(300) { pages = PageLists.visit(pages, WebPage("https://example.org/$it", "title", it.toLong())) }
        assertEquals(PageLists.MAX_HISTORY, pages.size)
        assertEquals(299L, pages.first().time)
        val visited = PageLists.visit(PageLists.visit(pages, page), page.copy(time = 4))
        assertEquals(1, visited.count { it.url == page.url })
        assertTrue(visited.first().matches("MUSIC"))
        assertTrue(visited.first().matches("EXAMPLE"))
        assertEquals(4L, visited.first().time)
        assertEquals(visited, PageLists.visit(visited, WebPage(OnlineNavigation.TEST_URL, "test")))
    }

    @Test fun searchIsOnlyUsedForTheOmnibox() {
        assertEquals("https://www.baidu.com/s?wd=a+b", OnlineNavigation.resolve("a b", SearchEngine.BAIDU))
        assertEquals("https://www.google.com/search?q=hello%2C+world", OnlineNavigation.resolve("hello, world", SearchEngine.GOOGLE))
        assertEquals("https://duckduckgo.com/?q=a%2Bb", OnlineNavigation.resolve("a+b", SearchEngine.DUCKDUCKGO))
        assertNull(OnlineNavigation.resolve("word", allowSearch = false))
        assertNull(OnlineNavigation.resolve("javascript:void(0)", SearchEngine.BING))
        assertNull(OnlineNavigation.resolve("http://plain.example", SearchEngine.BAIDU))
        assertEquals("https://foo.example", OnlineNavigation.resolve("foo.example", allowSearch = false))
        assertEquals("https://www.bing.com/search?q=v1.0+manual", OnlineNavigation.resolve("v1.0 manual"))
    }

    @Test fun siteSettingsUseExactOriginsAndOnlyKnownMobileAliases() {
        assertEquals("https://www.bilibili.com", OnlineNavigation.siteKey("https://m.bilibili.com/video/BV1"))
        assertEquals("https://example.org:8443", OnlineNavigation.siteKey("https://example.org:8443/page"))
        assertEquals("https://m.bilibili.com.example.org", OnlineNavigation.siteKey("https://m.bilibili.com.example.org/"))
        assertNull(OnlineNavigation.siteKey(OnlineNavigation.TEST_URL))
        val parsed = BrowserOptions.decode("""{"siteModes":{"https://a.example":"DESKTOP",
            "https://a.example/sub":"AUTO","javascript:":"MOBILE","https://b.example":"BAD"}}""")
        assertEquals(mapOf("https://a.example" to SiteMode.DESKTOP), parsed.siteModes)
    }
}
