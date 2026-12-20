package com.subtitleedit.util

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import com.subtitleedit.ComposeDialogHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

object UpdateChecker {

    private const val API_VERSION_URL =
        "https://api.github.com/repositories/1169511048/contents/docs/version.json"
    private val versionUrls = listOf(
        "https://nihaina.github.io/SubtitleEditforAndroid/version.json",
        "https://nihaina.github.io/TsumugiSub/version.json",
        API_VERSION_URL
    )
    private const val ORIGINAL_RELEASES_URL =
        "https://github.com/nihaina/SubtitleEditforAndroid/releases/latest"

    // First used inside checkResult's IO block, keeping TLS setup off the startup thread.
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    data class UpdateInfo(
        val versionCode: Long,
        val versionName: String,
        val downloadUrl: String,
        val releaseNotes: String,
        val forceUpdate: Boolean
    )

    sealed interface CheckResult {
        data class UpdateAvailable(val update: UpdateInfo) : CheckResult
        data object UpToDate : CheckResult
        data object Failure : CheckResult
    }

    suspend fun check(activity: Activity): UpdateInfo? {
        return when (val result = checkResult(activity)) {
            is CheckResult.UpdateAvailable -> result.update
            CheckResult.UpToDate, CheckResult.Failure -> null
        }
    }

    suspend fun checkResult(activity: Activity): CheckResult = withContext(Dispatchers.IO) {
        try {
            val packageInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
            checkResult(PackageInfoCompat.getLongVersionCode(packageInfo), client)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CheckResult.Failure
        }
    }

    internal suspend fun checkResult(currentVersionCode: Long, client: OkHttpClient): CheckResult {
        for (url in versionUrls) {
            currentCoroutineContext().ensureActive()
            val result = checkSource(currentVersionCode, client, url)
            if (result != CheckResult.Failure) return result
        }
        return CheckResult.Failure
    }

    private fun checkSource(currentVersionCode: Long, client: OkHttpClient, url: String): CheckResult {
        return try {
            val useApi = url == API_VERSION_URL
            val request = Request.Builder()
                .url(url)
                .header("Accept", if (useApi) "application/vnd.github+json" else "application/json")
                .header("User-Agent", "SubtitleEdit-Android")
                .build()

            val document = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return CheckResult.Failure
                JSONObject(response.body?.string().orEmpty())
            }
            val json = if (useApi) decodeVersionFile(document) else document
            val remoteVersionCode = json.getLong("versionCode")
            if (remoteVersionCode <= currentVersionCode) return CheckResult.UpToDate

            CheckResult.UpdateAvailable(
                UpdateInfo(
                    versionCode = remoteVersionCode,
                    versionName = json.getString("versionName"),
                    downloadUrl = json.getString("downloadUrl"),
                    releaseNotes = json.optString("releaseNotes", "发现新版本"),
                    forceUpdate = json.optBoolean("forceUpdate", false)
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CheckResult.Failure
        }
    }

    private fun decodeVersionFile(document: JSONObject): JSONObject {
        require(document.getString("encoding") == "base64")
        val bytes = Base64.getMimeDecoder().decode(document.getString("content"))
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        // Follow a repository rename only for the original default release link.
        if (json.optString("downloadUrl") == ORIGINAL_RELEASES_URL) {
            val repoUrl = document.optString("html_url").substringBeforeLast("/blob/", "")
            if (repoUrl.startsWith("https://github.com/")) {
                json.put("downloadUrl", "$repoUrl/releases/latest")
            }
        }
        return json
    }

    fun showUpdateDialog(activity: Activity, update: UpdateInfo) {
        ComposeDialogHost.show(activity) { dialog ->
            UpdateAvailableDialog(
                update = update,
                onDismiss = dialog::dismiss,
                onDownload = {
                    dialog.dismiss()
                    runCatching {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl)))
                    }
                }
            )
        }
    }
}
