package com.drivesync.app.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.drivesync.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkApiAssetUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val htmlUrl: String
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: AppReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class NoReleasesYet(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

class AppUpdateManager(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Separate client without automatic redirect so we can strip Authorization header
    // when GitHub redirects private asset API calls to objects.githubusercontent.com / S3.
    private val noRedirectClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun getEffectiveRepo(): String {
        val override = prefs.getString(KEY_OVERRIDE_REPO, null)?.trim()
        return if (!override.isNullOrBlank()) override else BuildConfig.UPDATE_REPO
    }

    fun getEffectiveToken(): String {
        val override = prefs.getString(KEY_OVERRIDE_TOKEN, null)?.trim()
        return if (!override.isNullOrBlank()) override else BuildConfig.UPDATE_TOKEN
    }

    fun isPrivateChannelConfigured(): Boolean = getEffectiveToken().isNotBlank()

    fun saveCustomUpdateConfig(repo: String, token: String) {
        prefs.edit().apply {
            if (repo.isBlank()) remove(KEY_OVERRIDE_REPO) else putString(KEY_OVERRIDE_REPO, repo.trim())
            if (token.isBlank()) remove(KEY_OVERRIDE_TOKEN) else putString(KEY_OVERRIDE_TOKEN, token.trim())
        }.apply()
    }

    fun clearCustomUpdateConfig() {
        prefs.edit().clear().apply()
    }

    suspend fun checkForUpdate(
        currentVersionName: String = BuildConfig.VERSION_NAME
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val repo = getEffectiveRepo()
            val token = getEffectiveToken()
            if (repo.isBlank() || !repo.contains("/")) {
                return@withContext UpdateCheckResult.Error("尚未設定有效的更新來源")
            }

            val url = "https://api.github.com/repos/$repo/releases/latest"
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "DriveSync-Android/$currentVersionName")
            if (token.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }

            apiClient.newCall(reqBuilder.get().build()).execute().use { resp ->
                if (resp.code == 404) {
                    return@withContext UpdateCheckResult.NoReleasesYet(currentVersionName)
                }
                if (resp.code == 401 || resp.code == 403) {
                    return@withContext UpdateCheckResult.Error("更新權杖驗證失敗或已過期（HTTP ${resp.code}）")
                }
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("無法檢查更新（HTTP ${resp.code}）")
                }

                val json = JSONObject(bodyStr)
                val tagName = json.optString("tag_name", "").trim()
                val versionName = tagName.removePrefix("v").removePrefix("V")
                if (versionName.isBlank()) {
                    return@withContext UpdateCheckResult.Error("Release 版本格式異常")
                }

                if (!VersionComparator.isNewer(versionName, currentVersionName)) {
                    return@withContext UpdateCheckResult.UpToDate(currentVersionName)
                }

                val assets = json.optJSONArray("assets") ?: JSONArray()
                val apkAsset = pickBestApkAsset(assets)
                    ?: return@withContext UpdateCheckResult.Error("最新版本 $tagName 尚未附帶 APK 檔案")

                val info = AppReleaseInfo(
                    tagName = tagName,
                    versionName = versionName,
                    releaseNotes = json.optString("body", "").trim().ifBlank { "效能改善與問題修正。" },
                    apkDownloadUrl = apkAsset.getString("browser_download_url"),
                    apkApiAssetUrl = apkAsset.optString("url", ""),
                    apkFileName = apkAsset.optString("name", "DriveSync-$tagName.apk"),
                    apkSizeBytes = apkAsset.optLong("size", 0L),
                    htmlUrl = json.optString("html_url", "")
                )
                UpdateCheckResult.UpdateAvailable(info)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error("檢查更新失敗：${e.localizedMessage ?: e.javaClass.simpleName}")
        }
    }

    suspend fun downloadApk(
        release: AppReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { it.delete() }

        val safeName = release.apkFileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val targetFile = File(updatesDir, safeName)
        val tempFile = File(updatesDir, "$safeName.part")
        val token = getEffectiveToken()

        try {
            val finalDownloadUrl = if (token.isNotBlank() && release.apkApiAssetUrl.isNotBlank()) {
                resolvePrivateAssetDownloadUrl(release.apkApiAssetUrl, token)
            } else {
                release.apkDownloadUrl
            }

            // Presigned redirect URL (or public browser_download_url) must NOT carry GitHub Bearer token
            val downloadReq = Request.Builder()
                .url(finalDownloadUrl)
                .header("User-Agent", "DriveSync-Android/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            apiClient.newCall(downloadReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("下載更新失敗（HTTP ${resp.code}）")
                }
                val body = resp.body ?: throw IOException("下載回傳內容為空")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                var downloaded = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress(downloaded, totalBytes)
                        }
                        output.fd.sync()
                    }
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            targetFile
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }

    /**
     * Private GitHub release assets must be requested via the REST asset API URL with
     * `Accept: application/octet-stream` and `Authorization: Bearer <token>`.
     * GitHub responds with HTTP 302 pointing to a short-lived presigned storage URL.
     */
    private fun resolvePrivateAssetDownloadUrl(apiAssetUrl: String, token: String): String {
        val req = Request.Builder()
            .url(apiAssetUrl)
            .header("Accept", "application/octet-stream")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "DriveSync-Android/${BuildConfig.VERSION_NAME}")
            .get()
            .build()

        noRedirectClient.newCall(req).execute().use { resp ->
            if (resp.code in 301..308) {
                return resp.header("Location")
                    ?: throw IOException("GitHub 未回傳下載重新導向位址")
            }
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("私密更新權杖無權下載此版本（HTTP ${resp.code}）")
            }
            throw IOException("無法取得私密更新檔位址（HTTP ${resp.code}）")
        }
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun pickBestApkAsset(assets: JSONArray): JSONObject? {
        val apks = mutableListOf<JSONObject>()
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name", "")
            if (name.endsWith(".apk", ignoreCase = true)) {
                apks += item
            }
        }
        if (apks.isEmpty()) return null
        return apks.firstOrNull { !it.optString("name", "").contains("debug", ignoreCase = true) }
            ?: apks.first()
    }

    companion object {
        private const val PREFS_NAME = "drivesync_updater"
        private const val KEY_OVERRIDE_REPO = "override_repo"
        private const val KEY_OVERRIDE_TOKEN = "override_token"
    }
}
