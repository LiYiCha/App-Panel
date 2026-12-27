package com.panel.app.data.backup

import java.util.Date

/**
 * 面板备份 / 恢复数据模型。
 *
 * 设计目标：
 * - 一个统一 JSON 文件即可在不同手机、不同面板（青龙/白虎）间迁移
 * - 任务 / 环境变量 / 脚本 字段在两侧面板之间对齐，可直接跨类型恢复
 * - 配置文件因面板结构不同，只在同类型面板间恢复
 */
data class PanelBackup(
    val schemaVersion: Int = 3,
    val exportedAt: String,
    val sourcePanelType: String? = null,
    val sourcePanelName: String? = null,
    val tasks: List<BackupTask> = emptyList(),
    val envs: List<BackupEnv> = emptyList(),
    val scripts: List<BackupScript> = emptyList(),
    val configFiles: List<BackupConfigFile> = emptyList(),
    val panels: List<BackupPanelInstance> = emptyList(),
    // v2 新增：环境变量分段规则（env_seg_prefs 全量条目原样导出，"seg_<变量名>" -> JSON 字符串）
    val envSegRules: Map<String, String> = emptyMap(),
    // v3 新增：本地工作区 / 任务 / 变量（新本地模式）
    val localFiles: List<BackupLocalFile> = emptyList(),
    val localTasks: List<BackupLocalTask> = emptyList(),
    val localEnvs: List<BackupLocalEnv> = emptyList(),
    // v4 新增：本地任务运行日志（默认不备份，用户手动勾选）
    val localRunLogs: List<BackupLocalRunLog> = emptyList()
)

data class BackupTask(
    val name: String,
    val command: String,
    val schedule: String,
    val labels: List<String>? = null,
    val isDisabled: Boolean = false,
    val isPinned: Boolean = false,
    val remark: String? = null
)

data class BackupEnv(
    val name: String,
    val value: String,
    val remarks: String? = null,
    val enabled: Boolean = true
)

data class BackupScript(
    val path: String,
    val content: String
)

data class BackupConfigFile(
    val path: String,
    val content: String
)

/** 面板实例（v2）：含登录凭据，备份文件可选择密码加密；明文导出需用户自行妥善保管 */
data class BackupPanelInstance(
    val name: String,
    val type: String,
    val baseUrl: String,
    val username: String? = null,
    val password: String? = null,
    val token: String? = null
)

/** 本地工作区文件（v3）：path 为相对工作区根的路径 */
data class BackupLocalFile(
    val path: String,
    val content: String
)

/** 本地任务（v3）：同一脚本允许多个任务 */
data class BackupLocalTask(
    val id: String,
    val name: String,
    val scriptPath: String,
    val cron: String = "",
    val enabled: Boolean = false,
    val args: List<String> = emptyList(),
    val notifyOnFinish: Boolean = true
)

/** 本地变量（v3）：secret 值按明文放入备份 JSON，整体由备份密码加密保护 */
data class BackupLocalEnv(
    val id: String,
    val name: String,
    val value: String,
    val remarks: String = "",
    val enabled: Boolean = true,
    val secret: Boolean = false
)

/**
 * 本地任务运行日志（v4）：runId 对应 run_logs/<runId>.log 与 <runId>.meta.json。
 * 日志可能较大，默认不备份；恢复时同 runId 已存在则跳过。
 */
data class BackupLocalRunLog(
    val runId: String,
    val log: String = "",
    val meta: String = ""
)

/** 恢复结果逐项报告 */
data class RestoreReport(
    val category: String,
    val total: Int,
    val success: Int,
    val skipped: Int,
    val errors: List<String>
) {
    val failed: Int get() = total - success - skipped
}

/** 把面板数据序列化为可导出的 JSON */
fun buildBackupJson(
    sourcePanelType: String?,
    sourcePanelName: String?,
    tasks: List<BackupTask>,
    envs: List<BackupEnv>,
    scripts: List<BackupScript>,
    configFiles: List<BackupConfigFile>,
    panels: List<BackupPanelInstance> = emptyList(),
    envSegRules: Map<String, String> = emptyMap(),
    localFiles: List<BackupLocalFile> = emptyList(),
    localTasks: List<BackupLocalTask> = emptyList(),
    localEnvs: List<BackupLocalEnv> = emptyList(),
    localRunLogs: List<BackupLocalRunLog> = emptyList()
): String {
    val backup = PanelBackup(
        exportedAt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).format(Date()),
        sourcePanelType = sourcePanelType,
        sourcePanelName = sourcePanelName,
        tasks = tasks,
        envs = envs,
        scripts = scripts,
        configFiles = configFiles,
        panels = panels,
        envSegRules = envSegRules,
        localFiles = localFiles,
        localTasks = localTasks,
        localEnvs = localEnvs,
        localRunLogs = localRunLogs
    )
    return com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(backup)
}

/** 从 JSON 文本解析备份，失败返回 null；旧备份缺失字段按空集合处理 */
fun parseBackupJson(json: String): PanelBackup? {
    return try {
        val parsed = com.google.gson.Gson().fromJson(json, PanelBackup::class.java) ?: return null
        // Gson 绕过 Kotlin 构造函数，旧备份缺失字段在运行期可能为 null
        @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
        parsed.copy(
            tasks = parsed.tasks ?: emptyList(),
            envs = parsed.envs ?: emptyList(),
            scripts = parsed.scripts ?: emptyList(),
            configFiles = parsed.configFiles ?: emptyList(),
            panels = parsed.panels ?: emptyList(),
            envSegRules = parsed.envSegRules ?: emptyMap(),
            localFiles = parsed.localFiles ?: emptyList(),
            localTasks = parsed.localTasks ?: emptyList(),
            localEnvs = parsed.localEnvs ?: emptyList(),
            localRunLogs = parsed.localRunLogs ?: emptyList()
        )
    } catch (_: Exception) {
        null
    }
}

/** 解析后的预览数据，供用户勾选后选择性恢复 */
data class PreviewRestoreData(
    val sourcePanelType: String? = null,
    val sourcePanelName: String? = null,
    val tasks: List<BackupTask> = emptyList(),
    val envs: List<BackupEnv> = emptyList(),
    val scripts: List<BackupScript> = emptyList(),
    val configFiles: List<BackupConfigFile> = emptyList(),
    val panels: List<BackupPanelInstance> = emptyList(),
    val envSegRules: Map<String, String> = emptyMap(),
    val localFiles: List<BackupLocalFile> = emptyList(),
    val localTasks: List<BackupLocalTask> = emptyList(),
    val localEnvs: List<BackupLocalEnv> = emptyList(),
    val localRunLogs: List<BackupLocalRunLog> = emptyList()
) {
    val hasData get() = tasks.isNotEmpty() || envs.isNotEmpty() || scripts.isNotEmpty() ||
            configFiles.isNotEmpty() || panels.isNotEmpty() ||
            envSegRules.isNotEmpty() || localFiles.isNotEmpty() || localTasks.isNotEmpty() ||
            localEnvs.isNotEmpty() || localRunLogs.isNotEmpty()
}
