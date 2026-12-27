package com.panel.app.ui.screens

import androidx.compose.runtime.Composable
import com.panel.app.data.model.UnifiedTask
import com.panel.app.ui.shared.TaskEditorDialog
import com.panel.app.ui.shared.TaskFormValues

/**
 * 任务新建/编辑对话框：远程面板与本地模式共用 [TaskEditorDialog]，
 * 这里只负责 UnifiedTask 与表单值之间的映射。
 */

@Composable
fun CreateTaskDialog(
    scriptFiles: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (UnifiedTask) -> Unit
) {
    TaskEditorDialog(
        title = "新建任务",
        initial = TaskFormValues(),
        scriptFiles = scriptFiles,
        confirmText = "创建",
        onDismiss = onDismiss,
        onConfirm = { form ->
            onConfirm(
                UnifiedTask(
                    id = "",
                    name = form.name,
                    command = form.command,
                    schedule = form.schedule,
                    statusText = "已就绪",
                    preCommand = form.preCommand.ifBlank { null },
                    postCommand = form.postCommand.ifBlank { null },
                    timeout = form.timeout.toIntOrNull() ?: 30,
                    workDir = form.workDir.ifBlank { null },
                    retryCount = form.retryCount.toIntOrNull() ?: 0,
                    retryInterval = form.retryInterval.toIntOrNull() ?: 0,
                    randomRange = form.randomRange.toIntOrNull() ?: 0,
                    labels = form.labels.split(",", "，")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                )
            )
        }
    )
}

@Composable
fun EditTaskDialog(
    task: UnifiedTask,
    onDismiss: () -> Unit,
    onConfirm: (UnifiedTask) -> Unit,
    scriptFiles: List<String> = emptyList()
) {
    TaskEditorDialog(
        title = "编辑任务",
        initial = TaskFormValues(
            name = task.name,
            command = task.command,
            schedule = task.schedule,
            preCommand = task.preCommand.orEmpty(),
            postCommand = task.postCommand.orEmpty(),
            timeout = task.timeout.toString(),
            workDir = task.workDir.orEmpty(),
            retryCount = task.retryCount.toString(),
            retryInterval = task.retryInterval.toString(),
            randomRange = task.randomRange.toString(),
            labels = task.labels.joinToString(", ")
        ),
        scriptFiles = scriptFiles,
        scriptPickerLabel = "更换目标脚本:",
        confirmText = "保存",
        onDismiss = onDismiss,
        onConfirm = { form ->
            onConfirm(
                task.copy(
                    name = form.name,
                    command = form.command,
                    schedule = form.schedule,
                    preCommand = form.preCommand.ifBlank { null },
                    postCommand = form.postCommand.ifBlank { null },
                    timeout = form.timeout.toIntOrNull() ?: task.timeout,
                    workDir = form.workDir.ifBlank { null },
                    retryCount = form.retryCount.toIntOrNull() ?: task.retryCount,
                    retryInterval = form.retryInterval.toIntOrNull() ?: task.retryInterval,
                    randomRange = form.randomRange.toIntOrNull() ?: task.randomRange,
                    labels = form.labels.split(",", "，")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                )
            )
        }
    )
}
