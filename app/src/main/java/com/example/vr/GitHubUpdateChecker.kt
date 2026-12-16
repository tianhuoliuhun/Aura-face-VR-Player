package com.example.vr

import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Releases 在线检测更新工具。
 *
 * 请求 `tianhuoliuhun/Aura-face-VR-Player` 最新 Release，对比当前 `BuildConfig.VERSION_NAME`，
 * 解析出新版本 tag、更新说明与 APK / 发布页链接。
 */
object GitHubUpdateChecker {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/tianhuoliuhun/Aura-face-VR-Player/releases/latest"

    data class ReleaseInfo(
        val tagName: String,
        val htmlUrl: String,
        val apkDownloadUrl: String?,
        val notes: String,
    )

    sealed class CheckResult {
        data class UpdateAvailable(val release: ReleaseInfo) : CheckResult()
        data class UpToDate(val currentVersion: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    suspend fun checkLatest(
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): CheckResult = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "AuraLens-Android/$currentVersion")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext CheckResult.Error("HTTP $code")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tagName = json.optString("tag_name", "").trim()
            if (tagName.isEmpty()) {
                return@withContext CheckResult.Error("Invalid release metadata")
            }
            val htmlUrl = json.optString("html_url", "").trim()
            val notes = json.optString("body", "").trim()
            var apkUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name", "")
                    val dlUrl = item.optString("browser_download_url", "")
                    if (name.endsWith(".apk", ignoreCase = true) && dlUrl.isNotEmpty()) {
                        apkUrl = dlUrl
                        break
                    }
                }
            }
            if (isNewerVersion(tagName, currentVersion)) {
                CheckResult.UpdateAvailable(
                    ReleaseInfo(
                        tagName = tagName,
                        htmlUrl = htmlUrl,
                        apkDownloadUrl = apkUrl,
                        notes = notes,
                    )
                )
            } else {
                CheckResult.UpToDate(currentVersion)
            }
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: "Network error")
        } finally {
            conn?.disconnect()
        }
    }

    /** 语义化版本对比（忽略 `v`/`V` 前缀与 `-beta` 等后缀），仅当远端严格大于本地时返回 true */
    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = parseNumericParts(remoteTag)
        val localParts = parseNumericParts(currentVersion)
        if (remoteParts.isEmpty() || localParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }

    private fun parseNumericParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        return cleaned.split('.').mapNotNull { it.trim().toIntOrNull() }
    }
}
