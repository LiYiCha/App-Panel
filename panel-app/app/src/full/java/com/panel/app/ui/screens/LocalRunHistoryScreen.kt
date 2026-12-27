package com.panel.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import com.panel.app.ui.components.VerticalScrollbar
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.util.LocalScriptKit
import com.panel.app.util.formatRelativeTime
import com.panel.corescript.runner.RunStatus
import com.panel.corescript.store.RunLogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 运行日志独立页（设置 → 运行日志）：所有文件/任务的运行输出回放与清理。
 * 任务页只保留任务本身，不再混放运行记录。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalRunHistoryScreen(
    onBack: () -> Unit,
    onOpenConsole: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var logs by remember { mutableStateOf<List<RunLogEntry>>(emptyList()) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<RunLogEntry?>(null) }
    var showClear by remember { mutableStateOf(false) }

    LaunchedEffect(refreshKey) {
        logs = withContext(Dispatchers.IO) { LocalScriptKit.runLogStore(context).list() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Column {
                        Text("运行日志", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${logs.size} 条输出 · 点击回放",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (logs.isNotEmpty()) {
                        TextButton(onClick = { showClear = true }) { Text("清空", fontSize = 12.sp) }
                    }
                }
            )
        }
    ) { padding ->
        if (logs.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Default.History,
                    contentDescription = null,
                    modifier = Modifier.size(46.dp),
                    tint = MaterialTheme.colorScheme.outlineVariant
                )
                Spacer(Modifier.size(10.dp))
                Text("还没有运行日志", fontSize = 13.sp)
                Text(
                    "在文件或任务里运行一次，输出会自动记录在这里",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val listState = rememberLazyListState()
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(logs, key = { it.runId }) { entry ->
                        RunLogEntryRow(
                            entry = entry,
                            onOpen = { onOpenConsole(entry.runId) },
                            onDelete = { deleting = entry }
                        )
                    }
                }
                VerticalScrollbar(
                    state = listState,
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(vertical = 4.dp)
                )
            }
        }
    }

    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除日志", fontSize = 15.sp) },
            text = { Text("删除「${entry.scriptName}」这次运行的输出？", fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch(Dispatchers.IO) {
                        LocalScriptKit.runLogStore(context).delete(entry.runId)
                        withContext(Dispatchers.Main) { refreshKey++ }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("取消") }
            }
        )
    }

    if (showClear) {
        AlertDialog(
            onDismissRequest = { showClear = false },
            title = { Text("清空运行日志", fontSize = 15.sp) },
            text = { Text("将删除全部 ${logs.size} 条运行输出，不可恢复。", fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showClear = false
                    scope.launch(Dispatchers.IO) {
                        LocalScriptKit.runLogStore(context).clearAll()
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "已清空运行日志", Toast.LENGTH_SHORT).show()
                            refreshKey++
                        }
                    }
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClear = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun RunLogEntryRow(
    entry: RunLogEntry,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val statusColor = when (entry.status) {
        RunStatus.SUCCESS -> MaterialTheme.colorScheme.primary
        RunStatus.FAILED -> MaterialTheme.colorScheme.error
        RunStatus.RUNNING -> MaterialTheme.colorScheme.secondary
        RunStatus.PAUSED -> MaterialTheme.colorScheme.tertiary
        RunStatus.STOPPED -> MaterialTheme.colorScheme.outline
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val statusText = when (entry.status) {
        RunStatus.SUCCESS -> "成功"
        RunStatus.FAILED -> "失败"
        RunStatus.RUNNING -> "运行中"
        RunStatus.PAUSED -> "已暂停"
        RunStatus.STOPPED -> "已停止"
        null -> "未完成"
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen() },
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(statusColor)
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    entry.scriptName,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    buildString {
                        append(formatRelativeTime(entry.startedAt))
                        append(" · ").append(statusText)
                        entry.lang?.let { append(" · ").append(it.label) }
                        append(" · ").append(formatRunLogSize(entry.sizeBytes))
                    },
                    fontSize = 9.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "删除日志",
                    modifier = Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatRunLogSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / 1024f / 1024f)
}
