package com.gradescan.local.domain.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

data class GitHubReleaseInfo(
    val tag: String,
    val name: String,
    val htmlUrl: String,
    val body: String,
    val prerelease: Boolean,
    val publishedAt: String?,
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val currentVersion: String, val latest: GitHubReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String, val latestTag: String?) : UpdateCheckResult()
    data class Failure(val message: String) : UpdateCheckResult()
}

/**
 * User-initiated GitHub Release update check. There is no background polling and no student,
 * roster or grade data is sent. Only an anonymous GET to the public GitHub API is made.
 */
object GitHubReleaseChecker {
    const val OWNER = "Gr402"
    const val REPO = "grade-scan-app"
    const val REPO_URL = "https://github.com/$OWNER/$REPO"
    const val RELEASES_PAGE_URL = "$REPO_URL/releases"
    const val RELEASES_API_URL = "https://api.github.com/repos/$OWNER/$REPO/releases?per_page=30"
    const val RELEASES_ASSET_PATH = "$REPO_URL/releases/download"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    suspend fun checkForUpdate(currentVersion: String): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            try {
                val releases = parseReleases(fetch(RELEASES_API_URL, currentVersion))
                evaluate(currentVersion, releases)
            } catch (e: SocketTimeoutException) {
                UpdateCheckResult.Failure("连接 GitHub 超时，请检查网络后重试。")
            } catch (e: UnknownHostException) {
                UpdateCheckResult.Failure("无法解析 GitHub 域名，请检查网络后重试。")
            } catch (e: HttpStatusException) {
                UpdateCheckResult.Failure(httpFailureMessage(e.code))
            } catch (e: JSONException) {
                UpdateCheckResult.Failure("GitHub 返回了无法识别的更新信息，请稍后重试。")
            } catch (e: IOException) {
                UpdateCheckResult.Failure("网络请求失败：${e.message ?: e.javaClass.simpleName}")
            }
        }

    private fun httpFailureMessage(code: Int): String = when (code) {
        403, 429 -> "GitHub API 暂时限制了请求（HTTP $code），可能是未登录访问次数达到上限，请稍后再试。"
        404 -> "未找到 GitHub 发布信息（HTTP 404）。"
        else -> "GitHub 返回 HTTP $code，请稍后再试。"
    }

    private fun fetch(urlText: String, currentVersion: String): String {
        val url = URL(urlText)
        require(url.protocol == "https") { "仅允许访问 HTTPS" }
        val connection = url.openConnection() as? HttpURLConnection
            ?: throw IOException("无法建立网络连接")
        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("User-Agent", "GradeScanLocal/$currentVersion (Android)")
            val code = connection.responseCode
            if (code !in 200..299) throw HttpStatusException(code)
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Parses a GitHub `/releases` JSON array. Drafts and entries without a version tag are
     * ignored. The HTML URL is constrained to github.com so it is safe to open externally.
     */
    fun parseReleases(jsonText: String): List<GitHubReleaseInfo> {
        val array = JSONArray(jsonText)
        val result = ArrayList<GitHubReleaseInfo>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue
            val tag = obj.optString("tag_name").trim()
            if (tag.isEmpty()) continue
            val rawUrl = obj.optString("html_url").trim()
            val htmlUrl = if (rawUrl.startsWith("https://github.com/")) rawUrl else RELEASES_PAGE_URL
            result.add(
                GitHubReleaseInfo(
                    tag = tag,
                    name = obj.optString("name").trim().ifEmpty { tag },
                    htmlUrl = htmlUrl,
                    body = obj.optString("body").orEmpty(),
                    prerelease = obj.optBoolean("prerelease", false),
                    publishedAt = obj.optString("published_at").trim().takeIf { it.isNotEmpty() },
                )
            )
        }
        return result
    }

    /**
     * Selects the greatest supported version among all releases (including pre-releases) and
     * reports an update only when it is strictly newer than [currentVersion].
     */
    fun evaluate(currentVersion: String, releases: List<GitHubReleaseInfo>): UpdateCheckResult {
        if (VersionMath.compare(currentVersion, currentVersion) == null) {
            return UpdateCheckResult.Failure("无法识别当前版本号：$currentVersion")
        }
        val valid = releases.filter { VersionMath.compare(it.tag, it.tag) != null }
        if (valid.isEmpty()) {
            return UpdateCheckResult.Failure("没有找到带版本号的 GitHub Release，可在 Releases 页面手动查看。")
        }
        val latest = valid.maxWithOrNull { a, b -> VersionMath.compare(a.tag, b.tag) ?: 0 }!!
        return if (VersionMath.isNewer(latest.tag, currentVersion)) {
            UpdateCheckResult.UpdateAvailable(currentVersion, latest)
        } else {
            UpdateCheckResult.UpToDate(currentVersion, latest.tag)
        }
    }

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")
}
