package com.subtitleedit.translation

import com.subtitleedit.translation.PageTranslationLanguage.Companion.CHINESE
import com.subtitleedit.translation.PageTranslationLanguage.Companion.ENGLISH
import java.security.MessageDigest
import java.util.Locale
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlinePageTranslationTest {
    @get:Rule val temp = TemporaryFolder()

    private fun session(server: MockWebServer, engine: PageTranslationEngine, keys: PageTranslationCredentials = PageTranslationCredentials()) =
        OnlinePageTranslation.Session(
            PageTranslationOptions(ENGLISH, CHINESE, engine), Locale.ENGLISH, keys,
            PageTranslationHttpClient(
                googleEndpoint = server.url("/google").toString(),
                baiduEndpoint = server.url("/baidu").toString(),
            ),
            TextTranslationCache(temp.root),
        )

    @Test fun googleParsesChromeExtensionResponseAndSendsProviderCodes() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("[[[\"你好\",\"hello\",null,null,1]],null,\"en\"]"))
            server.start()
            val endpoint = server.url("/translate_a/single").toString()
            val client = PageTranslationHttpClient(googleEndpoint = endpoint)

            assertEquals("你好", client.translate(
                PageTranslationEngine.GOOGLE, "hello", ENGLISH, CHINESE, PageTranslationCredentials(),
            ))
            val request = server.takeRequest()
            assertEquals("dict-chrome-ex", request.requestUrl?.queryParameter("client"))
            assertEquals("en", request.requestUrl?.queryParameter("sl"))
            assertEquals("zh-CN", request.requestUrl?.queryParameter("tl"))
            assertEquals("hello", request.requestUrl?.queryParameter("q"))
        }
    }

    @Test fun baiduSignsFormRequestAndParsesTranslationResult() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{\"from\":\"en\",\"to\":\"zh\",\"trans_result\":[{\"src\":\"hello\",\"dst\":\"你好\"}]}"))
            server.start()
            val endpoint = server.url("/translate").toString()
            val credentials = PageTranslationCredentials("app-id", "secret")
            val input = "hello & 你好 + %?"
            val client = PageTranslationHttpClient(baiduEndpoint = endpoint)

            assertEquals("你好", client.translate(
                PageTranslationEngine.BAIDU, input, ENGLISH, CHINESE, credentials,
            ))
            val request = server.takeRequest()
            val form = ("http://localhost/?" + request.body.readUtf8()).toHttpUrl()
            val salt = form.queryParameter("salt")!!
            assertEquals("app-id", form.queryParameter("appid"))
            assertEquals(input, form.queryParameter("q"))
            assertEquals("POST", request.method)
            assertTrue("secret" !in form.toString())
            assertEquals("en", form.queryParameter("from"))
            assertEquals("zh", form.queryParameter("to"))
            assertEquals(md5("app-id$input${salt}secret"), form.queryParameter("sign"))
            assertTrue(request.getHeader("User-Agent").orEmpty().contains("SubtitleEditforAndroid"))
        }
    }

    @Test fun bothEnginesDetectShortAutomaticCaptionsUsingTheProvider() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""[[["是"]]]"""))
            server.enqueue(MockResponse().setBody("""{"trans_result":[{"dst":"是"}]}"""))
            val endpoint = server.url("/live").toString()
            val client = PageTranslationHttpClient(googleEndpoint = endpoint, baiduEndpoint = endpoint)
            for (engine in PageTranslationEngine.entries) {
                assertEquals("是", client.translate(engine, "Yes", null, CHINESE, PageTranslationCredentials("id", "key")))
            }
            assertEquals("auto", server.takeRequest().requestUrl?.queryParameter("sl"))
            val form = ("http://localhost/?" + server.takeRequest().body.readUtf8()).toHttpUrl()
            assertEquals("auto", form.queryParameter("from"))
        }
    }

    @Test fun baiduNeedsBothCredentialsBeforeAnyRequestOrCacheHit() = runBlocking {
        MockWebServer().use { server ->
            val keys = PageTranslationCredentials("app-id", " ")
            session(server, PageTranslationEngine.BAIDU, keys).use {
                val result = TextDocumentPreviewer().preview("Hello", it.plan, it) { _, _ -> -1 }
                assertEquals(PageTranslationIssue.BAIDU_MISSING, result.issue)
                assertEquals("Hello", result.text)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun baiduInvalidSignatureOffersSettingsAndStopsTheBatch() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"error_code":"54001","error_msg":"Invalid Sign"}"""))
            server.enqueue(MockResponse().setResponseCode(500))
            session(server, PageTranslationEngine.BAIDU, PageTranslationCredentials("id", "key")).use {
                val entries = listOf("Hi", "Rain").map { name -> DirectoryTranslationEntry(name, name, true) }
                val result = DirectoryNamePreviewer().preview(entries, it.plan, it) { _, _ -> error("Unexpected preview") }
                assertEquals(PageTranslationIssue.BAIDU_AUTH, result.issue)
                assertTrue(result.hasFailures)
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun rateLimitStopsRequestsAndPreservesRemainingParagraphs() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""[[["你"],["好"]]]"""))
            server.enqueue(MockResponse().setResponseCode(429))
            server.enqueue(MockResponse().setResponseCode(500))
            session(server, PageTranslationEngine.GOOGLE).use {
                val result = TextDocumentPreviewer().preview("Hello\n\nTwo\n\nThree", it.plan, it) { _, _ -> -1 }
                assertEquals("你好\n\nTwo\n\nThree", result.text)
                assertEquals(PageTranslationIssue.RATE_LIMIT, result.issue)
            }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun documentCacheSeparatesEnginesAndReusesOnlySuccessfulTranslations() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""[[["你好"]]]"""))
            server.enqueue(MockResponse().setBody("""{"trans_result":[{"dst":"您好"},{"dst":"世界"}]}"""))
            server.enqueue(MockResponse().setResponseCode(500))
            session(server, PageTranslationEngine.GOOGLE).use {
                assertEquals("你好", it.translateDocumentChunk("hello", ENGLISH))
            }
            session(server, PageTranslationEngine.BAIDU, PageTranslationCredentials("id", "key")).use {
                assertEquals("您好\n世界", it.translateDocumentChunk("hello", ENGLISH))
            }
            session(server, PageTranslationEngine.GOOGLE).use {
                assertEquals("你好", it.translateDocumentChunk("hello", ENGLISH))
            }
            assertEquals(2, server.requestCount)
        }
    }

    private fun md5(value: String): String = MessageDigest.getInstance("MD5")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
