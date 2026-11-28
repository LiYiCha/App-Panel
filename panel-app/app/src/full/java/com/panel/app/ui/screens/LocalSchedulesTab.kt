package com.panel.app.ui.screens

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.local.LocalSchedule
import com.panel.app.data.local.LocalScheduleStore
import com.panel.app.util.CronNextRun
import com.panel.app.util.LocalScheduleManager
import com.panel.app.util.LocalScriptKit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地脚本「定时」页签：为脚本配置 cron，由 AlarmManager 在到点时由后台执行。
 * 只有在 full 变体下可达（standard 没有本地脚本中心）。
 */
@Composable
fun LocalSchedulesTab() {
    val context = LocalContext.current
    val store = remember { LocalScheduleStore(context) }
    var refresh by remember { mutableStateOf(0) }
    var editingScript by remember { mutableStateOf<String?>(null) }

    val scripts = remember(refresh) { LocalScriptKit.store.list() }
    val schedules = remember(refresh) { store.list().associateBy { it.scriptName } }
    val exactAlarmGranted = remember(refresh) { canScheduleExactAlarms(context) }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun applySchedule(schedule: LocalSchedule, enable: Boolean) {
        val updated = schedule.copy(enabled = enable)
        store.save(updated)
        if (enable) {
            LocalScheduleManager.scheduleNext(context, updated)
            requestNotificationPermission()
        } else {
            LocalScheduleManager.cancel(context, updated.scriptName)
        }
        refresh++
    }

    Column(Modifier.fillMaxSize()) {
        if (!exactAlarmGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        "未授予“精确闹钟”权限，定时可能被系统延迟数分钟",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Row {
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        }) { Text("去授权") }
                        TextButton(onClick = { refresh++ }) { Text("刷新状态") }
                    }
                }
            }
        }

        if (scripts.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "本地脚本库为空，先在「脚本」页新建脚本",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(scripts, key = { it.name }) { script ->
                    val schedule = schedules[script.name]
                    ScheduleRow(
                        scriptName = script.name,
                        schedule = schedule,
                        onEdit = { editingScript = script.name },
                        onToggle = { enable ->
                            schedule?.let { applySchedule(it, enable) }
                        }
                    )
                }
            }
        }
    }

    val currentEditing = editingScript
    if (currentEditing != null) {
        ScheduleEditDialog(
            scriptName = currentEditing,
            initial = schedules[currentEditing],
            onDismiss = { editingScript = null },
            onSave = { cron, enabled ->
                val base = schedules[currentEditing] ?: LocalSchedule(currentEditing, cron)
                applySchedule(base.copy(cron = cron), enabled)
                editingScript = null
            },
            onDelete = {
                LocalScheduleManager.cancel(context, currentEditing)
                store.remove(currentEditing)
                editingScript = null
                refresh++
            }
        )
    }
}

@Composable
private fun ScheduleRow(
    scriptName: String,
    schedule: LocalSchedule?,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    scriptName,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val next = if (schedule?.enabled == true) CronNextRun.computeNext(schedule.cron) else null
                val subtitle = when {
                    schedule == null -> "未设置定时"
                    !schedule.enabled -> "已暂停 · ${schedule.cron}"
                    next != null -> "下次 $next"
                    else -> "表达式无效 · ${schedule.cron}"
                }
                Text(
                    subtitle,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (schedule != null && schedule.lastRunAt > 0L) {
                    Text(
                        "上次运行 ${formatTime(schedule.lastRunAt)}",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Switch(
                checked = schedule?.enabled == true,
                enabled = schedule != null,
                onCheckedChange = onToggle
            )
            TextButton(onClick = onEdit) {
                Text(if (schedule == null) "设置" else "编辑", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ScheduleEditDialog(
    scriptName: String,
    initial: LocalSchedule?,
    onDismiss: () -> Unit,
    onSave: (cron: String, enabled: Boolean) -> Unit,
    onDelete: () -> Unit
) {
    var cron by remember { mutableStateOf(initial?.cron ?: "0 3 * * *") }
    var enabled by remember { mutableStateOf(initial?.enabled ?: true) }
    val preview = remember(cron) { CronNextRun.computeNext(cron.trim()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("定时运行") },
        text = {
            Column {
                Text(
                    scriptName,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = cron,
                    onValueChange = { cron = it },
                    label = { Text("Cron 表达式") },
                    placeholder = { Text("0 3 * * *") },
                    singleLine = true,
                    isError = preview == null,
                    supportingText = {
                        Text(
                            if (preview != null) "下次执行：$preview"
                            else "表达式无效（分 时 日 月 周，最小精度分钟）"
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("启用定时", fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                if (initial != null) {
                    TextButton(onClick = onDelete) {
                        Text("删除计划", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = preview != null,
                onClick = { onSave(cron.trim(), enabled) }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private fun canScheduleExactAlarms(context: Context): Boolean =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) true
    else context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() ?: true

private fun formatTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
