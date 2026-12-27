package com.panel.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import com.panel.app.data.local.LocalTask
import com.panel.app.data.local.LocalTaskLogs
import com.panel.app.data.local.LocalTaskRunLog
import com.panel.app.ui.shared.TaskEditorDialog
import com.panel.app.ui.shared.TaskFormValues
import com.panel.app.ui.shared.TaskListItem
import com.panel.app.ui.shared.TaskListPage
import com.panel.app.ui.shared.TaskSortType
import com.panel.app.util.CronNextRun
import com.panel.app.util.LocalScriptKit
import com.panel.app.util.LocalTaskScheduler
import com.panel.app.util.TimeFormat
import com.panel.corescript.engine.ScriptLang
import com.panel.corescript.runner.RunStatus
import com.panel.corescript.runner.ScriptRunBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 任务页：本地任务 / 运行记录两个分段。
 * 任务分段与远程面板共用 [TaskListPage]；本文件只做数据映射与本地动作。
 */
@Composable
fun LocalTaskListContent(
    refreshKey: Int,
    onOpenTask: (String) -> Unit,
    onChanged: () -> Unit,
    onCreateTask: () -> Unit,
    sort: TaskSortType = TaskSortType.DEFAULT,
    batchMode: Boolean = false,
    onBatchModeChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tasks by remember { mutableStateOf<List<LocalTask>>(emptyList()) }
    var missingPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lastRuns by remember { mutableStateOf<Map<String, LocalTaskRunLog>>(emptyMap()) }
    var scriptSizes by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var deletingTask by remember { mutableStateOf<LocalTask?>(null) }
    var selectedIds by rememberSaveable { mutableStateOf(setOf<String>()) }
    var pendingBatchDelete by remember { mutableStateOf<List<LocalTask>?>(null) }

    val currentRun by ScriptRunBus.currentRun.collectAsState()

    // 退出批量模式时清空选中，避免下次进入残留勾选
    LaunchedEffect(batchMode) {
        if (!batchMode) selectedIds = emptySet()
    }

    LaunchedEffect(refreshKey, currentRun?.runId, currentRun?.status) {
        val loaded = withContext(Dispatchers.IO) { LocalScriptKit.tasks.list() }
        val files = withContext(Dispatchers.IO) { LocalScriptKit.workspace.listFiles() }
        val missing = withContext(Dispatchers.IO) {
            loaded.filter { !LocalScriptKit.workspace.exists(it.scriptPath) }
                .map { it.scriptPath }
                .toSet()
        }
        // 运行记录按 taskId 归档：同一脚本挂多个任务时互不影响
        val history = withContext(Dispatchers.IO) { LocalTaskLogs.listAll(context) }
        tasks = loaded.sortedWith(compareByDescending<LocalTask> { it.pinned }.thenBy { it.name })
        missingPaths = missing
        scriptSizes = files.associate { it.relativePath to formatTaskScriptSize(it.sizeBytes) }
        lastRuns = history.groupBy { it.taskId }.mapValues { it.value.first() }
    }

    val runningRunId = currentRun
        ?.takeIf { it.status == RunStatus.RUNNING || it.status == RunStatus.PAUSED }
        ?.runId
    val items = remember(tasks, lastRuns, scriptSizes, missingPaths, selectedIds, runningRunId) {
        tasks.map { task ->
            val lastRun = lastRuns[task.id]
            TaskListItem(
                id = task.id,
                name = task.name,
                command = task.scriptPath,
                schedule = task.cron,
                // 与远程一致：只有本任务最近一次运行仍在运行时才显示运行中
                isRunning = runningRunId != null && lastRun?.runId == runningRunId,
                isDisabled = !task.enabled,
                isPinned = task.pinned,
                lastRunText = lastRun?.let { TimeFormat.short(it.startedAt) },
                durationSeconds = lastRun?.durationSeconds,
                scriptSize = scriptSizes[task.scriptPath],
                warningText = if (task.scriptPath in missingPaths) "脚本缺失" else null,
                selected = task.id in selectedIds
            )
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TaskListPage(
            modifier = Modifier.fillMaxSize(),
                    items = items,
                    sortType = sort,
                    batchMode = batchMode,
                    selectedIds = selectedIds,
                    onSelect = { id ->
                        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                    },
                    onSelectAll = { checked ->
                        selectedIds = if (checked) tasks.map { it.id }.toSet() else emptySet()
                    },
                    onOpenDetail = onOpenTask,
                    onToggleEnabled = { id, enabled ->
                        tasks.find { it.id == id }?.let { task ->
                            val updated = task.copy(enabled = enabled)
                            scope.launch(Dispatchers.IO) {
                                LocalScriptKit.tasks.save(updated)
                                if (enabled) LocalTaskScheduler.scheduleNext(context, updated)
                                else LocalTaskScheduler.cancel(context, task.id)
                                withContext(Dispatchers.Main) { onChanged() }
                            }
                        }
                    },
                    onTogglePin = { id ->
                        tasks.find { it.id == id }?.let { task ->
                            scope.launch(Dispatchers.IO) {
                                LocalScriptKit.tasks.setPinned(task.id, !task.pinned)
                                withContext(Dispatchers.Main) { onChanged() }
                            }
                        }
                    },
                    onRunOrStop = { id ->
                        tasks.find { it.id == id }?.let { task ->
                            val runningRun = lastRuns[task.id]
                                ?.takeIf { it.runId == runningRunId }
                            if (runningRun != null) {
                                LocalScriptKit.stopRun(context, runningRun.runId)
                                Toast.makeText(context, "已请求停止「${task.name}」", Toast.LENGTH_SHORT).show()
                            } else if (task.scriptPath in missingPaths) {
                                Toast.makeText(context, "脚本不存在: ${task.scriptPath}", Toast.LENGTH_LONG).show()
                            } else {
                                scope.launch(Dispatchers.IO) {
                                    LocalScriptKit.startTask(context, task)
                                        .onSuccess {
                                            withContext(Dispatchers.Main) {
                                                Toast.makeText(context, "已开始运行「${task.name}」", Toast.LENGTH_SHORT).show()
                                                onChanged()
                                            }
                                        }
                                        .onFailure {
                                            withContext(Dispatchers.Main) {
                                                Toast.makeText(context, it.message ?: "运行失败", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                }
                            }
                        }
                    },
                    onOpenLog = {},
                    onEdit = { id -> onOpenTask(id) },
                    onDelete = { id -> tasks.find { it.id == id }?.let { deletingTask = it } },
                    onBatchRun = { ids ->
                        val targets = tasks.filter { it.id in ids }
                        scope.launch(Dispatchers.IO) {
                            var ok = 0
                            var fail = 0
                            targets.forEach { task ->
                                if (task.scriptPath in missingPaths) fail++ else {
                                    LocalScriptKit.startTask(context, task)
                                        .onSuccess { ok++ }
                                        .onFailure { fail++ }
                                }
                            }
                            withContext(Dispatchers.Main) {
                                onBatchModeChange(false)
                                selectedIds = emptySet()
                                Toast.makeText(
                                    context,
                                    buildString {
                                        append("已启动 $ok 个任务")
                                        if (fail > 0) append("，$fail 个失败")
                                    },
                                    Toast.LENGTH_SHORT
                                ).show()
                                onChanged()
                            }
                        }
                    },
                    onBatchStop = { ids ->
                        val targets = tasks.filter { it.id in ids }
                        var stopped = 0
                        targets.forEach { task ->
                            lastRuns[task.id]?.runId?.let { runId ->
                                LocalScriptKit.stopRun(context, runId)
                                stopped++
                            }
                        }
                        Toast.makeText(
                            context,
                            if (stopped == 0) "所选任务没有可停止的运行" else "已请求停止 $stopped 个运行",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onBatchEnable = { ids, enabled ->
                        scope.launch(Dispatchers.IO) {
                            tasks.filter { it.id in ids }.forEach { task ->
                                val updated = task.copy(enabled = enabled)
                                LocalScriptKit.tasks.save(updated)
                                if (enabled) LocalTaskScheduler.scheduleNext(context, updated)
                                else LocalTaskScheduler.cancel(context, task.id)
                            }
                            withContext(Dispatchers.Main) { onChanged() }
                        }
                    },
                    onBatchPin = { ids, pinned ->
                        scope.launch(Dispatchers.IO) {
                            tasks.filter { it.id in ids }.forEach { task ->
                                LocalScriptKit.tasks.setPinned(task.id, pinned)
                            }
                            withContext(Dispatchers.Main) { onChanged() }
                        }
                    },
                    onBatchDelete = { ids ->
                        pendingBatchDelete = tasks.filter { it.id in ids }
                    },
                    emptyText = "暂无定时任务"
                )
    }

    deletingTask?.let { task ->
        AlertDialog(
            onDismissRequest = { deletingTask = null },
            title = { Text("删除任务", fontSize = 15.sp) },
            text = { Text("确定删除「${task.name}」？脚本文件不会被删除。", fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    LocalTaskScheduler.cancel(context, task.id)
                    scope.launch(Dispatchers.IO) {
                        LocalScriptKit.tasks.delete(task.id)
                        withContext(Dispatchers.Main) {
                            deletingTask = null
                            onChanged()
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingTask = null }) { Text("取消") }
            }
        )
    }

    pendingBatchDelete?.let { targets ->
        AlertDialog(
            onDismissRequest = { pendingBatchDelete = null },
            title = { Text("批量删除任务", fontSize = 15.sp) },
            text = { Text("确定删除选中的 ${targets.size} 个任务？脚本文件与历史日志不会被删除。", fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    pendingBatchDelete = null
                    scope.launch(Dispatchers.IO) {
                        targets.forEach { task ->
                            LocalTaskScheduler.cancel(context, task.id)
                            LocalScriptKit.tasks.delete(task.id)
                        }
                        withContext(Dispatchers.Main) {
                            onBatchModeChange(false)
                            selectedIds = emptySet()
                            Toast.makeText(context, "已删除 ${targets.size} 个任务", Toast.LENGTH_SHORT).show()
                            onChanged()
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingBatchDelete = null }) { Text("取消") }
            }
        )
    }
}

/**
 * 新建任务：与远程共用 [TaskEditorDialog]，仅数据落库方式不同。
 */
@Composable
fun LocalCreateTaskDialog(
    initialScriptPath: String = "",
    onDismiss: () -> Unit,
    onCreated: (LocalTask) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var runnableFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        runnableFiles = withContext(Dispatchers.IO) {
            LocalScriptKit.workspace.listFiles()
                .filter { it.lang != null }
                .map { it.relativePath }
        }
    }
    val initialName = remember(initialScriptPath) {
        initialScriptPath.substringAfterLast('/').substringBeforeLast('.')
    }

    TaskEditorDialog(
        title = "新建任务",
        initial = TaskFormValues(
            name = initialName,
            command = initialScriptPath
        ),
        scriptFiles = runnableFiles,
        scriptFilesEmptyText = "工作区里还没有可运行的 .js / .py 文件，请先到文件页新建或导入。",
        scriptPickerLabel = "选择工作区脚本:",
        commandLabel = "脚本路径（工作区相对路径）",
        plainScriptPath = true,
        showAdvanced = false,
        showRunOptions = true,
        confirmText = "创建",
        onDismiss = onDismiss,
        onConfirm = { form ->
            when {
                ScriptLang.fromFileName(form.command) == null ->
                    Toast.makeText(context, "仅支持 .js / .py 文件", Toast.LENGTH_SHORT).show()
                form.enabled && form.schedule.isNotBlank() &&
                    CronNextRun.computeNextMillis(form.schedule) == null ->
                    Toast.makeText(context, "Cron 表达式无效", Toast.LENGTH_SHORT).show()
                else -> scope.launch(Dispatchers.IO) {
                    val task = LocalScriptKit.tasks.create(
                        name = form.name,
                        scriptPath = form.command,
                        cron = form.schedule,
                        enabled = form.enabled && form.schedule.isNotBlank(),
                        args = LocalTaskLogs.parseArgs(form.args),
                        notifyOnFinish = form.notifyOnFinish,
                        networkMode = form.networkMode,
                        allowedHosts = parseHosts(form.allowedHosts),
                        allowPrivateIps = form.allowPrivateIps
                    )
                    if (task.enabled) LocalTaskScheduler.scheduleNext(context, task)
                    withContext(Dispatchers.Main) { onCreated(task) }
                }
            }
        }
    )
}

/**
 * 编辑任务：与新建任务共用同一套共享表单，额外保留启用定时 / 参数 / 通知。
 */
@Composable
fun LocalEditTaskDialog(
    task: LocalTask,
    onDismiss: () -> Unit,
    onSaved: (LocalTask) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var runnableFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        runnableFiles = withContext(Dispatchers.IO) {
            LocalScriptKit.workspace.listFiles()
                .filter { it.lang != null }
                .map { it.relativePath }
        }
    }

    TaskEditorDialog(
        title = "编辑任务",
        initial = TaskFormValues(
            name = task.name,
            command = task.scriptPath,
            schedule = task.cron,
            enabled = task.enabled,
            args = LocalTaskLogs.argsText(task.args),
            notifyOnFinish = task.notifyOnFinish,
            networkMode = task.networkMode,
            allowedHosts = task.allowedHosts.joinToString(", "),
            allowPrivateIps = task.allowPrivateIps
        ),
        scriptFiles = runnableFiles,
        scriptPickerLabel = "更换目标脚本:",
        commandLabel = "脚本路径（工作区相对路径）",
        plainScriptPath = true,
        showAdvanced = false,
        showRunOptions = true,
        confirmText = "保存",
        onDismiss = onDismiss,
        onConfirm = { form ->
            when {
                ScriptLang.fromFileName(form.command) == null ->
                    Toast.makeText(context, "仅支持 .js / .py 文件", Toast.LENGTH_SHORT).show()
                form.enabled && form.schedule.isNotBlank() &&
                    CronNextRun.computeNextMillis(form.schedule) == null ->
                    Toast.makeText(context, "Cron 表达式无效", Toast.LENGTH_SHORT).show()
                else -> scope.launch(Dispatchers.IO) {
                    val updated = task.copy(
                        name = form.name.trim(),
                        scriptPath = form.command.trim(),
                        cron = form.schedule.trim(),
                        args = LocalTaskLogs.parseArgs(form.args),
                        notifyOnFinish = form.notifyOnFinish,
                        enabled = form.enabled && form.schedule.isNotBlank(),
                        networkMode = form.networkMode,
                        allowedHosts = parseHosts(form.allowedHosts),
                        allowPrivateIps = form.allowPrivateIps
                    )
                    val saved = LocalScriptKit.tasks.save(updated)
                    if (saved.enabled) LocalTaskScheduler.scheduleNext(context, saved)
                    else LocalTaskScheduler.cancel(context, saved.id)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "已保存", Toast.LENGTH_SHORT).show()
                        onSaved(saved)
                    }
                }
            }
        }
    )
}

private fun formatTaskScriptSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / 1024f / 1024f)
}

private fun parseHosts(raw: String): List<String> = raw.split(',', '\n')
    .map { it.trim().lowercase().trimEnd('.') }
    .filter { it.isNotBlank() }
    .distinct()
