package com.subtitleedit.translation

import android.content.Context
import android.content.res.Resources
import com.subtitleedit.R
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.realtime.GemmaCaptionTranslator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/** Preview sessions dispatch by the explicit provider. Local requests never fall through to HTTP. */
internal object OnlinePageTranslation {
    private val client = PageTranslationHttpClient()

    fun systemLocale(): Locale = Resources.getSystem().configuration.locales[0] ?: Locale.getDefault()

    private fun credentials(context: Context, engine: TranslationEngine): PageTranslationCredentials {
        if (engine != PageTranslationEngine.BAIDU) return PageTranslationCredentials()
        val settings = SettingsManager.getInstance(context)
        return PageTranslationCredentials(settings.getPageTranslationBaiduAppId(), settings.getPageTranslationBaiduSecretKey())
    }

    fun isBaiduConfigured(context: Context): Boolean = credentials(context, PageTranslationEngine.BAIDU).isBaiduConfigured

    // Live speech can be a single word. Let the provider detect it when ASR is automatic.
    // Never write captions to the document cache.
    suspend fun translateCaption(context: Context, text: String, options: PageTranslationOptions): String {
        val keys = credentials(context, options.engine)
        val engine = options.engine as PageTranslationEngine
        return client.translate(engine, text, options.source, options.target, keys)
    }

    fun openPreview(
        context: Context, options: PageTranslationOptions, locale: Locale,
        sessionId: Long? = if (options.engine is GemmaCaptionEngine) QuickTranslationDeployment.shared.session() else null,
    ): Session {
        val credentials = credentials(context, options.engine)
        return Session(
            options = options,
            locale = locale,
            credentials = credentials,
            client = client,
            textCache = TextTranslationCache(File(context.cacheDir, "text_translation")),
            local = if (options.engine is GemmaCaptionEngine) GemmaCaptionTranslator(context.applicationContext) else null,
            sessionId = sessionId,
        )
    }

    internal class Session(
        options: PageTranslationOptions,
        locale: Locale,
        private val credentials: PageTranslationCredentials,
        private val client: PageTranslationHttpClient,
        private val textCache: TextTranslationCache,
        private val local: GemmaCaptionTranslator? = null,
        private val sessionId: Long? = null,
    ) : PageTranslationSession, Closeable {
        val plan = options.plan(locale)
        private var identifier: PageTranslationLanguageIdentifier? = null
        override var issue = if (options.engine == PageTranslationEngine.BAIDU && !credentials.isBaiduConfigured) {
            PageTranslationIssue.BAIDU_MISSING
        } else null
            private set

        override suspend fun identifyLanguage(text: String): PageTranslationLanguage? {
            val active = identifier ?: PageTranslationLanguageIdentifier().also { identifier = it }
            return active.identify(text, plan.systemLanguage)
        }

        override suspend fun translate(text: String, source: PageTranslationLanguage): String {
            if (!plan.canTranslate(source) || issue != null) return text
            return try {
                when (val engine = plan.options.engine) {
                    is PageTranslationEngine -> client.translate(engine, text, source, plan.options.target, credentials)
                    is GemmaCaptionEngine -> translateLocal(text, source, engine)
                }
            } catch (failure: TranslationServiceException) {
                issue = failure.issue
                text
            } catch (_: IOException) {
                issue = PageTranslationIssue.UNAVAILABLE
                text
            }
        }

        private suspend fun translateLocal(
            text: String, source: PageTranslationLanguage, engine: GemmaCaptionEngine,
        ): String {
            val translator = checkNotNull(local)
            return QuickTranslationDeployment.shared.run(checkNotNull(sessionId)) {
                val problem = translator.issue(engine)
                if (problem != null) throw TranslationServiceException(PageTranslationIssue.forModel(problem))
                try {
                    withTimeoutOrNull(120_000) {
                        translator.translatePage(text, source, plan.options.target, engine)
                    }?.takeIf { it.isNotBlank() } ?: throw TranslationServiceException(PageTranslationIssue.LOCAL)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    throw TranslationServiceException(PageTranslationIssue.LOCAL)
                }
            }
        }

        override suspend fun translateDocumentChunk(text: String, source: PageTranslationLanguage): String {
            if (!plan.canTranslate(source) || issue != null) return text
            val routeKey = plan.options.cacheKey(source)
            textCache.get(routeKey, text)?.let { return it }
            return translate(text, source).also {
                if (issue == null && it.isNotBlank()) textCache.put(routeKey, text, it)
            }
        }

        override fun close() {
            identifier?.close()
        }
    }
}

internal enum class PageTranslationIssue(val message: Int) {
    BAIDU_MISSING(R.string.page_translation_baidu_credentials_required),
    BAIDU_AUTH(R.string.page_translation_baidu_auth_failed),
    RATE_LIMIT(R.string.page_translation_rate_limit),
    LOCAL(R.string.page_translation_gemma_unavailable),
    INTERRUPTED(R.string.page_translation_gemma_interrupted),
    CPU_MISSING(R.string.realtime_subtitle_gemma_cpu_missing),
    NPU_MISSING(R.string.realtime_subtitle_gemma_npu_missing),
    NPU_UNSUPPORTED(R.string.realtime_subtitle_gemma_npu_unsupported),
    NEEDS_64_BIT(R.string.realtime_subtitle_gemma_64bit),
    UNAVAILABLE(R.string.page_translation_unavailable);

    companion object {
        fun forModel(message: Int) = entries.firstOrNull { it.message == message } ?: LOCAL
    }

    val needsSettings: Boolean get() = this == BAIDU_MISSING || this == BAIDU_AUTH
}

internal class TranslationServiceException(val issue: PageTranslationIssue) : IOException(issue.name)

internal class PageTranslationCredentials(
    val baiduAppId: String = "",
    val baiduSecretKey: String = "",
) {
    val isBaiduConfigured: Boolean get() = baiduAppId.isNotBlank() && baiduSecretKey.isNotBlank()
}

internal class PageTranslationHttpClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(java.time.Duration.ofSeconds(15))
        .readTimeout(java.time.Duration.ofSeconds(30))
        .writeTimeout(java.time.Duration.ofSeconds(30))
        .followRedirects(false)
        .build(),
    private val googleEndpoint: String = "https://translate.googleapis.com/translate_a/single",
    private val baiduEndpoint: String = "https://fanyi-api.baidu.com/api/trans/vip/translate",
) {
    private val baiduLock = Mutex()
    private var lastBaiduRequest: Long? = null

    suspend fun translate(
        engine: PageTranslationEngine,
        text: String,
        source: PageTranslationLanguage?,
        target: PageTranslationLanguage,
        credentials: PageTranslationCredentials,
    ): String = withContext(Dispatchers.IO) {
        when (engine) {
            PageTranslationEngine.GOOGLE -> translateGoogle(text, source, target)
            PageTranslationEngine.BAIDU -> baiduLock.withLock {
                // Space requests for standard accounts, including overlapping previews.
                lastBaiduRequest?.let { delay(1000 - (System.nanoTime() - it) / 1_000_000) }
                lastBaiduRequest = System.nanoTime()
                translateBaidu(text, source, target, credentials)
            }
        }
    }

    private suspend fun translateGoogle(text: String, source: PageTranslationLanguage?, target: PageTranslationLanguage): String {
        val url = googleEndpoint.toHttpUrl().newBuilder()
            .addQueryParameter("client", "dict-chrome-ex")
            .addQueryParameter("sl", source?.googleCode() ?: "auto")
            .addQueryParameter("tl", target.googleCode())
            .addQueryParameter("dt", "t")
            .addQueryParameter("q", text)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .get()
            .build()
        val body = execute(request)
        val chunks = JSONArray(body).optJSONArray(0) ?: error("Google Translate returned no sentences")
        return buildString {
            for (index in 0 until chunks.length()) {
                (chunks.optJSONArray(index)?.opt(0) as? String)?.let(::append)
            }
        }.ifBlank { error("Google Translate returned an empty result") }
    }

    private suspend fun translateBaidu(
        text: String,
        source: PageTranslationLanguage?,
        target: PageTranslationLanguage,
        credentials: PageTranslationCredentials,
    ): String {
        if (!credentials.isBaiduConfigured) throw TranslationServiceException(PageTranslationIssue.BAIDU_MISSING)
        val salt = UUID.randomUUID().toString().replace("-", "").take(16)
        val sign = md5(credentials.baiduAppId + text + salt + credentials.baiduSecretKey)
        val body = FormBody.Builder()
            .add("q", text)
            .add("from", source?.baiduCode() ?: "auto")
            .add("to", target.baiduCode())
            .add("appid", credentials.baiduAppId)
            .add("salt", salt)
            .add("sign", sign)
            .build()
        val request = Request.Builder()
            .url(baiduEndpoint)
            .header("User-Agent", "SubtitleEditforAndroid")
            .post(body)
            .build()
        val json = JSONObject(execute(request))
        if (json.has("error_code")) {
            val issue = when (json.optString("error_code")) {
                "52003", "54001", "58000", "90107" -> PageTranslationIssue.BAIDU_AUTH
                "54003", "54005" -> PageTranslationIssue.RATE_LIMIT
                else -> PageTranslationIssue.UNAVAILABLE
            }
            throw TranslationServiceException(issue)
        }
        val results = json.optJSONArray("trans_result") ?: error("Baidu Translate returned no result")
        return buildString {
            for (index in 0 until results.length()) {
                if (index > 0) append('\n')
                append(results.getJSONObject(index).getString("dst"))
            }
        }.ifBlank { error("Baidu Translate returned an empty result") }
    }

    private suspend fun execute(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        if (it.code == 429) throw TranslationServiceException(PageTranslationIssue.RATE_LIMIT)
                        if (!it.isSuccessful) throw TranslationServiceException(PageTranslationIssue.UNAVAILABLE)
                        it.body?.string().orEmpty()
                    }
                })
            }
        })
    }

    private fun md5(value: String): String = MessageDigest.getInstance("MD5")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
