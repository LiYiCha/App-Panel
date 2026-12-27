package com.panel.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.io.ImportedTextFile

/** 同名脚本处理策略 */
enum class ImportDuplicateStrategy(val label: String) {
    SKIP("跳过同名"),
    OVERWRITE("覆盖同名"),
    RENAME("自动改名")
}

/** 导入进度 */
data class ImportProgress(
    val done: Int,
    val total: Int,
    val currentName: String
)

/** 导入结果汇总 */
data class ImportReport(
    val imported: List<String>,
    val skipped: List<String>,
    val failed: List<Pair<String, String>>
)

/**
 * 脚本导入预览与确认面板：文件清单、目标目录、重名策略与进度。
 * 目标目录由调用方通过 [targetSelector] 插槽提供，远程脚本页与本地脚本库可共用。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptImportSheet(
    files: List<ImportedTextFile>,
    targetSelector: @Composable () -> Unit,
    strategy: ImportDuplicateStrategy,
    onStrategyChange: (ImportDuplicateStrategy) -> Unit,
    progress: ImportProgress?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = {
            if (progress == null) onDismiss()
        },
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("导入脚本", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "已读取 ${files.size} 个文件",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { if (progress == null) onDismiss() },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "关闭",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 190.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(files) { file ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = file.fileName,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = formatImportSize(file.sizeBytes),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = file.encoding,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            targetSelector()

            Text(
                "同名文件处理",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ImportDuplicateStrategy.entries.forEach { item ->
                    FilterChip(
                        selected = strategy == item,
                        onClick = { onStrategyChange(item) },
                        enabled = progress == null,
                        label = { Text(item.label, fontSize = 11.sp) },
                        modifier = Modifier.height(32.dp)
                    )
                }
            }

            if (progress != null) {
                LinearProgressIndicator(
                    progress = {
                        if (progress.total <= 0) 0f
                        else progress.done.toFloat() / progress.total
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "正在导入 ${progress.done}/${progress.total}：${progress.currentName}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = progress == null
                ) { Text("取消") }
                Button(
                    onClick = onConfirm,
                    enabled = progress == null && files.isNotEmpty()
                ) { Text("开始导入") }
            }
        }
    }
}

/** 导入结果汇总对话框：成功/跳过/失败逐项展示 */
@Composable
fun ImportReportDialog(
    report: ImportReport,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入完成", fontSize = 15.sp) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "成功 ${report.imported.size} 个 · 跳过 ${report.skipped.size} 个 · 失败 ${report.failed.size} 个",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                if (report.skipped.isNotEmpty()) {
                    Text("已跳过", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    report.skipped.take(10).forEach {
                        Text("· $it", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (report.failed.isNotEmpty()) {
                    Text("失败明细", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    report.failed.take(20).forEach { (name, reason) ->
                        Text(
                            "· $name：$reason",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        }
    )
}

private fun formatImportSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / 1024f / 1024f)
}
