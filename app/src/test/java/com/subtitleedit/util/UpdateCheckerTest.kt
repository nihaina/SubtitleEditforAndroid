package com.subtitleedit.util

import com.subtitleedit.util.UpdateChecker.CheckResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.Base64

class UpdateCheckerTest {
    private val pages = "https://nihaina.github.io/SubtitleEditforAndroid/version.json"
    private val api = "https://api.github.com/repositories/1169511048/contents/docs/version.json"
    private val original = "https://github.com/nihaina/SubtitleEditforAndroid/releases/latest"
    private val requests = mutableListOf<Request>()

    @Test
    fun pagesUpdateUsesOnlyPages() {
        val result = check { 200 to version() }
        assertEquals(listOf(pages), requests.map { it.url.toString() })
        assertEquals(original, (result as CheckResult.UpdateAvailable).update.downloadUrl)
    }

    @Test
    fun sameOrOlderVersionDoesNotTriggerApi() {
        for (code in listOf(19, 18)) {
            assertEquals(CheckResult.UpToDate, check { 200 to """{"versionCode":$code}""" })
        }
        assertEquals(listOf(pages, pages), requests.map { it.url.toString() })
    }

    @Test
    fun missingPagesUsesRepositoryIdAndRenamedReleaseLink() {
        val result = check { url ->
            if (url == pages) 404 to "" else 200 to contents(version())
        }
        assertEquals(listOf(pages, api), requests.map { it.url.toString() })
        assertEquals("application/vnd.github+json", requests.last().header("Accept"))
        assertEquals(
            UpdateChecker.UpdateInfo(20, "1.3.0", "https://github.com/nihaina/NewName/releases/latest", "修复问题", true),
            (result as CheckResult.UpdateAvailable).update
        )
    }

    @Test
    fun timeoutCanFallBackToUpToDate() {
        val result = check { url ->
            if (url == pages) throw SocketTimeoutException()
            200 to contents("""{"versionCode":19}""")
        }
        assertEquals(CheckResult.UpToDate, result)
        assertEquals(listOf(pages, api), requests.map { it.url.toString() })
    }

    @Test
    fun invalidPagesResponseFallsBackAndKeepsCustomDownloadLink() {
        val custom = "https://example.org/app.apk"
        val result = check { url ->
            if (url == pages) 200 to "<html>error</html>" else 200 to contents(version(custom))
        }
        assertEquals(custom, (result as CheckResult.UpdateAvailable).update.downloadUrl)
        assertEquals(listOf(pages, api), requests.map { it.url.toString() })
    }

    @Test
    fun incompleteUpdateAndRateLimitedApiReturnFailure() {
        val result = check { url ->
            if (url == pages) 200 to """{"versionCode":20}""" else 403 to ""
        }
        assertEquals(CheckResult.Failure, result)
        assertEquals(listOf(pages, api), requests.map { it.url.toString() })
    }

    @Test
    fun cancellationDoesNotStartFallback() {
        assertThrows(CancellationException::class.java) {
            check { throw CancellationException() }
        }
        assertEquals(listOf(pages), requests.map { it.url.toString() })
    }

    private fun version(url: String = original) = """
        {"versionCode":20,"versionName":"1.3.0","downloadUrl":"$url",
         "releaseNotes":"修复问题","forceUpdate":true}
    """.trimIndent()

    private fun contents(json: String) = JSONObject()
        .put("encoding", "base64")
        .put("content", Base64.getEncoder().encodeToString(json.toByteArray()).chunked(60).joinToString("\n"))
        .put("html_url", "https://github.com/nihaina/NewName/blob/main/docs/version.json")
        .toString()

    private fun check(respond: (String) -> Pair<Int, String>): CheckResult = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val (code, body) = respond(request.url.toString())
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("test")
                .body(body.toResponseBody())
                .build()
        }.build()
        UpdateChecker.checkResult(19L, client)
    }
}
