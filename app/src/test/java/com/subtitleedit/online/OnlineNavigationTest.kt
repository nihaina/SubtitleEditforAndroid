package com.subtitleedit.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnlineNavigationTest {
    @Test fun musicSitesUseDesktopPagesAndVideoLinksKeepTheirParameters() {
        assertEquals(true, OnlineNavigation.desktop("https://music.163.com/#/song?id=1", SiteMode.AUTO))
        assertEquals(true, OnlineNavigation.desktop(OnlineNavigation.QQ_PLAYER, SiteMode.AUTO))
        assertEquals(false, OnlineNavigation.desktop(OnlineNavigation.QQ, SiteMode.MOBILE))
        assertEquals(false, OnlineNavigation.desktop("https://y.qq.com.example.org", SiteMode.AUTO))
        assertEquals(false, OnlineNavigation.desktop(OnlineNavigation.BILIBILI, SiteMode.AUTO))
        assertEquals(OnlineNavigation.QQ, OnlineNavigation.siteUrl("https://y.qq.com/", SiteMode.AUTO))
        val mobile = "https://m.bilibili.com/video/BV1?p=2&t=5#chapter"
        val desktop = "https://www.bilibili.com/video/BV1?p=2&t=5#chapter"
        assertEquals(desktop, OnlineNavigation.siteUrl(mobile, SiteMode.DESKTOP))
        assertEquals(mobile, OnlineNavigation.siteUrl(desktop, SiteMode.MOBILE))
        assertEquals("https://www.bilibili.com", OnlineNavigation.siteUrl("https://m.bilibili.com", SiteMode.DESKTOP))
    }

    @Test fun streamingHeaderHasNoDurationAndUsesFloatStereoFrames() {
        val header = java.nio.ByteBuffer.wrap(OnlinePcmFormat.wavHeader(48000)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, header.capacity())
        assertEquals("RIFF", String(header.array(), 0, 4))
        assertEquals(-1, header.getInt(4))
        assertEquals("WAVEfmt ", String(header.array(), 8, 8))
        assertEquals(3, header.getShort(20).toInt())
        assertEquals(2, header.getShort(22).toInt())
        assertEquals(48000, header.getInt(24))
        assertEquals(48000 * 8, header.getInt(28))
        assertEquals(8, header.getShort(32).toInt())
        assertEquals(32, header.getShort(34).toInt())
        assertEquals("data", String(header.array(), 36, 4))
        assertEquals(-1, header.getInt(40))
        assertEquals(0, OnlinePcmFormat.FRAMES % 128)
        assertEquals(true, OnlinePcmFormat.BYTES <= 4096)
    }

    @Test fun addressesKeepThePathAndSearchUsesEncoding() {
        assertEquals("https://music.163.com/song?id=5#top", OnlineNavigation.resolve(" music.163.com/song?id=5#top "))
        assertEquals("https://audio.example.org/play", OnlineNavigation.resolve("Https：／／audio。example。org／play"))
        assertEquals("https://www.bing.com/search?q=%E9%9F%B3%E4%B9%90+%26+FM", OnlineNavigation.resolve("音乐 & FM"))
        assertEquals("https://a.example:8443", OnlineNavigation.origin("https://A.EXAMPLE:8443/path?q=1"))
        assertEquals("https://a.example", OnlineNavigation.origin("https://a.example:443"))
        assertEquals("https://xn--fsqu00a.xn--0zwm56d", OnlineNavigation.resolve("例子.测试"))
    }

    @Test fun netEaseSharedLinksRespectTheMobileChoiceAndPreserveTheTrack() {
        val shared = "https://y.music.163.com/m/song?id=42&from=share"
        val canonical = "https://music.163.com/#/song?id=42&from=share"
        assertEquals(canonical, OnlineNavigation.siteUrl(shared, SiteMode.AUTO))
        assertEquals(canonical, OnlineNavigation.siteUrl(canonical, SiteMode.AUTO))
        assertEquals(shared, OnlineNavigation.siteUrl(shared, SiteMode.MOBILE))
        assertEquals("https://music.163.com/#/playlist?id=13",
            OnlineNavigation.siteUrl("https://music.163.com/m/playlist?id=13", SiteMode.DESKTOP))
        for (url in listOf("https://music.163.com/m/song?invalid=2",
            "https://music.163.com.example.com/m/song?id=42", "https://music.163.com/song/media/outer/url?id=42")) {
            assertEquals(url, OnlineNavigation.siteUrl(url, SiteMode.AUTO))
        }
    }

    @Test fun neverPassArbitrarySchemesToTheWebViewOrAudioPort() {
        listOf("", "javascript:alert(1)", "intent://example.com", "file:///etc/passwd",
            "data:text/html,hello", "http://www.example.com", "content://com.test/data",
            "https://a.com@b.com", "https://bad.com\\@b.com", "https://host:99999",
            "https://host\n.injection", "//example.com").forEach {
            assertNull(it, OnlineNavigation.resolve(it))
            assertNull(it, OnlineNavigation.origin(it))
        }
    }
}
