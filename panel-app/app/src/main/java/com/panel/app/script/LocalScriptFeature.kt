package com.panel.app.script

import android.app.Application
import androidx.navigation.NavGraphBuilder
import com.panel.app.data.backup.BackupLocalEnv
import com.panel.app.data.backup.BackupLocalFile
import com.panel.app.data.backup.BackupLocalRunLog
import com.panel.app.data.backup.BackupLocalTask
import com.panel.app.data.backup.RestoreReport

/** 本地数据恢复冲突策略 */
enum class LocalRestoreMode { OVERWRITE, COPY, SKIP }

/**
 * 本地脚本能力（JS / Python 引擎）的功能开关与装配点。
 * full 变体提供完整实现，standard 变体提供空实现，由 Hilt 按变体绑定。
 */
interface LocalScriptFeature {

    /** 是否启用本地脚本能力（决定设置页入口与导航路由是否生效） */
    val enabled: Boolean

    /** 登录页「本地模式」入口的目标路由；null 表示不显示入口（standard） */
    val localModeRoute: String?

    /** Application 启动时初始化引擎与依赖管理装配 */
    fun init(app: Application)

    /** 在 NavHost 内注册本地脚本相关路由（仅 enabled 时由 MainActivity 调用） */
    fun installRoutes(
        nav: NavGraphBuilder,
        openRoute: (String) -> Unit,
        popBack: () -> Unit,
        switchToRemote: () -> Unit = {},
        onToggleTheme: () -> Unit = {},
        onOpenBackup: () -> Unit = {},
        onOpenOtherSettings: () -> Unit = {},
        onOpenDevConsole: () -> Unit = {},
        onOpenPermissions: () -> Unit = {}
    )

    /** 指定名称的脚本是否存在（旧版定时任务的失效检查用）；standard 恒为 false */
    fun scriptExists(name: String): Boolean = false

    /**
     * 在后台运行指定脚本（旧版定时任务触发用），返回 runId。
     * standard 变体返回失败；调用方应容忍失败并保持后续调度。
     */
    fun runScriptInBackground(name: String): Result<String> =
        Result.failure(IllegalStateException("本地脚本能力不可用"))

    /** 指定 ID 的本地任务是否存在（任务定时调度的失效检查用）；standard 恒为 false */
    fun taskExists(taskId: String): Boolean = false

    /**
     * 在后台运行指定任务（任务定时触发用），返回 runId。
     * 会读取任务参数与本地变量；standard 变体返回失败。
     */
    fun runTaskInBackground(taskId: String): Result<String> =
        Result.failure(IllegalStateException("本地任务能力不可用"))

    // ---------- 本地数据备份（新本地模式） ----------

    /** 本地工作区 / 任务 / 变量条目数；standard 返回 null */
    fun localBackupCounts(): Triple<Int, Int, Int>? = null

    fun exportLocalFilesForBackup(): List<BackupLocalFile>? = null

    fun exportLocalTasksForBackup(): List<BackupLocalTask>? = null

    fun exportLocalEnvsForBackup(): List<BackupLocalEnv>? = null

    fun restoreLocalFilesFromBackup(
        items: List<BackupLocalFile>,
        mode: LocalRestoreMode
    ): RestoreReport? = null

    fun restoreLocalTasksFromBackup(
        items: List<BackupLocalTask>,
        mode: LocalRestoreMode
    ): RestoreReport? = null

    fun restoreLocalEnvsFromBackup(
        items: List<BackupLocalEnv>,
        mode: LocalRestoreMode
    ): RestoreReport? = null

    // ---------- 本地运行日志备份（默认不参与备份，用户手动勾选） ----------

    /** 运行日志文件数；standard 返回 null */
    fun localRunLogCount(): Int? = null

    fun exportLocalRunLogsForBackup(): List<BackupLocalRunLog>? = null

    fun restoreLocalRunLogsFromBackup(items: List<BackupLocalRunLog>): RestoreReport? = null

    /** 检查本地工作区文件是否已存在（局域网接收冲突提示用）；standard 恒为 false */
    fun workspaceFileExists(relativePath: String): Boolean = false

    /**
     * 局域网接收手动确认后写入本地工作区；
     * @return 实际写入的相对路径（保留副本时可能带后缀）
     */
    fun saveWorkspaceFileFromLan(
        relativePath: String,
        content: String,
        overwrite: Boolean
    ): Result<String> = Result.failure(UnsupportedOperationException("仅完整版支持本地工作区"))
}
