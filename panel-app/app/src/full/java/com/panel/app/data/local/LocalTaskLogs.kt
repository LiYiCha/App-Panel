package com.panel.app.data.local

import android.content.Context
import com.panel.app.data.backup.BackupLocalRunLog
import com.panel.app.data.backup.RestoreReport
import com.panel.corescript.runner.RunStatus
import com.panel.corescript.runner.ScriptRunnerService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 一次任务运行的日志摘要 */
data class LocalTaskRunLog(
    val runId: String,
    val taskId: String,
    val scriptPath: String,
    val startedAt: Long,
    val sizeBytes: Long,
    val status: RunStatus?,
    /** 已结束运行的耗时（秒）；运行中或结果未知时为 null */
    val durationSeconds: Long? = null
)

/**
 * 本地任务运行日志：日志文件仍由 ScriptRunnerService 落在 run_logs/<runId>.log，
 * 每次运行额外写入 run_logs/<runId>.meta.json（任务、脚本、开始时间、参数）。
 * 一个任务可有多份日志，按开始时间倒序；默认保留 3 天，可在设置中修改。
 */
object LocalTaskLogs {

    const val DEFAULT_RETENTION_DAYS = 3
    private const val PREFS = "panel_hub_prefs"
    private const val KEY_RETENTION_DAYS = "local_log_retention_days"

    fun retentionDays(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS)
            .coerceIn(1, 365)

    fun setRetentionDays(context: Context, days: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_RETENTION_DAYS, days.coerceIn(1, 365))
            .apply()
    }

    fun listForTask(context: Context, taskId: String): List<LocalTaskRunLog> =
        listAll(context).filter { it.taskId == taskId }

    /** 全部任务运行记录，按开始时间倒序；文件页等非任务运行没有 taskId，不在此列 */
    fun listAll(context: Context): List<LocalTaskRunLog> {
        val dir = logDir(context)
        val metas = dir.listFiles { f -> f.isFile && f.name.endsWith(".meta.json") } ?: return emptyList()
        return metas.mapNotNull { meta ->
            val runId = meta.name.removeSuffix(".meta.json")
            val obj = runCatching { JSONObject(meta.readText()) }.getOrNull() ?: return@mapNotNull null
            val taskId = obj.optString("taskId", "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val log = ScriptRunnerService.runLogFile(context, runId)
            val startedAt = obj.optLong("startedAt", log.lastModified())
            val status = if (log.isFile) parseStatus(log) else null
            LocalTaskRunLog(
                runId = runId,
                taskId = taskId,
                scriptPath = obj.optString("scriptPath", ""),
                startedAt = startedAt,
                sizeBytes = if (log.isFile) log.length() else 0L,
                status = status,
                // 日志文件最后一次写入时间即结束时间，可还原已结束运行的耗时
                durationSeconds = if (log.isFile && status != null &&
                    status != RunStatus.RUNNING && status != RunStatus.PAUSED
                ) {
                    ((log.lastModified() - startedAt) / 1000).coerceAtLeast(0)
                } else null
            )
        }.sortedByDescending { it.startedAt }
    }

    fun metaFor(context: Context, runId: String): JSONObject? =
        runCatching { JSONObject(metaFile(context, runId).readText()) }.getOrNull()

    /** 删除某次运行的日志与元数据 */
    fun delete(context: Context, runId: String) {
        runCatching { ScriptRunnerService.runLogFile(context, runId).delete() }
        runCatching { metaFile(context, runId).delete() }
    }

    /** 清空全部运行日志与元数据 */
    fun clearAll(context: Context) {
        val dir = logDir(context)
        dir.listFiles { f ->
            f.isFile && (f.name.endsWith(".log") || f.name.endsWith(".meta.json"))
        }?.forEach { it.delete() }
    }

    /** 清理超过保留天数的日志（日志与元数据成对删除） */
    fun prune(context: Context, days: Int = retentionDays(context)) {
        val cutoff = System.currentTimeMillis() - days.coerceAtLeast(1) * 24L * 60 * 60 * 1000
        val dir = logDir(context)
        val metas = dir.listFiles { f -> f.isFile && f.name.endsWith(".meta.json") } ?: return
        metas.forEach { meta ->
            val runId = meta.name.removeSuffix(".meta.json")
            val startedAt = runCatching {
                JSONObject(meta.readText()).optLong("startedAt", meta.lastModified())
            }.getOrDefault(meta.lastModified())
            if (startedAt < cutoff) delete(context, runId)
        }
        // 兼容旧版没有 meta 的日志：按文件修改时间清理
        dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }?.forEach { log ->
            if (log.lastModified() < cutoff) log.delete()
        }
    }

    private fun logDir(context: Context): File =
        File(context.applicationContext.filesDir, "run_logs")

    private fun metaFile(context: Context, runId: String): File =
        File(logDir(context), "$runId.meta.json")

    /** 只读日志尾部 32KB 解析结束状态，避免大日志全量读取 */
    private fun parseStatus(file: File): RunStatus? {
        val maxBytes = 32 * 1024
        val lines = runCatching {
            if (file.length() <= maxBytes) {
                file.readLines()
            } else {
                java.io.RandomAccessFile(file, "r").use { raf ->
                    raf.seek(raf.length() - maxBytes)
                    val buf = ByteArray(maxBytes)
                    raf.readFully(buf)
                    String(buf, Charsets.UTF_8).substringAfter('\n', "").lines()
                }
            }
        }.getOrDefault(emptyList())
        return lines.asReversed().firstNotNullOfOrNull { raw ->
            when {
                raw.contains("== 运行成功 ==") -> RunStatus.SUCCESS
                raw.contains("== 已停止 ==") -> RunStatus.STOPPED
                raw.contains("== 运行失败") -> RunStatus.FAILED
                else -> null
            }
        }
    }

    /** 供任务详情展示：把参数数组转成每行一个的文本 */
    fun argsText(args: List<String>): String = args.joinToString("\n")

    fun parseArgs(text: String): List<String> =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** 运行日志文件数（备份页展示用） */
    fun count(context: Context): Int =
        logDir(context).listFiles { f -> f.isFile && f.name.endsWith(".log") }?.size ?: 0

    /**
     * 导出全部运行日志（日志 + meta），仅在用户勾选「运行日志」时调用。
     * 日志可能较大，读取失败的单条跳过，不影响其它条目。
     */
    fun exportForBackup(context: Context): List<BackupLocalRunLog> {
        val dir = logDir(context)
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
            ?.mapNotNull { log ->
                val runId = log.name.removeSuffix(".log")
                if (runId.isBlank()) return@mapNotNull null
                val text = runCatching { log.readText() }.getOrNull() ?: return@mapNotNull null
                val meta = metaFile(context, runId)
                    .takeIf { it.isFile }
                    ?.let { runCatching { it.readText() }.getOrNull() }
                    .orEmpty()
                BackupLocalRunLog(runId = runId, log = text, meta = meta)
            }
            ?.sortedByDescending { it.runId }
            ?: emptyList()
    }

    /** 恢复运行日志：同 runId 已存在则跳过（不覆盖现有历史） */
    fun restoreFromBackup(context: Context, items: List<BackupLocalRunLog>): RestoreReport {
        val runIdRegex = Regex("^[A-Za-z0-9_-]+$")
        var success = 0
        var skipped = 0
        val errors = mutableListOf<String>()
        items.forEach { item ->
            if (!runIdRegex.matches(item.runId)) {
                errors.add("${item.runId}: 非法 runId，已跳过")
                return@forEach
            }
            val log = ScriptRunnerService.runLogFile(context, item.runId)
            val meta = metaFile(context, item.runId)
            if (log.exists() || meta.exists()) {
                skipped++
                return@forEach
            }
            runCatching {
                log.parentFile?.mkdirs()
                if (item.log.isNotEmpty()) log.writeText(item.log)
                if (item.meta.isNotEmpty()) meta.writeText(item.meta)
            }.onSuccess { success++ }
                .onFailure { errors.add("${item.runId}: ${it.message ?: "写入失败"}") }
        }
        return RestoreReport("本地运行日志", items.size, success, skipped, errors)
    }

    /** 备份/恢复辅助：任务日志清单 JSON（预留） */
    fun toJson(entries: List<LocalTaskRunLog>): JSONArray = JSONArray().apply {
        entries.forEach { entry ->
            put(
                JSONObject()
                    .put("runId", entry.runId)
                    .put("taskId", entry.taskId)
                    .put("scriptPath", entry.scriptPath)
                    .put("startedAt", entry.startedAt)
            )
        }
    }
}
