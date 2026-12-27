package com.panel.app.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.panel.app.data.adapter.QinglongApiHelpers
import com.panel.app.data.model.UnifiedTask
import com.panel.app.ui.components.StatusTone
import com.panel.app.ui.shared.TaskDetailInfo
import com.panel.app.ui.shared.TaskDetailPage
import com.panel.app.ui.viewmodel.MainViewModel

/**
 * 远程任务详情：只做 UnifiedTask → 共享详情模型的映射。
 * 页面本体与本地模式共用 [TaskDetailPage]。
 */
@Composable
fun CompactTaskDetailScreen(
    taskId: String,
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onOpenScriptEditor: (String) -> Unit,
    onOpenLog: (title: String, taskId: String, isRunning: Boolean) -> Unit = { _, _, _ -> },
    onOpenHistory: (taskId: String) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val task = uiState.tasks.find { it.id == taskId }
        ?: UnifiedTask(taskId, "任务详情", "", "", "已就绪")

    var showEditDialog by remember(taskId) { mutableStateOf(false) }

    LaunchedEffect(taskId) {
        viewModel.loadTaskInstancesAndLog(taskId) { _, _ -> }
    }

    if (showEditDialog) {
        EditTaskDialog(
            task = task,
            onDismiss = { showEditDialog = false },
            onConfirm = { updated ->
                viewModel.updateTask(updated)
                showEditDialog = false
            }
        )
    }

    val scriptSize = remember(task.command, uiState.scriptTree) {
        findScriptSizeForCommand(task.command, buildScriptSizeMap(uiState.scriptTree))
    }
    val cachedDuration = uiState.taskDurationCache[task.id]
    val durationText = when {
        task.lastRunningTime != null && task.lastRunningTime > 0 ->
            "${QinglongApiHelpers.formatSeconds(task.lastRunningTime)} (${task.lastRunningTime} 秒)"
        !cachedDuration.isNullOrBlank() -> cachedDuration
        else -> "未记录时长"
    }
    val scriptPath = remember(task.command) { extractScriptPath(task.command) }
    val historyCount = uiState.activeTaskInstances.size

    val info = TaskDetailInfo(
        id = task.id,
        name = task.name,
        subtitle = "ID: ${task.id}",
        command = task.command,
        schedule = task.schedule,
        extraSchedules = task.extraSchedules,
        statusText = task.statusText,
        statusTone = when {
            task.isRunning -> StatusTone.PRIMARY
            task.isDisabled -> StatusTone.NEUTRAL
            else -> StatusTone.SECONDARY
        },
        isRunning = task.isRunning,
        isDisabled = task.isDisabled,
        isPinned = task.isPinned,
        isEnabled = !task.isDisabled,
        pid = task.pid,
        scriptSize = scriptSize,
        lastRunTime = task.lastRunTime,
        nextRunTime = task.nextRunTime,
        durationText = durationText,
        historyCount = historyCount,
        logSubtitle = if (task.isRunning) "任务正在运行，点击跟随实时日志流" else "点击查看最新日志输出",
        logBadge = if (task.isRunning) "实时流" else "查看日志",
        historySubtitle = "已记录 $historyCount 条，点击查看完整历史",
        onOpenHistory = { onOpenHistory(task.id) },
        scriptSubtitle = "点击查看并编辑",
        scriptBadge = "源码编辑",
        advancedRows = buildList {
            add("超时时间" to if (task.timeout > 0) "${task.timeout} 秒" else "默认不限 (系统默认)")
            add(
                "失败重试" to if (task.retryCount > 0) "${task.retryCount} 次 (间隔: ${task.retryInterval} 秒)"
                else "不重试"
            )
            add("随机延时范围" to if (task.randomRange > 0) "0 ~ ${task.randomRange} 秒" else "无随机延时")
            add("工作目录" to (task.workDir?.ifBlank { null } ?: "默认 (面板 scripts 根目录)"))
            add("前置命令 (Pre-command)" to (task.preCommand?.ifBlank { null } ?: "无"))
            add("后置命令 (Post-command)" to (task.postCommand?.ifBlank { null } ?: "无"))
            add("多实例并发" to if (task.allowMultipleInstances) "允许并发执行" else "排队/独占执行")
            add("语言环境 / 运行时" to if (task.languages.isNotEmpty()) task.languages.joinToString(", ") else "默认环境")
            add("执行 Agent 节点" to (task.agentId?.ifBlank { null } ?: "Master 本地节点"))
            add("日志清理配置" to (task.cleanConfig?.ifBlank { null } ?: "按系统全局保留策略"))
        },
        labels = task.labels,
        createdAt = task.createdAt,
        updatedAt = task.updatedAt
    )

    TaskDetailPage(
        info = info,
        onBack = onBack,
        onTogglePin = { viewModel.pinTask(task.id, !task.isPinned) },
        onRun = { viewModel.runTask(task.id) },
        onStop = { viewModel.stopTask(task.id) },
        onToggleEnabled = { viewModel.toggleTask(task.id, it) },
        onEdit = { showEditDialog = true },
        onDelete = {
            viewModel.deleteTask(task.id)
            onBack()
        },
        onOpenLog = { onOpenLog(task.name, task.id, task.isRunning) },
        onOpenScript = { onOpenScriptEditor(scriptPath.ifBlank { task.name }) },
        loading = uiState.isLoading
    )
}

private fun extractScriptPath(command: String): String {
    val tokens = command.trim().split("\\s+".toRegex())
    return tokens.firstOrNull {
        it.contains('.') && (it.endsWith(".js") || it.endsWith(".py") || it.endsWith(".sh") || it.endsWith(".ts"))
    } ?: tokens.drop(1).firstOrNull() ?: ""
}
