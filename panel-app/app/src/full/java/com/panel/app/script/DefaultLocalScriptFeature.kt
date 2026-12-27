package com.panel.app.script

import android.app.Application
import android.net.Uri
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation.compose.composable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.navigation.navArgument
import com.panel.app.data.backup.BackupLocalEnv
import com.panel.app.data.backup.BackupLocalFile
import com.panel.app.data.backup.BackupLocalRunLog
import com.panel.app.data.backup.BackupLocalTask
import com.panel.app.data.backup.RestoreReport
import com.panel.app.data.local.LocalEnvEntry
import com.panel.app.data.local.LocalTask
import com.panel.app.data.local.LocalTaskLogs
import com.panel.app.ui.screens.EnvRulesScreen
import com.panel.app.ui.screens.LocalDepsScreen
import com.panel.app.ui.screens.LocalFileDetailScreen
import com.panel.app.ui.screens.LocalModeScreen
import com.panel.app.ui.screens.LocalRepoSyncScreen
import com.panel.app.ui.screens.LocalRunHistoryScreen
import com.panel.app.ui.screens.LocalRunConsoleScreen
import com.panel.app.ui.screens.LocalTaskDetailScreen
import com.panel.app.ui.screens.LocalTaskHistoryScreen
import com.panel.app.ui.screens.LocalWorkspaceEditorScreen
import com.panel.app.util.LocalScriptKit
import com.panel.app.util.LocalTaskScheduler
import com.panel.corescript.engine.ScriptLang
import com.panel.corescript.runner.ScriptRunnerService
import com.panel.corescript.store.LocalScriptStore
import com.panel.corescript.store.LocalWorkspaceStore
import java.util.UUID
import javax.inject.Inject

/** full 变体的完整实现：装配引擎、注册本地脚本路由（脚本中心单页 + 编辑器 + 控制台） */
class DefaultLocalScriptFeature @Inject constructor() : LocalScriptFeature {

    private var appContext: android.content.Context? = null

    override val enabled: Boolean = true

    override val localModeRoute: String? = ROUTE_MODE

    override fun init(app: Application) {
        appContext = app
        LocalScriptKit.init(app)
    }

    override fun installRoutes(
        nav: NavGraphBuilder,
        openRoute: (String) -> Unit,
        popBack: () -> Unit,
        switchToRemote: () -> Unit,
        onToggleTheme: () -> Unit,
        onOpenBackup: () -> Unit,
        onOpenOtherSettings: () -> Unit,
        onOpenDevConsole: () -> Unit,
        onOpenPermissions: () -> Unit
    ) {
        // 本地模式主页面：任务 / 环境 / 文件 / 设置
        nav.composable(ROUTE_MODE) {
            LocalModeScreen(
                onOpenEditor = { path -> openRoute("local_editor?path=${Uri.encode(path)}") },
                onOpenEditorAtLine = { path, line ->
                    openRoute("local_editor?path=${Uri.encode(path)}&line=$line")
                },
                onOpenTask = { taskId -> openRoute("local_task/${Uri.encode(taskId)}") },
                onOpenConsole = { runId -> openRoute("local_console/$runId") },
                onSwitchToRemote = switchToRemote,
                onToggleTheme = onToggleTheme,
                onOpenBackup = onOpenBackup,
                onOpenOtherSettings = onOpenOtherSettings,
                onOpenDevConsole = onOpenDevConsole,
                onOpenPermissions = onOpenPermissions,
                onOpenDeps = { openRoute("local_deps") },
                onOpenEnvRules = { openRoute("local_env_rules") },
                onOpenFileDetail = { path -> openRoute("local_file_detail?path=${Uri.encode(path)}") },
                onOpenRunHistory = { openRoute("local_run_history") },
                onOpenRepoSync = { openRoute("local_repo_sync") },
                onBack = popBack
            )
        }
        // 仓库拉取独立页（与远程「仓库订阅」同为整页）
        nav.composable(route = "local_repo_sync") {
            LocalRepoSyncScreen(onBack = popBack)
        }
        // 运行日志独立页（设置 → 运行日志）
        nav.composable(route = "local_run_history") {
            LocalRunHistoryScreen(
                onBack = popBack,
                onOpenConsole = { runId -> openRoute("local_console/$runId") }
            )
        }
        // 文件详情：文件树点文件直接进内容编辑；详情只从「更多 → 详情」进入
        nav.composable(
            route = "local_file_detail?path={path}",
            arguments = listOf(
                navArgument("path") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) { entry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val scope = rememberCoroutineScope()
            LocalFileDetailScreen(
                path = Uri.decode(entry.arguments?.getString("path") ?: ""),
                onBack = popBack,
                onOpenEditor = { path -> openRoute("local_editor?path=${Uri.encode(path)}") },
                onRunFile = { path ->
                    scope.launch {
                        val result = withContext(kotlinx.coroutines.Dispatchers.IO) {
                            LocalScriptKit.startFile(context, path)
                        }
                        result.onSuccess { runId -> openRoute("local_console/$runId") }
                            .onFailure {
                                android.widget.Toast.makeText(
                                    context,
                                    it.message ?: "运行失败",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                    }
                }
            )
        }
        // 依赖管理独立页（设置 → 依赖管理），与远程面板入口对齐
        nav.composable(route = "local_deps") {
            LocalDepsScreen(onBack = popBack)
        }
        // 环境变量分段规则页（环境变量 → 规则），与远程面板同一套 SegRuleStore
        nav.composable(route = "local_env_rules") {
            val envNames = remember {
                LocalScriptKit.envs.list().map { it.name }.distinct().filter { it.isNotBlank() }
            }
            EnvRulesScreen(envNames = envNames, onBack = popBack)
        }
        nav.composable(
            route = "local_task/{taskId}",
            arguments = listOf(navArgument("taskId") { type = NavType.StringType })
        ) { entry ->
            LocalTaskDetailScreen(
                taskId = Uri.decode(entry.arguments?.getString("taskId") ?: ""),
                onBack = popBack,
                onOpenConsole = { runId -> openRoute("local_console/$runId") },
                onOpenHistory = { id -> openRoute("local_task_history/${Uri.encode(id)}") },
                onOpenEditor = { path -> openRoute("local_editor?path=${Uri.encode(path)}") }
            )
        }
        // 单个任务的执行历史：与远程「执行历史」页同一套页面
        nav.composable(
            route = "local_task_history/{taskId}",
            arguments = listOf(navArgument("taskId") { type = NavType.StringType })
        ) { entry ->
            LocalTaskHistoryScreen(
                taskId = Uri.decode(entry.arguments?.getString("taskId") ?: ""),
                onBack = popBack,
                onOpenConsole = { runId -> openRoute("local_console/$runId") }
            )
        }
        nav.composable(
            route = "local_editor?path={path}&line={line}",
            arguments = listOf(
                navArgument("path") {
                    type = NavType.StringType
                    defaultValue = ""
                },
                navArgument("line") {
                    type = NavType.IntType
                    defaultValue = 0
                }
            )
        ) { entry ->
            LocalWorkspaceEditorScreen(
                path = Uri.decode(entry.arguments?.getString("path") ?: ""),
                initialLine = entry.arguments?.getInt("line") ?: 0,
                onBack = popBack,
                onOpenConsole = { runId -> openRoute("local_console/$runId") }
            )
        }
        nav.composable(
            route = "local_console/{runId}",
            arguments = listOf(
                navArgument("runId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            LocalRunConsoleScreen(
                runId = entry.arguments?.getString("runId"),
                onBack = popBack
            )
        }
    }


    companion object {
        const val ROUTE_MODE = "local_mode"
    }

    // ---------- 定时任务（本地调度触发） ----------

    override fun scriptExists(name: String): Boolean =
        LocalScriptKit.store.list().any { it.name == name }

    override fun runScriptInBackground(name: String): Result<String> = runCatching {
        val context = appContext ?: error("本地脚本引擎尚未初始化")
        val script = LocalScriptKit.store.list().firstOrNull { it.name == name }
            ?: error("脚本不存在: $name")
        ScriptRunnerService.start(context, script.lang, script.file, notifyOnFinish = true)
    }

    override fun taskExists(taskId: String): Boolean = LocalScriptKit.tasks.get(taskId) != null

    override fun runTaskInBackground(taskId: String): Result<String> = runCatching {
        val context = appContext ?: error("本地脚本引擎尚未初始化")
        val task = LocalScriptKit.tasks.get(taskId) ?: error("任务不存在: $taskId")
        val file = LocalScriptKit.workspace.fileFor(task.scriptPath)
        require(file.isFile) { "脚本不存在: ${task.scriptPath}" }
        val lang = ScriptLang.fromFileName(task.scriptPath)
            ?: error("仅支持运行 .js / .py 文件")
        val runId = ScriptRunnerService.start(
            context = context,
            lang = lang,
            scriptFile = file,
            args = task.args,
            notifyOnFinish = task.notifyOnFinish,
            workDir = LocalScriptKit.workspace.workDirFor(task.scriptPath),
            env = LocalScriptKit.envs.enabledMap(),
            taskId = task.id
        )
        LocalScriptKit.tasks.markRun(task.id)
        runId
    }

    // ---------- 新本地模式数据备份 ----------

    override fun localBackupCounts(): Triple<Int, Int, Int> = Triple(
        LocalScriptKit.workspace.listFiles().size,
        LocalScriptKit.tasks.list().size,
        LocalScriptKit.envs.list().size
    )

    override fun exportLocalFilesForBackup(): List<BackupLocalFile> =
        LocalScriptKit.workspace.listFiles().mapNotNull { file ->
            LocalScriptKit.workspace.read(file.relativePath).getOrNull()
                ?.let { BackupLocalFile(path = file.relativePath, content = it) }
        }

    override fun exportLocalTasksForBackup(): List<BackupLocalTask> =
        LocalScriptKit.tasks.list().map {
            BackupLocalTask(
                id = it.id,
                name = it.name,
                scriptPath = it.scriptPath,
                cron = it.cron,
                enabled = it.enabled,
                args = it.args,
                notifyOnFinish = it.notifyOnFinish
            )
        }

    override fun exportLocalEnvsForBackup(): List<BackupLocalEnv> =
        LocalScriptKit.envs.list().map {
            BackupLocalEnv(
                id = it.id,
                name = it.name,
                value = it.value,
                remarks = it.remarks,
                enabled = it.enabled,
                secret = it.secret
            )
        }

    override fun restoreLocalFilesFromBackup(
        items: List<BackupLocalFile>,
        mode: LocalRestoreMode
    ): RestoreReport {
        val workspace = LocalScriptKit.workspace
        val errors = mutableListOf<String>()
        var success = 0
        var skipped = 0
        items.forEach { item ->
            runCatching {
                val rel = LocalWorkspaceStore.normalize(item.path)
                    ?: error("路径不合法")
                val exists = workspace.exists(rel)
                val target = when {
                    !exists -> rel
                    mode == LocalRestoreMode.OVERWRITE -> rel
                    mode == LocalRestoreMode.COPY -> uniqueWorkspacePath(rel)
                    else -> null
                } ?: run {
                    skipped++
                    return@forEach
                }
                if (exists && mode == LocalRestoreMode.OVERWRITE) {
                    workspace.write(rel, item.content).getOrThrow()
                } else {
                    workspace.createFile(target, item.content).getOrThrow()
                }
                success++
            }.onFailure { errors.add("${item.path}: ${it.message ?: "写入失败"}") }
        }
        return RestoreReport("本地工作区", items.size, success, skipped, errors)
    }

    override fun restoreLocalTasksFromBackup(
        items: List<BackupLocalTask>,
        mode: LocalRestoreMode
    ): RestoreReport {
        val context = appContext
        val errors = mutableListOf<String>()
        var success = 0
        var skipped = 0
        items.forEach { item ->
            val existing = LocalScriptKit.tasks.get(item.id)
            val targetId = when {
                existing == null -> item.id.ifBlank { UUID.randomUUID().toString() }
                mode == LocalRestoreMode.OVERWRITE -> existing.id
                mode == LocalRestoreMode.COPY -> UUID.randomUUID().toString()
                else -> null
            }
            if (targetId == null) {
                skipped++
                return@forEach
            }
            val copySuffix = existing != null && mode == LocalRestoreMode.COPY
            val scriptMissing = !LocalScriptKit.workspace.exists(item.scriptPath)
            val task = LocalTask(
                id = targetId,
                name = if (copySuffix) "${item.name} (副本)" else item.name,
                scriptPath = item.scriptPath,
                cron = item.cron,
                enabled = item.enabled && !scriptMissing,
                args = item.args,
                notifyOnFinish = item.notifyOnFinish
            )
            LocalScriptKit.tasks.save(task)
            if (context != null) {
                if (task.enabled) LocalTaskScheduler.scheduleNext(context, task)
                else LocalTaskScheduler.cancel(context, task.id)
            }
            if (scriptMissing) errors.add("${item.name}: 脚本不存在，已停用定时")
            success++
        }
        return RestoreReport("本地任务", items.size, success, skipped, errors)
    }

    override fun restoreLocalEnvsFromBackup(
        items: List<BackupLocalEnv>,
        mode: LocalRestoreMode
    ): RestoreReport {
        val existingAll = LocalScriptKit.envs.list()
        val errors = mutableListOf<String>()
        var success = 0
        var skipped = 0
        items.forEach { item ->
            val existing = existingAll.firstOrNull { it.name == item.name }
            val targetId = when {
                existing == null -> item.id
                mode == LocalRestoreMode.OVERWRITE -> existing.id
                mode == LocalRestoreMode.COPY -> ""
                else -> null
            }
            if (targetId == null) {
                skipped++
                return@forEach
            }
            val name = if (existing != null && mode == LocalRestoreMode.COPY) {
                uniqueEnvName(item.name)
            } else item.name
            LocalScriptKit.envs.save(
                LocalEnvEntry(
                    id = targetId,
                    name = name,
                    value = item.value,
                    remarks = item.remarks,
                    enabled = item.enabled,
                    secret = item.secret
                )
            )
            success++
        }
        return RestoreReport("本地变量", items.size, success, skipped, errors)
    }

    private fun uniqueWorkspacePath(path: String): String {
        val workspace = LocalScriptKit.workspace
        val dir = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var index = 1
        while (true) {
            val candidateName = if (ext.isEmpty()) "$base($index)" else "$base($index).$ext"
            val candidate = if (dir.isEmpty()) candidateName else "$dir/$candidateName"
            if (!workspace.exists(candidate)) return candidate
            index++
        }
    }

    private fun uniqueEnvName(name: String): String {
        val existing = LocalScriptKit.envs.list().map { it.name }.toSet()
        var index = 1
        while (true) {
            val candidate = "$name($index)"
            if (candidate !in existing) return candidate
            index++
        }
    }

    // ---------- 运行日志备份（默认不参与备份） ----------

    override fun localRunLogCount(): Int? = appContext?.let { LocalTaskLogs.count(it) }

    override fun exportLocalRunLogsForBackup(): List<BackupLocalRunLog>? =
        appContext?.let { LocalTaskLogs.exportForBackup(it) }

    override fun restoreLocalRunLogsFromBackup(items: List<BackupLocalRunLog>): RestoreReport? =
        appContext?.let { LocalTaskLogs.restoreFromBackup(it, items) }

    override fun workspaceFileExists(relativePath: String): Boolean {
        val norm = LocalWorkspaceStore.normalize(relativePath) ?: return false
        return LocalScriptKit.workspace.exists(norm)
    }

    override fun saveWorkspaceFileFromLan(
        relativePath: String,
        content: String,
        overwrite: Boolean
    ): Result<String> = runCatching {
        val workspace = LocalScriptKit.workspace
        val rel = LocalWorkspaceStore.normalize(relativePath) ?: error("文件路径不合法: $relativePath")
        val exists = workspace.exists(rel)
        if (exists && overwrite) {
            workspace.write(rel, content).getOrThrow()
            rel
        } else {
            val target = if (exists) uniqueWorkspacePath(rel) else rel
            workspace.createFile(target, content).getOrThrow()
            target
        }
    }

}
