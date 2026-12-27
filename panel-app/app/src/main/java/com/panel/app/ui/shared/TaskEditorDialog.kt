package com.panel.app.ui.shared

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.ScriptFilePickerSection
import com.panel.app.util.CronExpressionDescriber

/**
 * 任务表单的统一状态：远程 UnifiedTask 与本地 LocalTask 都先映射到这里，
 * 页面只负责把表单值写回各自的模型。
 */
data class TaskFormValues(
    val name: String = "",
    val command: String = "",
    val schedule: String = "0 8 * * *",
    val preCommand: String = "",
    val postCommand: String = "",
    val timeout: String = "30",
    val workDir: String = "",
    val retryCount: String = "0",
    val retryInterval: String = "0",
    val randomRange: String = "0",
    val labels: String = "",
    /** 本地任务：启用定时 */
    val enabled: Boolean = false,
    /** 本地任务：运行参数，每行一个 */
    val args: String = "",
    /** 本地任务：运行结束通知 */
    val notifyOnFinish: Boolean = true,
    /** QuickJS 网络模式：ANY / HTTPS_ONLY / ALLOWLIST */
    val networkMode: String = "ANY",
    val allowedHosts: String = "",
    val allowPrivateIps: Boolean = true
)

/**
 * 任务新建/编辑对话框共享实现。
 * 远程面板与本地模式使用同一套字段、脚本选择器与 Cron 预设；
 * 远程独有的高级配置与本地独有的运行配置通过开关按需展示。
 */
@Composable
fun TaskEditorDialog(
    title: String,
    initial: TaskFormValues,
    scriptFiles: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (TaskFormValues) -> Unit,
    confirmText: String,
    commandLabel: String = "执行命令 (例如 python3 checkin.py)",
    scriptPickerLabel: String = "选择脚本文件:",
    scriptFilesEmptyText: String? = null,
    /** 选择脚本时直接回填工作区相对路径（本地任务），否则回填带解释器的命令（远程） */
    plainScriptPath: Boolean = false,
    showAdvanced: Boolean = true,
    showRunOptions: Boolean = false
) {
    var name by remember(initial) { mutableStateOf(initial.name) }
    var command by remember(initial) { mutableStateOf(initial.command) }
    var schedule by remember(initial) { mutableStateOf(initial.schedule) }
    var showAdvancedFields by remember { mutableStateOf(false) }

    var preCommand by remember(initial) { mutableStateOf(initial.preCommand) }
    var postCommand by remember(initial) { mutableStateOf(initial.postCommand) }
    var timeoutStr by remember(initial) { mutableStateOf(initial.timeout) }
    var workDir by remember(initial) { mutableStateOf(initial.workDir) }
    var retryCountStr by remember(initial) { mutableStateOf(initial.retryCount) }
    var retryIntervalStr by remember(initial) { mutableStateOf(initial.retryInterval) }
    var randomRangeStr by remember(initial) { mutableStateOf(initial.randomRange) }
    var labelsStr by remember(initial) { mutableStateOf(initial.labels) }

    var enabled by remember(initial) { mutableStateOf(initial.enabled) }
    var argsText by remember(initial) { mutableStateOf(initial.args) }
    var notifyOnFinish by remember(initial) { mutableStateOf(initial.notifyOnFinish) }
    var networkMode by remember(initial) { mutableStateOf(initial.networkMode) }
    var allowedHosts by remember(initial) { mutableStateOf(initial.allowedHosts) }
    var allowPrivateIps by remember(initial) { mutableStateOf(initial.allowPrivateIps) }

    val scrollState = rememberScrollState()
    val cronDesc = remember(schedule) { CronExpressionDescriber.describe(schedule) }
    val presets = remember(schedule) {
        if (schedule.trim().split("\\s+".toRegex()).size == 6) {
            CronExpressionDescriber.PRESETS_6_PART
        } else {
            CronExpressionDescriber.PRESETS_5_PART
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 15.sp) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ScriptFilePickerSection(
                    scriptFiles = scriptFiles,
                    onPicked = { taskName, suggestedCommand ->
                        name = taskName
                        command = suggestedCommand
                    },
                    labelText = scriptPickerLabel,
                    plainPath = plainScriptPath
                )
                if (scriptFiles.isEmpty() && scriptFilesEmptyText != null) {
                    Text(
                        scriptFilesEmptyText,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("任务名称", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text(commandLabel, fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = schedule,
                    onValueChange = { schedule = it },
                    label = { Text("定时规则 (Cron)", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (cronDesc.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                cronDesc,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                Text("常用预设:", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(presets) { preset ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (schedule == preset.expression) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.clickable { schedule = preset.expression }
                        ) {
                            Text(
                                text = preset.label,
                                fontSize = 10.sp,
                                color = if (schedule == preset.expression) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                if (showAdvanced || showRunOptions) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showAdvancedFields = !showAdvancedFields }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (showAdvancedFields) "收起高级配置 ▲" else "展开更多配置 ▼",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                if (showAdvancedFields && showAdvanced) {
                    OutlinedTextField(
                        value = preCommand,
                        onValueChange = { preCommand = it },
                        label = { Text("前置命令 (选填)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = postCommand,
                        onValueChange = { postCommand = it },
                        label = { Text("后置命令 (选填)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = timeoutStr,
                            onValueChange = { timeoutStr = it },
                            label = { Text("超时(秒)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = workDir,
                            onValueChange = { workDir = it },
                            label = { Text("工作目录(选填)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = retryCountStr,
                            onValueChange = { retryCountStr = it },
                            label = { Text("重试次数", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = retryIntervalStr,
                            onValueChange = { retryIntervalStr = it },
                            label = { Text("重试间隔(秒)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = randomRangeStr,
                            onValueChange = { randomRangeStr = it },
                            label = { Text("随机延时(秒)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = labelsStr,
                        onValueChange = { labelsStr = it },
                        label = { Text("标签 (逗号分隔)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (showAdvancedFields && showRunOptions) {
                    OutlinedTextField(
                        value = argsText,
                        onValueChange = { argsText = it },
                        label = { Text("运行参数（每行一个）", fontSize = 11.sp) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("启用定时", fontSize = 12.sp)
                        Switch(
                            checked = enabled,
                            onCheckedChange = { enabled = it },
                            enabled = schedule.isNotBlank()
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("运行结束通知", fontSize = 12.sp)
                        Switch(checked = notifyOnFinish, onCheckedChange = { notifyOnFinish = it })
                    }
                    Text("QuickJS 网络策略（不限制 Python 脚本及原生依赖）", fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("ANY" to "任意", "HTTPS_ONLY" to "仅 HTTPS", "ALLOWLIST" to "域名白名单").forEach { (mode, label) ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (networkMode == mode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.clickable { networkMode = mode }
                            ) {
                                Text(label, fontSize = 10.sp,
                                    color = if (networkMode == mode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
                            }
                        }
                    }
                    if (networkMode == "ALLOWLIST") {
                        OutlinedTextField(
                            value = allowedHosts,
                            onValueChange = { allowedHosts = it },
                            label = { Text("允许的域名（逗号分隔）", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("允许访问局域网 / 本机", fontSize = 12.sp)
                        Switch(checked = allowPrivateIps, onCheckedChange = { allowPrivateIps = it })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && command.isNotBlank(),
                onClick = {
                    onConfirm(
                        TaskFormValues(
                            name = name.trim(),
                            command = command.trim(),
                            schedule = schedule.trim(),
                            preCommand = preCommand.trim(),
                            postCommand = postCommand.trim(),
                            timeout = timeoutStr.trim(),
                            workDir = workDir.trim(),
                            retryCount = retryCountStr.trim(),
                            retryInterval = retryIntervalStr.trim(),
                            randomRange = randomRangeStr.trim(),
                            labels = labelsStr.trim(),
                            enabled = enabled,
                            args = argsText,
                            notifyOnFinish = notifyOnFinish,
                            networkMode = networkMode,
                            allowedHosts = allowedHosts.trim(),
                            allowPrivateIps = allowPrivateIps
                        )
                    )
                }
            ) {
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
