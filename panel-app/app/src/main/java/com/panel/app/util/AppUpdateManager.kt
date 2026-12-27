package com.panel.app.util

import com.panel.app.BuildConfig
import com.panel.app.data.remote.NetworkClient
import com.panel.app.data.remote.api.GitHubReleaseApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AppUpdateInfo(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val latestVersion: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val downloadUrl: String?,
    val releasePageUrl: String,
    val publishedAt: String,
    // Release 挂载的全部 APK 资产（standard/full 双版本），供更新弹窗展示手动选择
    val apkAssets: List<ApkAsset> = emptyList()
)

/** Release 中的一个 APK 资产 */
data class ApkAsset(
    val name: String,
    val url: String,
    val sizeBytes: Long
)

object AppUpdateManager {
    private const val GITHUB_OWNER = "LiYiCha"
    private const val GITHUB_REPO = "App-Panel"
    const val GITHUB_REPO_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"
    private const val GITHUB_API_BASE = "https://api.github.com/"

    // GitHub API 默认使用全局 unsafeOkHttpClient（10s 连接 / 20s 读取）
    // 国内网络访问 GitHub 常超时，提供备用 API 代理。注意格式必须是「完整 URL 前缀」
    // （gh-proxy.com/https://api.github.com/...），替换域名的写法会 404；
    // 2026-10 实测：ghfast.top/ghproxy.net 仅代理文件下载，不支持 API（403）
    private const val GITHUB_API_FALLBACK = "https://gh-proxy.com/https://api.github.com/"

    private val api: GitHubReleaseApi by lazy {
        NetworkClient.buildRetrofit(GITHUB_API_BASE).create(GitHubReleaseApi::class.java)
    }

    private val apiFallback: GitHubReleaseApi by lazy {
        NetworkClient.buildRetrofit(GITHUB_API_FALLBACK).create(GitHubReleaseApi::class.java)
    }

    /**
     * 检查 GitHub 仓库最新发布的 Release 版本
     */
    suspend fun checkForUpdate(): Result<AppUpdateInfo> = withContext(Dispatchers.IO) {
        // 调试控制台：检查更新单独成链，GitHub 主/备请求都归入该链路
        com.panel.app.data.logger.AppLogger.beginTrace("检查更新")
        try {
            // 优先直连 GitHub，异常或非 2xx（如 403 限流）时走 gh-proxy.com API 代理
            val resp = runCatching { api.getLatestRelease(GITHUB_OWNER, GITHUB_REPO) }
                .takeIf { it.isSuccess && it.getOrNull()?.isSuccessful == true }
                ?.getOrNull()
                ?: apiFallback.getLatestRelease(GITHUB_OWNER, GITHUB_REPO)
            if (resp.isSuccessful && resp.body() != null) {
                val release = resp.body()!!
                val currentVer = BuildConfig.VERSION_NAME
                val flavor = BuildConfig.FLAVOR
                val latestTag = release.tag_name.trim().removePrefix("v").removePrefix("V")
                val cleanCurrent = currentVer.trim().removePrefix("v").removePrefix("V")

                val hasNew = isVersionNewer(cleanCurrent, latestTag)
                // 双 flavor 发布（standard/full）：优先匹配当前变体的 APK，兼容旧版无 flavor 后缀的单 APK
                val apkList = release.assets?.filter { it.name.endsWith(".apk", ignoreCase = true) } ?: emptyList()
                val apkAsset = apkList.firstOrNull { it.name.contains(flavor, ignoreCase = true) }
                    ?: apkList.firstOrNull()
                val downloadUrl = apkAsset?.browser_download_url ?: release.html_url

                Result.success(
                    AppUpdateInfo(
                        hasUpdate = hasNew,
                        currentVersion = currentVer,
                        latestVersion = release.tag_name,
                        releaseTitle = release.name ?: release.tag_name,
                        releaseNotes = release.body ?: "暂无更新日志",
                        downloadUrl = downloadUrl,
                        releasePageUrl = release.html_url,
                        publishedAt = release.published_at?.substringBefore("T") ?: "--",
                        apkAssets = apkList.map { ApkAsset(it.name, it.browser_download_url, it.size ?: 0L) }
                    )
                )
            } else if (resp.code() == 404) {
                Result.success(
                    AppUpdateInfo(
                        hasUpdate = false,
                        currentVersion = BuildConfig.VERSION_NAME,
                        latestVersion = BuildConfig.VERSION_NAME,
                        releaseTitle = "当前为最新版",
                        releaseNotes = "仓库暂未发布任何 Release 版本",
                        downloadUrl = null,
                        releasePageUrl = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO",
                        publishedAt = "--"
                    )
                )
            } else {
                Result.failure(Exception("检查更新失败: HTTP ${resp.code()}"))
            }
        } catch (e: Exception) {
            Result.failure(Exception("连接 GitHub 检查更新失败（国内网络可能需要科学上网）: ${e.message}"))
        }
    }

    /**
     * 语义化版本号对比，如 1.0.1 > 1.0.0。
     * 支持包含 v 前缀、构建标签等复合格式的稳健提取与比较。
     */
    private fun isVersionNewer(current: String, remote: String): Boolean {
        val semverRegex = Regex("""(\d+(?:\.\d+)+)""")
        val cleanCurr = semverRegex.find(current)?.value ?: current.trim().removePrefix("v").removePrefix("V")
        val cleanRemote = semverRegex.find(remote)?.value ?: remote.trim().removePrefix("v").removePrefix("V")

        if (cleanCurr == cleanRemote) return false

        val currParts = cleanCurr.split(".").mapNotNull { it.toIntOrNull() }
        val remoteParts = cleanRemote.split(".").mapNotNull { it.toIntOrNull() }
        if (currParts.isEmpty() || remoteParts.isEmpty()) return false

        val maxLen = maxOf(currParts.size, remoteParts.size)
        for (i in 0 until maxLen) {
            val c = currParts.getOrElse(i) { 0 }
            val r = remoteParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }
}
