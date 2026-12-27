package com.panel.app.data.local

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 本地任务：一个可运行文件 + 一组独立的运行配置；同一脚本允许多个任务 */
data class LocalTask(
    val id: String,
    val name: String,
    val scriptPath: String,
    val cron: String = "",
    val enabled: Boolean = false,
    val args: List<String> = emptyList(),
    val notifyOnFinish: Boolean = true,
    val lastRunAt: Long = 0L,
    /** 置顶：列表中排在前面 */
    val pinned: Boolean = false,
    /** QuickJS 脚本的任务级网络控制。Python/原生依赖可能绕过该控制。 */
    val networkMode: String = "ANY",
    val allowedHosts: List<String> = emptyList(),
    val allowPrivateIps: Boolean = true
)

/**
 * 本地任务持久化：filesDir/local_tasks.json，临时文件 + 原子替换。
 * 任务 ID 稳定；脚本路径为工作区相对路径。
 */
class LocalTaskStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, "local_tasks.json")
    private val lock = Any()

    fun list(): List<LocalTask> = synchronized(lock) { readLocked() }

    fun get(id: String): LocalTask? = list().firstOrNull { it.id == id }

    fun findByScript(scriptPath: String): List<LocalTask> =
        list().filter { it.scriptPath == scriptPath }

    fun save(task: LocalTask): LocalTask = synchronized(lock) {
        val normalized = if (task.id.isBlank()) task.copy(id = UUID.randomUUID().toString()) else task
        val updated = readLocked().filterNot { it.id == normalized.id } + normalized
        writeLocked(updated)
        normalized
    }

    /** 新建任务，自动生成 ID */
    fun create(
        name: String,
        scriptPath: String,
        cron: String = "",
        enabled: Boolean = false,
        args: List<String> = emptyList(),
        notifyOnFinish: Boolean = true,
        networkMode: String = "ANY",
        allowedHosts: List<String> = emptyList(),
        allowPrivateIps: Boolean = true
    ): LocalTask = save(
        LocalTask(
            id = UUID.randomUUID().toString(),
            name = name.ifBlank { scriptPath.substringAfterLast('/') },
            scriptPath = scriptPath,
            cron = cron,
            enabled = enabled,
            args = args,
            notifyOnFinish = notifyOnFinish,
            networkMode = networkMode,
            allowedHosts = allowedHosts,
            allowPrivateIps = allowPrivateIps
        )
    )

    fun delete(id: String) = synchronized(lock) {
        writeLocked(readLocked().filterNot { it.id == id })
    }

    fun deleteByScript(scriptPath: String) = synchronized(lock) {
        writeLocked(readLocked().filterNot { it.scriptPath == scriptPath })
    }

    fun markRun(id: String, at: Long = System.currentTimeMillis()) = synchronized(lock) {
        writeLocked(readLocked().map { if (it.id == id) it.copy(lastRunAt = at) else it })
    }

    fun setPinned(id: String, pinned: Boolean) = synchronized(lock) {
        writeLocked(readLocked().map { if (it.id == id) it.copy(pinned = pinned) else it })
    }

    /** 脚本被重命名/移动时同步任务路径 */
    fun remapScript(oldPath: String, newPath: String) = synchronized(lock) {
        writeLocked(readLocked().map { if (it.scriptPath == oldPath) it.copy(scriptPath = newPath) else it })
    }

    /** 关联到某目录下文件的全部任务（删除目录前统计/确认用） */
    fun findByFolder(folderPath: String): List<LocalTask> = list().filter {
        it.scriptPath == folderPath || it.scriptPath.startsWith("$folderPath/")
    }

    // ---------- JSON ----------

    private fun readLocked(): List<LocalTask> {
        if (!file.isFile) return emptyList()
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("tasks") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = obj.optString("id", "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val scriptPath = obj.optString("scriptPath", "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            LocalTask(
                id = id,
                name = obj.optString("name", scriptPath.substringAfterLast('/')),
                scriptPath = scriptPath,
                cron = obj.optString("cron", ""),
                enabled = obj.optBoolean("enabled", false),
                args = obj.optJSONArray("args")?.let { args ->
                    (0 until args.length()).map { args.optString(it) }
                }.orEmpty(),
                notifyOnFinish = obj.optBoolean("notifyOnFinish", true),
                lastRunAt = obj.optLong("lastRunAt", 0L),
                pinned = obj.optBoolean("pinned", false),
                networkMode = obj.optString("networkMode", "ANY").takeIf { it in setOf("ANY", "HTTPS_ONLY", "ALLOWLIST") } ?: "ANY",
                allowedHosts = obj.optJSONArray("allowedHosts")?.let { hosts ->
                    (0 until hosts.length()).map { hosts.optString(it) }.filter { it.isNotBlank() }
                }.orEmpty(),
                allowPrivateIps = obj.optBoolean("allowPrivateIps", true)
            )
        }
    }

    private fun writeLocked(tasks: List<LocalTask>) {
        val arr = JSONArray()
        tasks.forEach { task ->
            val args = JSONArray()
            task.args.forEach { args.put(it) }
            arr.put(
                JSONObject()
                    .put("id", task.id)
                    .put("name", task.name)
                    .put("scriptPath", task.scriptPath)
                    .put("cron", task.cron)
                    .put("enabled", task.enabled)
                    .put("args", args)
                    .put("notifyOnFinish", task.notifyOnFinish)
                    .put("lastRunAt", task.lastRunAt)
                    .put("pinned", task.pinned)
                    .put("networkMode", task.networkMode)
                    .put("allowedHosts", JSONArray(task.allowedHosts))
                    .put("allowPrivateIps", task.allowPrivateIps)
            )
        }
        val root = JSONObject().put("version", 1).put("tasks", arr)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(root.toString())
            tmp.delete()
        }
    }
}
