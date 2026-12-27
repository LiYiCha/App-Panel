package com.panel.app.data.local

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 本地仓库拉取配置：把远程 Git 仓库（或单个 raw 文件、zip 包）里的脚本
 * 同步到本地工作区指定目录。对应远程面板的「仓库订阅」，但由 App 直接下载。
 */
data class LocalRepoSub(
    val id: String,
    val name: String,
    /** 仓库主页地址（github/gitee）、zip 直链或 raw 单文件地址 */
    val url: String,
    val branch: String = "main",
    /** 工作区内目标目录；空则使用仓库名 */
    val target: String = "",
    /** 只同步这些扩展名（逗号分隔，空表示全部文本文件） */
    val extensions: String = "js,py,sh,txt,json",
    val enabled: Boolean = true,
    val lastSyncAt: Long = 0L,
    val lastResult: String = "",
    val fileCount: Int = 0
)

/** 本地仓库订阅持久化：filesDir/local_repo_subs.json，临时文件 + 原子替换 */
class LocalRepoStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, "local_repo_subs.json")
    private val lock = Any()

    fun list(): List<LocalRepoSub> = synchronized(lock) { readLocked() }

    fun save(item: LocalRepoSub): LocalRepoSub = synchronized(lock) {
        val normalized = if (item.id.isBlank()) item.copy(id = UUID.randomUUID().toString()) else item
        val updated = readLocked().filterNot { it.id == normalized.id } + normalized
        writeLocked(updated)
        normalized
    }

    fun delete(id: String) = synchronized(lock) {
        writeLocked(readLocked().filterNot { it.id == id })
    }

    fun markSynced(id: String, at: Long, result: String, files: Int) = synchronized(lock) {
        writeLocked(
            readLocked().map {
                if (it.id == id) it.copy(lastSyncAt = at, lastResult = result, fileCount = files) else it
            }
        )
    }

    private fun readLocked(): List<LocalRepoSub> {
        if (!file.isFile) return emptyList()
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("repos") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = obj.optString("url", "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            LocalRepoSub(
                id = obj.optString("id", "").ifBlank { UUID.randomUUID().toString() },
                name = obj.optString("name", repoNameOf(url)),
                url = url,
                branch = obj.optString("branch", "main").ifBlank { "main" },
                target = obj.optString("target", ""),
                extensions = obj.optString("extensions", "js,py,sh,txt,json"),
                enabled = obj.optBoolean("enabled", true),
                lastSyncAt = obj.optLong("lastSyncAt", 0L),
                lastResult = obj.optString("lastResult", ""),
                fileCount = obj.optInt("fileCount", 0)
            )
        }
    }

    private fun writeLocked(items: List<LocalRepoSub>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("url", item.url)
                    .put("branch", item.branch)
                    .put("target", item.target)
                    .put("extensions", item.extensions)
                    .put("enabled", item.enabled)
                    .put("lastSyncAt", item.lastSyncAt)
                    .put("lastResult", item.lastResult)
                    .put("fileCount", item.fileCount)
            )
        }
        val root = JSONObject().put("version", 1).put("repos", arr)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(root.toString())
            tmp.delete()
        }
    }

    companion object {
        /** 从仓库地址推断默认名称（最后一段路径，去掉 .git） */
        fun repoNameOf(url: String): String {
            val path = url.trim().removeSuffix("/").substringAfterLast('/')
            return path.removeSuffix(".git").ifBlank { "repo" }
        }
    }
}
