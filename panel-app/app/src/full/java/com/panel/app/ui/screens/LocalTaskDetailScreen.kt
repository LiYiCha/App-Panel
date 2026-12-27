package com.panel.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import com.panel.app.data.adapter.QinglongApiHelpers
import com.panel.app.data.local.LocalTask
import com.panel.app.data.local.LocalTaskLogs
import com.panel.app.data.local.LocalTaskRunLog
import com.panel.app.ui.components.StatusTone
import com.panel.app.ui.shared.TaskDetailInfo
import com.panel.app.ui.shared.TaskDetailPage
import com.panel.app.util.CronNextRun
import com.panel.app.util.LocalScriptKit
import com.panel.app.util.LocalTaskScheduler
import com.panel.app.util.formatRelativeTime
import com.panel.app.util.middleEllipsize
import com.panel.corescript.runner.RunStatus
import com.panel.corescript.runner.ScriptRunBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地任务详情：只做 LocalTask → 共享详情模型的映射，页面本体与远程共用 [TaskDetailPage]。
 * 运行历史与远程一致，通过「执行历史」入口进入独立页，而不是内联在详情里。
 */
@Composable
fun LocalTaskDetailScreen(
    taskId: String,
    onBack: () -> Unit,
    onOpenConsole: (String) -> Unit,
    onOpenHistory: (String) -> Unit,
    onOpenEditor: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var task by remember(taskId) { mutableStateOf<LocalTask?>(null) }
    var history by remember(taskId) { mutableStateOf<List<LocalTaskRunLog>>(emptyList()) }
    var scriptMissing by remember(taskId) { mutableStateOf(false) }
    var showEdit by remember { mutableStateOf(false) }
    val currentRun by ScriptRunBus.currentRun.collectAsState()

    fun refreshHistory() {
        scope.launch(Dispatchers.IO) {
            val loaded = LocalTaskLogs.listForTask(context, taskId)
            withContext(Dispatchers.Main) { history = loaded }
        }
    }

    fun reloadTask() {
        scope.launch(Dispatchers.IO) {
            val loaded = LocalScriptKit.tasks.get(taskId)
            val missing = loaded?.let { !LocalScriptKit.workspace.exists(it.scriptPath) } ?: false
            withContext(Dispatchers.Main) {
                task = loaded
                scriptMissing = missing
            }
        }
    }

    LaunchedEffect(taskId) {
        reloadTask()
        refreshHistory()
    }
    LaunchedEffect(currentRun?.runId, currentRun?.status) {
        refreshHistory()
    }

    val current = task ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("任务不存在或已被删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    val latest = history.firstOrNull()
    val latestStyle = runStatusStyle(latest?.status)
    val latestTime = remember(latest?.startedAt) {
        latest?.let { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(it.startedAt)) }
    }
    val nextRun = remember(current.cron, current.enabled) {
        if (!current.enabled || current.cron.isBlank()) null
        else CronNextRun.computeNextMillis(current.cron)?.let {
            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(it))
        }
    }
    val running = latest != null &&
        (latest.status == RunStatus.RUNNING ||
            (currentRun?.runId == latest.runId &&
                (currentRun?.status == RunStatus.RUNNING || currentRun?.status == RunStatus.PAUSED)))

    fun runTask() {
        if (scriptMissing) {
            Toast.makeText(context, "脚本不存在: ${current.scriptPath}", Toast.LENGTH_LONG).show()
            return
        }
        scope.launch(Dispatchers.IO) {
            LocalScriptKit.startTask(context, current)
                .onSuccess {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "已开始运行「${current.name}」", Toast.LENGTH_SHORT).show()
                        refreshHistory()
                    }
                }
                .onFailure {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, it.message ?: "运行失败", Toast.LENGTH_LONG).show()
                    }
                }
        }
    }

    val info = TaskDetailInfo(
        id = current.id,
        name = current.name,
        subtitle = middleEllipsize(current.scriptPath, 30),
        command = current.scriptPath,
        schedule = current.cron,
        statusText = when {
            !current.enabled -> "已禁用"
            running -> "运行中"
            else -> "已启用"
        },
        statusTone = when {
            !current.enabled -> StatusTone.NEUTRAL
            running -> StatusTone.SECONDARY
            else -> StatusTone.PRIMARY
        },
        isRunning = running,
        isDisabled = !current.enabled,
        isPinned = current.pinned,
        isEnabled = current.enabled,
        warningText = if (scriptMissing) "脚本不存在：${current.scriptPath}" else null,
        extraRows = buildList {
            add("运行参数" to if (current.args.isEmpty()) "无" else current.args.joinToString(" "))
            add("结束通知" to if (current.notifyOnFinish) "开启" else "关闭")
            add(
                "最近运行" to (latest?.let {
                    "${latestStyle?.first ?: "已结束"} · ${formatRelativeTime(it.startedAt)}"
                } ?: "从未运行")
            )
        },
        lastRunTime = latestTime,
        nextRunTime = nextRun,
        durationText = latest?.durationSeconds?.takeIf { it > 0 }
            ?.let { "${QinglongApiHelpers.formatSeconds(it)} ($it 秒)" },
        historyCount = history.size,
        logSubtitle = latest?.let { "查看最近一次运行输出（${formatRelativeTime(it.startedAt)}）" }
            ?: "还没有运行记录，先运行一次",
        logBadge = if (latest != null) "查看日志" else "暂无日志",
        historySubtitle = "已记录 ${history.size} 条，点击查看完整历史",
        onOpenHistory = { onOpenHistory(current.id) },
        scriptSubtitle = middleEllipsize(current.scriptPath, 30),
        scriptBadge = "源码编辑"
    )

    TaskDetailPage(
        info = info,
        onBack = onBack,
        onTogglePin = {
            scope.launch(Dispatchers.IO) {
                LocalScriptKit.tasks.setPinned(current.id, !current.pinned)
                reloadTask()
            }
        },
        onRun = { runTask() },
        onStop = {
            latest?.runId?.let { runId ->
                LocalScriptKit.stopRun(context, runId)
                Toast.makeText(context, "已请求停止", Toast.LENGTH_SHORT).show()
                refreshHistory()
            }
        },
        onToggleEnabled = { enabled ->
            val updated = current.copy(enabled = enabled)
            scope.launch(Dispatchers.IO) {
                LocalScriptKit.tasks.save(updated)
                if (enabled) LocalTaskScheduler.scheduleNext(context, updated)
                else LocalTaskScheduler.cancel(context, current.id)
                withContext(Dispatchers.Main) { reloadTask() }
            }
        },
        onEdit = { showEdit = true },
        onDelete = {
            LocalTaskScheduler.cancel(context, current.id)
            scope.launch(Dispatchers.IO) {
                LocalScriptKit.tasks.delete(current.id)
                withContext(Dispatchers.Main) { onBack() }
            }
        },
        onOpenLog = {
            latest?.runId?.let(onOpenConsole) ?: Toast.makeText(context, "还没有运行记录", Toast.LENGTH_SHORT).show()
        },
        onOpenScript = {
            if (scriptMissing) Toast.makeText(context, "脚本不存在，无法打开", Toast.LENGTH_SHORT).show()
            else onOpenEditor(current.scriptPath)
        }
    )

    if (showEdit) {
        LocalEditTaskDialog(
            task = current,
            onDismiss = { showEdit = false },
            onSaved = { saved ->
                task = saved
                showEdit = false
                reloadTask()
            }
        )
    }
}

/** 运行状态 → 徽标文案与色调 */
private fun runStatusStyle(status: RunStatus?): Pair<String, StatusTone>? = when (status) {
    RunStatus.SUCCESS -> "成功" to StatusTone.PRIMARY
    RunStatus.FAILED -> "失败" to StatusTone.ERROR
    RunStatus.STOPPED -> "已停止" to StatusTone.NEUTRAL
    RunStatus.RUNNING -> "运行中" to StatusTone.SECONDARY
    RunStatus.PAUSED -> "已暂停" to StatusTone.TERTIARY
    else -> null
}
