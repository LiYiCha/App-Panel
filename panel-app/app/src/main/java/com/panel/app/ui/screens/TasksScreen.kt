package com.panel.app.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.sp
import com.panel.app.data.model.ScriptNode
import com.panel.app.data.model.UnifiedTask
import com.panel.app.data.model.extractScriptFiles
import com.panel.app.ui.shared.TaskListItem
import com.panel.app.ui.shared.TaskListPage
import com.panel.app.ui.shared.TaskSortType
import com.panel.app.ui.viewmodel.MainViewModel
import com.panel.app.util.TimeFormat

/**
 * 远程任务页：只负责把面板数据映射成共享任务模型，页面本体在 [TaskListPage]。
 * 本地模式走同一套页面，避免两份列表/卡片实现继续分叉。
 */
@Composable
fun TasksScreen(
    viewModel: MainViewModel,
    showCreateDialog: Boolean = false,
    onDismissCreateDialog: () -> Unit = {},
    onOpenTaskDetail: (String) -> Unit,
    onOpenLog: (String) -> Unit,
    currentSubTab: Int = 0,
    sortType: TaskSortType = TaskSortType.DEFAULT,
    onSortTypeChange: (TaskSortType) -> Unit = {},
    /** 引导页预览专用：非空时替代真实任务列表，仅展示不落库 */
    previewTasks: List<UnifiedTask>? = null
) {
    val uiState by viewModel.uiState.collectAsState()
    val baseTasks = previewTasks ?: uiState.tasks
    val previewMode = previewTasks != null
    var localShowCreateDialog by remember { mutableStateOf(false) }
    var editingTask by remember { mutableStateOf<UnifiedTask?>(null) }
    var deletingTask by remember { mutableStateOf<UnifiedTask?>(null) }

    val scriptSizeMap = remember(uiState.scriptTree) { buildScriptSizeMap(uiState.scriptTree) }
    val items = remember(baseTasks, scriptSizeMap) { baseTasks.map { it.toTaskListItem(scriptSizeMap) } }
    val selectedIds = remember(baseTasks) { baseTasks.filter { it.selected }.map { it.id }.toSet() }

    TaskListPage(
        items = items,
        sortType = sortType,
        batchMode = !previewMode && uiState.isTaskBatchMode,
        selectedIds = selectedIds,
        onSelect = { viewModel.toggleTaskSelection(it) },
        onSelectAll = { viewModel.selectAllTasks(it) },
        onOpenDetail = onOpenTaskDetail,
        onToggleEnabled = { id, enabled -> viewModel.toggleTask(id, enabled) },
        onTogglePin = { id ->
            baseTasks.find { it.id == id }?.let { viewModel.pinTask(id, !it.isPinned) }
        },
        onRunOrStop = { id ->
            baseTasks.find { it.id == id }?.let {
                if (it.isRunning) viewModel.stopTask(id) else viewModel.runTask(id)
            }
        },
        onOpenLog = onOpenLog,
        onEdit = { id -> baseTasks.find { it.id == id }?.let { editingTask = it } },
        onDelete = { id -> baseTasks.find { it.id == id }?.let { deletingTask = it } },
        onBatchRun = { ids -> if (!previewMode) viewModel.batchRunTasks(ids) },
        onBatchStop = { ids -> if (!previewMode) viewModel.batchStopTasks(ids) },
        onBatchEnable = { ids, enabled -> if (!previewMode) viewModel.batchToggleTasks(ids, enabled) },
        onBatchPin = { ids, pinned -> if (!previewMode) viewModel.batchPinTasks(ids, pinned) },
        onBatchDelete = { ids -> if (!previewMode) viewModel.batchDeleteTasks(ids) },
        interactive = !previewMode,
        isRefreshing = !previewMode && uiState.isLoading,
        onRefresh = { if (!previewMode) viewModel.refreshTasks() },
        runningAnimConfig = uiState.runningCardAnim,
        emptyText = "暂无定时任务"
    )

    if (showCreateDialog || localShowCreateDialog) {
        CreateTaskDialog(
            scriptFiles = uiState.scriptTree.extractScriptFiles(),
            onDismiss = {
                onDismissCreateDialog()
                localShowCreateDialog = false
            },
            onConfirm = { newTask ->
                viewModel.createTask(newTask)
                onDismissCreateDialog()
                localShowCreateDialog = false
            }
        )
    }

    editingTask?.let { task ->
        EditTaskDialog(
            task = task,
            scriptFiles = uiState.scriptTree.extractScriptFiles(),
            onDismiss = { editingTask = null },
            onConfirm = { updated ->
                viewModel.updateTask(updated)
                editingTask = null
            }
        )
    }

    deletingTask?.let { task ->
        AlertDialog(
            onDismissRequest = { deletingTask = null },
            title = { Text("确认删除任务", fontSize = 15.sp) },
            text = { Text("确定要删除定时任务 [${task.name}] 吗？", fontSize = 12.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteTask(task.id)
                        deletingTask = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingTask = null }) { Text("取消") }
            }
        )
    }
}

/** 远程 UnifiedTask → 共享列表模型 */
fun UnifiedTask.toTaskListItem(scriptSizeMap: Map<String, String> = emptyMap()): TaskListItem = TaskListItem(
    id = id,
    name = name,
    command = command,
    schedule = schedule,
    isRunning = isRunning,
    isDisabled = isDisabled,
    isPinned = isPinned,
    isQueued = statusText == "排队中",
    lastRunText = TimeFormat.short(lastExecutionTime),
    durationSeconds = lastRunningTime,
    scriptSize = findScriptSizeForCommand(command, scriptSizeMap),
    selected = selected
)

/**
 * 遍历脚本树建立映射，提取每个脚本文件的尺寸（支持全路径、无前导斜杠路径和纯文件名匹配）
 */
fun buildScriptSizeMap(nodes: List<ScriptNode>): Map<String, String> {
    val map = mutableMapOf<String, String>()
    fun traverse(list: List<ScriptNode>) {
        for (node in list) {
            if (!node.isDir && !node.size.isNullOrBlank() && node.size != "-") {
                val size = node.size
                map[node.path] = size
                map[node.path.trimStart('/')] = size
                map[node.name] = size
            }
            node.children?.let { traverse(it) }
        }
    }
    traverse(nodes)
    return map
}

/**
 * 从任务执行命令中解析出脚本路径或文件名，并从尺寸映射中查找文件大小
 */
fun findScriptSizeForCommand(command: String, sizeMap: Map<String, String>): String? {
    if (command.isBlank() || sizeMap.isEmpty()) return null
    val tokens = command.trim().split("\\s+".toRegex())
    for (token in tokens.reversed()) {
        val clean = token.removeSurrounding("\"", "'").removePrefix("./").removePrefix("/")
        if (clean.contains(".")) {
            sizeMap[clean]?.let { return it }
            val baseName = clean.substringAfterLast('/')
            sizeMap[baseName]?.let { return it }
        }
    }
    return null
}
