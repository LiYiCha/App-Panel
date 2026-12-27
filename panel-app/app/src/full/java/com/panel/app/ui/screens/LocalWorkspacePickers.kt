package com.panel.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.SearchPillField
import com.panel.corescript.store.WorkspaceFile
import com.panel.corescript.store.WorkspaceNode

// ---------------------------------------------------------------- 目录 / 文件选择抽屉

/**
 * 父目录选择抽屉：只展示目录树，点击目录行即选中（父目录），箭头单独展开/收起。
 * 用于新建文件 / 新建文件夹，替代手输相对路径。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceFolderPickerSheet(
    tree: List<WorkspaceNode>,
    title: String = "选择父目录",
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(setOf<String>()) }
    val dirs = remember(tree, expanded) { flattenDirectories(tree, expanded) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                "点击目录选中为父目录；根目录可直接选择",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))

            // 根目录
            FolderPickerRow(
                name = "工作区根目录",
                depth = 0,
                isRoot = true,
                expanded = true,
                hasChildren = false,
                onToggleExpand = {},
                onSelect = { onSelect("") }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                items(dirs, key = { it.first.relativePath }) { (node, depth) ->
                    FolderPickerRow(
                        name = node.name,
                        depth = depth,
                        isRoot = false,
                        expanded = node.relativePath in expanded,
                        hasChildren = node.children.any { it.isDirectory },
                        onToggleExpand = {
                            expanded = if (node.relativePath in expanded) expanded - node.relativePath
                            else expanded + node.relativePath
                        },
                        onSelect = { onSelect(node.relativePath) }
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderPickerRow(
    name: String,
    depth: Int,
    isRoot: Boolean,
    expanded: Boolean,
    hasChildren: Boolean,
    onToggleExpand: () -> Unit,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() }
            .padding(start = 4.dp + (depth * 14).dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (isRoot || expanded) Icons.Default.FolderOpen else Icons.Default.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(17.dp)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            name,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (hasChildren) {
            IconButton(onClick = onToggleExpand, modifier = Modifier.size(28.dp)) {
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = "选择",
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(4.dp))
    }
}

/**
 * 可运行脚本选择抽屉：替代任务创建里的超长下拉菜单，支持按名称/路径搜索。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceFilePickerSheet(
    files: List<WorkspaceFile>,
    title: String = "选择脚本文件",
    onDismiss: () -> Unit,
    onSelect: (WorkspaceFile) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(files, query) {
        val q = query.trim()
        if (q.isEmpty()) files
        else files.filter {
            it.relativePath.contains(q, ignoreCase = true) ||
                it.name.contains(q, ignoreCase = true)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                "仅显示工作区中的 .py / .js 文件",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            SearchPillField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索脚本名称或路径"
            )
            Spacer(Modifier.height(6.dp))
            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (files.isEmpty()) "工作区里还没有可运行的脚本" else "未匹配到脚本",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                    items(filtered, key = { it.relativePath }) { file ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(file) }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.InsertDriveFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    file.name,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    file.relativePath,
                                    fontSize = 9.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                formatStatSize(file.sizeBytes),
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.Default.ChevronRight,
                                contentDescription = "选择",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 工作区统计

data class WorkspaceStats(
    val fileCount: Int,
    val folderCount: Int,
    val totalBytes: Long,
    val byExtension: List<Triple<String, Int, Long>>,
    val largestFile: WorkspaceFile?,
    val recentFiles: List<WorkspaceFile>
)

/** 在 IO 线程调用：统计文件数、目录数、总大小、按扩展名分布与最近修改 */
fun computeWorkspaceStats(
    tree: List<WorkspaceNode>,
    files: List<WorkspaceFile>
): WorkspaceStats {
    val byExt = files.groupBy { extensionOf(it.name) }
        .map { (ext, list) -> Triple(ext, list.size, list.sumOf { it.sizeBytes }) }
        .sortedByDescending { it.third }
    return WorkspaceStats(
        fileCount = files.size,
        folderCount = countDirectories(tree),
        totalBytes = files.sumOf { it.sizeBytes },
        byExtension = byExt,
        largestFile = files.maxByOrNull { it.sizeBytes },
        recentFiles = files.sortedByDescending { it.lastModified }.take(5)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceStatsSheet(
    stats: WorkspaceStats,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "工作区统计",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("刷新", fontSize = 11.sp)
                }
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    StatCell("文件", stats.fileCount.toString())
                    StatCell("目录", stats.folderCount.toString())
                    StatCell("总大小", formatStatSize(stats.totalBytes))
                }
            }
            Text("按类型", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            if (stats.byExtension.isEmpty()) {
                Text("暂无文件", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                stats.byExtension.forEach { (ext, count, size) ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(ext, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        Text(
                            "$count 个 · ${formatStatSize(size)}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            stats.largestFile?.let { file ->
                Text("最大文件", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                Text(
                    "${file.relativePath} · ${formatStatSize(file.sizeBytes)}",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (stats.recentFiles.isNotEmpty()) {
                Text("最近修改", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                stats.recentFiles.forEach { file ->
                    Text(
                        "${file.relativePath} · ${formatStatSize(file.sizeBytes)}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(label, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------- 内部工具

private fun flattenDirectories(
    nodes: List<WorkspaceNode>,
    expanded: Set<String>,
    depth: Int = 0
): List<Pair<WorkspaceNode, Int>> {
    val out = mutableListOf<Pair<WorkspaceNode, Int>>()
    nodes.forEach { node ->
        if (node.isDirectory) {
            out += node to depth
            if (node.relativePath in expanded) {
                out += flattenDirectories(node.children, expanded, depth + 1)
            }
        }
    }
    return out
}

private fun countDirectories(nodes: List<WorkspaceNode>): Int =
    nodes.sumOf { node -> if (node.isDirectory) 1 + countDirectories(node.children) else 0 }

private fun extensionOf(name: String): String {
    val ext = name.substringAfterLast('.', "")
    return if (ext.isBlank()) "无扩展名" else ".$ext"
}

fun formatStatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / 1024f / 1024f)
}
