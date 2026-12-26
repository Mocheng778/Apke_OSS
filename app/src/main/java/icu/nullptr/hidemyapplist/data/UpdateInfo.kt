package icu.nullptr.hidemyapplist.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class UpdateInfo(
    val versionName: String,
    val content: String,
    val downloadUrl: String,
)

private fun parseVersionNumbers(version: String): List<Int> =
    Regex("\\d+").findAll(version).mapNotNull { it.value.toIntOrNull() }.toList()

/**
 * 判断远端版本是否比当前版本更新。
 * 仅比较版本号中的数字段（v1.3.10 > v1.3.9），无法解析时退化为字符串比较。
 */
fun isVersionNewer(remoteVersion: String, currentVersion: String): Boolean {
    val remote = remoteVersion.trim().removePrefix("v").removePrefix("V")
    val current = currentVersion.trim().removePrefix("v").removePrefix("V")

    val remoteParts = parseVersionNumbers(remote)
    val currentParts = parseVersionNumbers(current)
    if (remoteParts.isEmpty() || currentParts.isEmpty()) {
        return remote != current
    }

    val maxSize = maxOf(remoteParts.size, currentParts.size)
    for (i in 0 until maxSize) {
        val r = remoteParts.getOrElse(i) { 0 }
        val c = currentParts.getOrElse(i) { 0 }
        if (r != c) return r > c
    }
    return false
}

/**
 * 读取 GitHub 最新 release。网络请求在 IO 线程执行，失败返回 null。
 * 显式设置 User-Agent / Accept 与超时，避免被 GitHub API 拒绝或静默卡住。
 */
suspend fun fetchLatestUpdate(): UpdateInfo? = withContext(Dispatchers.IO) {
    runCatching {
        val conn = (URL(AppConstants.UPDATE_CHECK_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "ApkeSU-UpdateChecker")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            instanceFollowRedirects = true
        }

        try {
            if (conn.responseCode !in 200..299) return@runCatching null

            val json = JSONObject(
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            )
            val tag = json.optString("tag_name").trim()
            if (tag.isEmpty()) return@runCatching null

            // 优先使用 release 中直接附带的 APK 下载链接
            var downloadUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name").endsWith(".apk", ignoreCase = true)) {
                        val url = asset.optString("browser_download_url")
                        if (url.isNotEmpty()) {
                            downloadUrl = url
                            break
                        }
                    }
                }
            }

            UpdateInfo(
                versionName = tag,
                content = json.optString("body"),
                downloadUrl = downloadUrl
                    ?: json.optString("html_url").ifBlank {
                        "https://github.com/Mocheng778/Apke_OSS/releases/latest"
                    },
            )
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}
