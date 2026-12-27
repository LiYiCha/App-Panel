package com.panel.app.ui.screens

import android.widget.Toast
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.DetailCard
import com.panel.app.ui.components.DetailRow
import com.panel.app.ui.components.NavigableActionCard
import com.panel.app.ui.components.SectionTitle
import com.panel.app.util.LocalScriptKit
import com.panel.corescript.store.WorkspaceFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 文件详情：从文件行的「更多 → 详情」进入。
 * 文件页点击文件直接进内容编辑；文件信息、复制路径等次要操作放在这里。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LocalFileDetailScreen(
    path: String,
    onBack: () -> Unit,
    onOpenEditor: (String) -> Unit,
    onRunFile: (String) -> Unit
) {
    val context = LocalContext.current
    var file by remember(path) { mutableStateOf<WorkspaceFile?>(null) }
    var loading by remember(path) { mutableStateOf(true) }
    var taskCount by remember(path) { mutableStateOf(0) }

    LaunchedEffect(path) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val node = LocalScriptKit.workspace.listFiles().firstOrNull { it.relativePath == path }
                Pair(node, LocalScriptKit.tasks.findByScript(path).size)
            }.getOrNull()
        }
        file = loaded?.first
        taskCount = loaded?.second ?: 0
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Column {
                        Text(
                            path.substringAfterLast('/'),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            path,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { onOpenEditor(path) }) {
                        Icon(Icons.Default.Edit, contentDescription = "编辑")
                    }
                    if (file?.lang != null) {
                        IconButton(onClick = {
                            if (path.isBlank()) {
                                Toast.makeText(context, "文件不存在", Toast.LENGTH_SHORT).show()
                            } else {
                                onRunFile(path)
                            }
                        }) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "运行",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (!loading && file == null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text("文件不存在或已被删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item { SectionTitle("文件信息") }
            item {
                DetailCard(title = "基本信息", icon = Icons.Default.Info) {
                    DetailRow("文件名", file?.name ?: path.substringAfterLast('/'), isMonospace = true)
                    DetailRow("相对路径", path, isMonospace = true)
                    DetailRow("类型", file?.lang?.label ?: "文本")
                    DetailRow("大小", file?.let { formatDetailSize(it.sizeBytes) } ?: "—")
                    DetailRow(
                        "修改时间",
                        file?.lastModified?.takeIf { it > 0 }?.let {
                            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(it))
                        } ?: "—"
                    )
                    DetailRow("所属任务", if (taskCount > 0) "$taskCount 个任务" else "未关联任务")
                }
            }

            item { SectionTitle("操作") }
            item {
                NavigableActionCard(
                    icon = Icons.Default.Edit,
                    title = "编辑内容",
                    subtitle = if (file?.lang != null) "修改代码并保存" else "查看与编辑文本内容",
                    badge = "编辑",
                    badgeColor = MaterialTheme.colorScheme.primary,
                    onClick = { onOpenEditor(path) }
                )
            }
            if (file?.lang != null) {
                item {
                    NavigableActionCard(
                        icon = Icons.Default.PlayArrow,
                        title = "运行",
                        subtitle = "启动 ${file?.lang?.label ?: "脚本"}，查看输出",
                        badge = "运行",
                        badgeColor = MaterialTheme.colorScheme.secondary,
                        onClick = { onRunFile(path) }
                    )
                }
            }
            item {
                NavigableActionCard(
                    icon = Icons.Default.ContentCopy,
                    title = "复制路径",
                    subtitle = path,
                    badge = "复制",
                    badgeColor = MaterialTheme.colorScheme.tertiary,
                    onClick = {
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("路径", path))
                        Toast.makeText(context, "已复制路径", Toast.LENGTH_SHORT).show()
                    }
                )
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

private fun formatDetailSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / 1024f / 1024f)
}
