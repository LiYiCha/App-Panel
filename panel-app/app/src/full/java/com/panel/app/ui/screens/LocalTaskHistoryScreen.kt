package com.panel.app.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.panel.app.data.adapter.QinglongApiHelpers
import com.panel.app.data.local.LocalTask
import com.panel.app.data.local.LocalTaskLogs
import com.panel.app.data.local.LocalTaskRunLog
import com.panel.app.ui.components.StatusTone
import com.panel.app.ui.shared.ExecutionHistoryPage
import com.panel.app.ui.shared.ExecutionRecordUi
import com.panel.app.util.LocalScriptKit
import com.panel.corescript.runner.RunStatus
import com.panel.corescript.runner.ScriptRunBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地任务执行历史：与远程执行历史共用 [ExecutionHistoryPage]，
 * 只负责把 LocalTaskRunLog 映射成共享历史模型。
 */
@Composable
fun LocalTaskHistoryScreen(
    taskId: String,
    onBack: () -> Unit,
    onOpenConsole: (String) -> Unit
) {
    val context = LocalContext.current
    var task by remember(taskId) { mutableStateOf<LocalTask?>(null) }
    var logs by remember(taskId) { mutableStateOf<List<LocalTaskRunLog>>(emptyList()) }
    var isLoading by remember(taskId) { mutableStateOf(true) }
    var refreshKey by remember { mutableIntStateOf(0) }
    val currentRun by ScriptRunBus.currentRun.collectAsState()

    LaunchedEffect(taskId, refreshKey, currentRun?.runId, currentRun?.status) {
        if (logs.isEmpty()) isLoading = true
        val loadedTask = withContext(Dispatchers.IO) { LocalScriptKit.tasks.get(taskId) }
        val loadedLogs = withContext(Dispatchers.IO) { LocalTaskLogs.listForTask(context, taskId) }
        task = loadedTask
        logs = loadedLogs
        isLoading = false
    }

    val records = remember(logs, task) {
        val taskName = task?.name ?: "未命名任务"
        logs.map { log ->
            val (statusText, tone, success) = runStatusUi(log.status)
            ExecutionRecordUi(
                id = log.runId,
                scriptName = taskName,
                timeText = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
                    .format(Date(log.startedAt)),
                statusText = statusText,
                statusTone = tone,
                isSuccess = success,
                isRunning = log.status == RunStatus.RUNNING || log.status == RunStatus.PAUSED,
                durationText = log.durationSeconds?.let { QinglongApiHelpers.formatSeconds(it) },
                sizeText = formatHistorySize(log.sizeBytes)
            )
        }
    }

    ExecutionHistoryPage(
        title = "任务执行历史 (${records.size})",
        subtitle = "按脚本归类归档 · 点击展开即看各次输出",
        records = records,
        isRefreshing = isLoading,
        onBack = onBack,
        onRefresh = { refreshKey++ },
        onOpenRecord = { record -> onOpenConsole(record.id) }
    )
}

private fun runStatusUi(status: RunStatus?): Triple<String, StatusTone, Boolean?> = when (status) {
    RunStatus.SUCCESS -> Triple("成功", StatusTone.PRIMARY, true)
    RunStatus.FAILED -> Triple("失败", StatusTone.ERROR, false)
    RunStatus.STOPPED -> Triple("已停止", StatusTone.NEUTRAL, false)
    RunStatus.RUNNING -> Triple("运行中", StatusTone.SECONDARY, null)
    RunStatus.PAUSED -> Triple("已暂停", StatusTone.TERTIARY, null)
    null -> Triple("未完成", StatusTone.NEUTRAL, null)
}

private fun formatHistorySize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / 1024f / 1024f)
}
