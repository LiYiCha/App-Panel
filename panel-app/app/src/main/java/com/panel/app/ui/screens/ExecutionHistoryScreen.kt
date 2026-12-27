package com.panel.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.adapter.QinglongApiHelpers
import com.panel.app.data.model.RunningTaskInfo
import com.panel.app.data.model.TaskInstanceRecord
import com.panel.app.ui.components.StatusTone
import com.panel.app.ui.shared.ExecutionHistoryPage
import com.panel.app.ui.shared.ExecutionRecordUi
import com.panel.app.ui.viewmodel.MainViewModel

/**
 * 远程执行历史：只做 TaskInstanceRecord → 共享历史模型的映射，
 * 页面本体与本地模式共用 [ExecutionHistoryPage]。
 */
@Composable
fun ExecutionHistoryScreen(
    taskId: String? = null,
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onOpenLogViewer: (title: String, logPath: String, taskId: String, isRunning: Boolean) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val initialHistory = remember(taskId) {
        if (taskId.isNullOrBlank()) uiState.activeTaskInstances
        else uiState.activeTaskInstances.filter { it.taskId == taskId }
    }
    var historyList by remember(taskId) { mutableStateOf<List<TaskInstanceRecord>>(initialHistory) }
    var isLoading by remember(taskId) { mutableStateOf(initialHistory.isEmpty()) }
    var runningTasks by remember { mutableStateOf<List<RunningTaskInfo>>(emptyList()) }

    fun resolveRecordDuration(record: TaskInstanceRecord): String {
        if (record.duration.isNotBlank() && record.duration != "--") {
            return record.duration
        }
        val fromLogPath = record.logPath?.let { uiState.taskDurationCache[it] }
        if (!fromLogPath.isNullOrBlank()) return fromLogPath
        val fromId = uiState.taskDurationCache[record.id]
        if (!fromId.isNullOrBlank()) return fromId
        val fromTaskId = record.taskId?.let { uiState.taskDurationCache[it] }
        if (!fromTaskId.isNullOrBlank()) return fromTaskId
        if (record.statusText != "运行中" && !record.taskId.isNullOrBlank()) {
            val taskRunSec = uiState.tasks.find { it.id == record.taskId }?.lastRunningTime
            if (taskRunSec != null && taskRunSec > 0) {
                return QinglongApiHelpers.formatSeconds(taskRunSec)
            }
        }
        return "--"
    }

    LaunchedEffect(uiState.activeTaskInstances, taskId) {
        val relevant = if (taskId.isNullOrBlank()) {
            uiState.activeTaskInstances
        } else {
            uiState.activeTaskInstances.filter { it.taskId == taskId }
        }
        if (relevant.isNotEmpty()) {
            historyList = relevant
        }
    }

    fun loadData() {
        if (historyList.isEmpty()) {
            isLoading = true
        }
        viewModel.loadExecutionHistory(taskId) { list ->
            historyList = list
            isLoading = false
        }
        viewModel.loadRunningTasks { list, _ ->
            runningTasks = list
        }
    }

    LaunchedEffect(taskId) { loadData() }

    val records = remember(historyList, uiState.taskDurationCache, uiState.tasks) {
        historyList.map { record ->
            val running = record.statusText == "运行中"
            val stopped = record.statusText == "已停止"
            val success = !running && !stopped && (
                record.exitCode == 0 || record.statusText == "成功" || record.statusText == "已完成"
                )
            val failed = !running && !success && (
                record.statusText == "失败" || stopped || record.exitCode != 0
                )
            val duration = resolveRecordDuration(record).takeIf { it != "--" }
            ExecutionRecordUi(
                id = record.id,
                scriptName = record.taskName.ifBlank { "未命名脚本任务" },
                timeText = record.startTime,
                statusText = when {
                    running -> "运行中"
                    success -> "成功"
                    stopped -> "已停止"
                    record.statusText.isNotBlank() && record.statusText != "失败" -> record.statusText
                    else -> "失败(${record.exitCode})"
                },
                statusTone = when {
                    running -> StatusTone.SECONDARY
                    success -> StatusTone.PRIMARY
                    failed -> StatusTone.ERROR
                    else -> StatusTone.NEUTRAL
                },
                isSuccess = when {
                    running -> null
                    success -> true
                    failed -> false
                    else -> null
                },
                isRunning = running,
                durationText = duration
            )
        }
    }
    val recordById = remember(historyList) { historyList.associateBy { it.id } }

    ExecutionHistoryPage(
        title = if (!taskId.isNullOrBlank()) "任务执行历史 (${historyList.size})"
        else "全部执行历史 (${historyList.size})",
        subtitle = "按脚本归类归档 · 点击展开即看各次输出",
        records = records,
        isRefreshing = isLoading,
        onBack = onBack,
        onRefresh = { loadData() },
        onOpenRecord = { ui ->
            val record = recordById[ui.id] ?: return@ExecutionHistoryPage
            val logPath = record.logPath?.takeIf { it.isNotBlank() } ?: ""
            val recTaskId = record.taskId?.takeIf { it.isNotBlank() } ?: taskId ?: ""
            onOpenLogViewer(ui.scriptName, logPath, recTaskId, ui.isRunning)
        },
        header = {
            if (runningTasks.isNotEmpty()) {
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "运行中 (${runningTasks.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        runningTasks.forEach { task ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        task.name,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        buildString {
                                            append("任务 #${task.taskId}")
                                            task.elapsedSeconds?.let { append(" · 已运行 ${it}s") }
                                            task.pid?.let { append(" · PID $it") }
                                        },
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.75f)
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        viewModel.stopRunningTask(task)
                                        android.os.Handler(android.os.Looper.getMainLooper())
                                            .postDelayed({ loadData() }, 1200)
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    modifier = Modifier.height(28.dp),
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text("停止", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    )
}
