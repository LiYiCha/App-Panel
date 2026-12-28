package com.panel.app.ui.screens

import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import com.panel.app.ui.components.VerticalScrollbar
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Javascript
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.SearchPillField
import com.panel.app.util.LocalScriptKit
import com.panel.app.util.middleEllipsize
import com.panel.corescript.store.LocalWorkspaceStore
import com.panel.corescript.store.WorkspaceNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * 文件页：真实目录工作区（项目 / 文件夹 / 文件）。
 * 点击文件直接进入内容编辑，文件信息与复制路径收在「更多 → 详情」里；
 * 支持新建、导入、重命名、移动、删除（可勾选删除关联任务）；
 * 搜索框只匹配文件名和相对路径；点击文件直接进入编辑器，详情页只提供元数据和明确操作。
 */
@Composable
fun LocalWorkspaceContent(
    refreshKey: Int,
    onOpenEditor: (String) -> Unit,
    onOpenEditorAtLine: (String, Int) -> Unit,
    onOpenFileDetail: (String) -> Unit,
    onOpenConsole: (String) -> Unit,
    onRequestCreateTask: (String) -> Unit,
    onChanged: () -> Unit,
    createRequest: Int = 0,
    importRequest: Int = 0,
    statsRequest: Int = 0,
    onActionConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val workspace = LocalScriptKit.workspace

    var query by remember { mutableStateOf("") }
    var collapsed by remember { mutableStateOf(setOf<String>()) }
    var showNewFile by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    var newFileParent by remember { mutableStateOf("") }
    var newFolderParent by remember { mutableStateOf("") }
    var showFileParentPicker by remember { mutableStateOf(false) }
    var showFolderParentPicker by remember { mutableStateOf(false) }
    var workspaceStats by remember { mutableStateOf<WorkspaceStats?>(null) }
    var showStatsSheet by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<WorkspaceNode?>(null) }
    var moving by remember { mutableStateOf<WorkspaceNode?>(null) }
    var deletingFile by remember { mutableStateOf<WorkspaceNode?>(null) }
    var deletingFolder by remember { mutableStateOf<WorkspaceNode?>(null) }

    var tree by remember { mutableStateOf<List<WorkspaceNode>>(emptyList()) }
    var files by remember { mutableStateOf<List<com.panel.corescript.store.WorkspaceFile>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(refreshKey) {
        val loadedData = withContext(Dispatchers.IO) {
            workspace.tree() to workspace.listFiles()
        }
        tree = loadedData.first
        files = loadedData.second
        loaded = true
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    var ok = 0
                    val errors = mutableListOf<String>()
                    uris.forEach { uri ->
                        importFile(context, uri)
                            .onSuccess { ok++ }
                            .onFailure { errors.add(it.message ?: "导入失败") }
                    }
                    ok to errors
                }
                val (ok, errors) = result
                val message = buildString {
                    append("已导入 $ok 个文件")
                    if (errors.isNotEmpty()) append("，${errors.size} 个失败")
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                if (errors.isNotEmpty()) {
                    Toast.makeText(context, errors.first(), Toast.LENGTH_LONG).show()
                }
                if (ok > 0) onChanged()
            }
        }
    }

    // 选择系统目录：整目录递归导入（保留子目录结构）
    val folderImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { importFolderTree(context, uri) }
                result.onSuccess { count ->
                    Toast.makeText(context, "已导入文件夹，共 $count 个文件", Toast.LENGTH_SHORT).show()
                    onChanged()
                }.onFailure { e ->
                    Toast.makeText(context, e.message ?: "导入文件夹失败", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val zipImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { importZip(context, uri) }
                result.onSuccess { count ->
                    Toast.makeText(context, "已导入 $count 个文件", Toast.LENGTH_SHORT).show()
                    onChanged()
                }.onFailure { e ->
                    Toast.makeText(context, e.message ?: "导入失败", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // 顶栏「新建/导入」动作：通过请求计数下发，页面内不再放大按钮
    LaunchedEffect(createRequest) {
        when (createRequest) {
            1 -> {
                newFileParent = ""
                showNewFile = true
            }
            2 -> {
                newFolderParent = ""
                showNewFolder = true
            }
        }
        if (createRequest > 0) onActionConsumed()
    }
    LaunchedEffect(importRequest) {
        when (importRequest) {
            1 -> importLauncher.launch(
                arrayOf("text/*", "application/json", "application/javascript", "application/octet-stream")
            )
            2 -> folderImportLauncher.launch(null)
            3 -> zipImportLauncher.launch(
                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
            )
        }
        if (importRequest > 0) onActionConsumed()
    }
    // 统计入口在标题栏（导入左侧），这里只负责计算并弹抽屉
    LaunchedEffect(statsRequest) {
        if (statsRequest <= 0) return@LaunchedEffect
        val computed = withContext(Dispatchers.IO) { computeWorkspaceStats(tree, files) }
        workspaceStats = computed
        showStatsSheet = true
        onActionConsumed()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SearchPillField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索脚本文件或目录名称...",
                modifier = Modifier.weight(1f)
            )
        }

        val searching = query.isNotBlank()
        val visibleNodes = remember(tree, query, collapsed) {
            if (searching) {
                flattenAll(tree).filter {
                    it.name.contains(query.trim(), ignoreCase = true) ||
                        it.relativePath.contains(query.trim(), ignoreCase = true)
                }
            } else {
                flattenVisible(tree, collapsed)
            }
        }

        if (!loaded) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else if (tree.isEmpty()) {
            // 注意：用 tree 判断而不是 files —— 只有空文件夹时也必须进入树列表，
            // 否则新建文件夹后仍显示"工作区还是空的"，看起来像创建没生效
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Default.Description,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.outlineVariant
                )
                Spacer(Modifier.height(10.dp))
                Text("工作区还是空的", fontSize = 13.sp)
                Text(
                    "新建项目文件，或导入已有脚本 / 文本文件",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { showNewFile = true }) { Text("新建文件", fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        importLauncher.launch(arrayOf("text/*", "application/json", "application/javascript"))
                    }) { Text("导入文件", fontSize = 12.sp) }
                }
            }
        } else if (visibleNodes.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("无匹配文件", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            val listState = rememberLazyListState()
            Row(modifier = Modifier.weight(1f)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(vertical = 6.dp)
                ) {
                    items(visibleNodes, key = { it.relativePath }) { node ->
                        WorkspaceRow(
                            node = node,
                            collapsed = node.relativePath in collapsed,
                            onToggle = {
                                collapsed = if (node.relativePath in collapsed) collapsed - node.relativePath
                                else collapsed + node.relativePath
                            },
                            onOpenContent = { onOpenEditor(node.relativePath) },
                            onOpenDetail = { onOpenFileDetail(node.relativePath) },
                            onRunFile = {
                                LocalScriptKit.startFile(context, node.relativePath)
                                    .onSuccess { runId ->
                                        Toast.makeText(context, "已开始运行", Toast.LENGTH_SHORT).show()
                                        onOpenConsole(runId)
                                    }
                                    .onFailure { e ->
                                        Toast.makeText(context, e.message ?: "运行失败", Toast.LENGTH_LONG).show()
                                    }
                            },
                            onCreateTask = { onRequestCreateTask(node.relativePath) },
                            onCopyPath = { copyWorkspacePath(context, node.relativePath) },
                            onCreateFileInside = {
                                newFileParent = node.relativePath
                                showNewFile = true
                            },
                            onCreateFolderInside = {
                                newFolderParent = node.relativePath
                                showNewFolder = true
                            },
                            onRename = { renaming = node },
                            onMove = { moving = node },
                            onDelete = {
                                if (node.isDirectory) deletingFolder = node else deletingFile = node
                            }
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

    if (showNewFile) {
        var name by remember { mutableStateOf("") }
        var ext by remember { mutableStateOf(".py") }
        val parentLabel = newFileParent.ifBlank { "工作区根目录" }
        val trimmed = name.trim()
        val hasExt = Regex("\\.[A-Za-z0-9]{1,8}$").containsMatchIn(trimmed)
        val fileName = when {
            trimmed.isEmpty() -> ""
            hasExt -> trimmed
            else -> "$trimmed$ext"
        }
        val previewPath = when {
            fileName.isEmpty() -> "—"
            newFileParent.isBlank() -> fileName
            else -> "$newFileParent/$fileName"
        }
        AlertDialog(
            onDismissRequest = { showNewFile = false },
            title = { Text("新建文件", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showFileParentPicker = true },
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "父目录：${middleEllipsize(parentLabel, 30)}",
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("文件名", fontSize = 11.sp) },
                        placeholder = { Text("例如 main", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("扩展名", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        listOf(".py", ".js", ".sh", ".txt", ".json").forEach { option ->
                            FilterChip(
                                selected = ext == option,
                                onClick = { ext = option },
                                label = { Text(option, fontSize = 11.sp) },
                                modifier = Modifier.height(28.dp)
                            )
                        }
                    }
                    Text(
                        "将创建：${middleEllipsize(previewPath, 32)}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = trimmed.isNotBlank(),
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            workspace.createFile(previewPath).onSuccess {
                                withContext(Dispatchers.Main) {
                                    showNewFile = false
                                    onChanged()
                                }
                            }.onFailure { e ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, e.message ?: "创建失败", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFile = false }) { Text("取消") }
            }
        )
    }

    if (showNewFolder) {
        var name by remember { mutableStateOf("") }
        val parentLabel = newFolderParent.ifBlank { "工作区根目录" }
        val trimmed = name.trim()
        val previewPath = when {
            trimmed.isEmpty() -> "—"
            newFolderParent.isBlank() -> trimmed
            else -> "$newFolderParent/$trimmed"
        }
        AlertDialog(
            onDismissRequest = { showNewFolder = false },
            title = { Text("新建文件夹", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showFolderParentPicker = true },
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "父目录：${middleEllipsize(parentLabel, 30)}",
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("文件夹名", fontSize = 11.sp) },
                        placeholder = { Text("例如 lib", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "将创建：${middleEllipsize(previewPath, 32)}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = trimmed.isNotBlank(),
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            workspace.createFolder(previewPath).onSuccess {
                                withContext(Dispatchers.Main) {
                                    showNewFolder = false
                                    onChanged()
                                }
                            }.onFailure { e ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, e.message ?: "创建失败", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolder = false }) { Text("取消") }
            }
        )
    }

    if (showFileParentPicker) {
        WorkspaceFolderPickerSheet(
            tree = tree,
            title = "选择文件父目录",
            onDismiss = { showFileParentPicker = false },
            onSelect = { selected ->
                newFileParent = selected
                showFileParentPicker = false
            }
        )
    }

    if (showFolderParentPicker) {
        WorkspaceFolderPickerSheet(
            tree = tree,
            title = "选择文件夹父目录",
            onDismiss = { showFolderParentPicker = false },
            onSelect = { selected ->
                newFolderParent = selected
                showFolderParentPicker = false
            }
        )
    }

    if (showStatsSheet) {
        workspaceStats?.let { stats ->
            WorkspaceStatsSheet(
                stats = stats,
                onDismiss = { showStatsSheet = false },
                onRefresh = {
                    scope.launch {
                        workspaceStats = withContext(Dispatchers.IO) {
                            computeWorkspaceStats(tree, files)
                        }
                    }
                }
            )
        }
    }

    renaming?.let { node ->
        var newName by remember(node.relativePath) { mutableStateOf(node.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("重命名", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(node.relativePath, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text(if (node.isDirectory) "新文件夹名" else "新文件名", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val parent = node.relativePath.substringBeforeLast('/', "")
                        val newPath = if (parent.isEmpty()) newName.trim() else "$parent/${newName.trim()}"
                        scope.launch(Dispatchers.IO) {
                            workspace.rename(node.relativePath, newPath).onSuccess {
                                remapTasks(node.relativePath, newPath, node.isDirectory)
                                withContext(Dispatchers.Main) {
                                    renaming = null
                                    onChanged()
                                }
                            }.onFailure { e ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, e.message ?: "重命名失败", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { renaming = null }) { Text("取消") }
            }
        )
    }

    moving?.let { node ->
        var target by remember(node.relativePath) { mutableStateOf(node.relativePath.substringBeforeLast('/', "")) }
        AlertDialog(
            onDismissRequest = { moving = null },
            title = { Text("移动", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(node.relativePath, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = target,
                        onValueChange = { target = it },
                        label = { Text("目标目录（留空为工作区根）", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = node.name
                    val newPath = if (target.isBlank()) name else "${target.trim()}/$name"
                    scope.launch(Dispatchers.IO) {
                        workspace.rename(node.relativePath, newPath).onSuccess {
                            remapTasks(node.relativePath, newPath, node.isDirectory)
                            withContext(Dispatchers.Main) {
                                moving = null
                                onChanged()
                            }
                        }.onFailure { e ->
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, e.message ?: "移动失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }) { Text("移动") }
            },
            dismissButton = {
                TextButton(onClick = { moving = null }) { Text("取消") }
            }
        )
    }

    deletingFile?.let { node ->
        val associated = remember(node.relativePath) { LocalScriptKit.tasks.findByScript(node.relativePath) }
        var deleteTasks by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deletingFile = null },
            title = { Text("删除文件", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("确定删除 ${middleEllipsize(node.relativePath, 36)}？该操作不可恢复。", fontSize = 12.sp)
                    if (associated.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { deleteTasks = !deleteTasks }
                        ) {
                            Checkbox(checked = deleteTasks, onCheckedChange = { deleteTasks = it })
                            Text("同时删除关联的 ${associated.size} 个任务", fontSize = 12.sp)
                        }
                        Text(
                            "不勾选时任务会保留，并标记为脚本缺失。",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        workspace.deleteFile(node.relativePath).onSuccess {
                            if (deleteTasks) {
                                LocalScriptKit.tasks.deleteByScript(node.relativePath)
                            }
                            withContext(Dispatchers.Main) {
                                deletingFile = null
                                onChanged()
                            }
                        }.onFailure { e ->
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, e.message ?: "删除失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingFile = null }) { Text("取消") }
            }
        )
    }

    deletingFolder?.let { node ->
        val associated = remember(node.relativePath) { LocalScriptKit.tasks.findByFolder(node.relativePath) }
        var deleteTasks by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deletingFolder = null },
            title = { Text("删除文件夹", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("确定删除 ${middleEllipsize(node.relativePath, 36)} 及其全部内容？", fontSize = 12.sp)
                    if (associated.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { deleteTasks = !deleteTasks }
                        ) {
                            Checkbox(checked = deleteTasks, onCheckedChange = { deleteTasks = it })
                            Text("同时删除关联的 ${associated.size} 个任务", fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        workspace.deleteFolder(node.relativePath).onSuccess {
                            if (deleteTasks) {
                                associated.forEach { LocalScriptKit.tasks.delete(it.id) }
                            }
                            withContext(Dispatchers.Main) {
                                deletingFolder = null
                                onChanged()
                            }
                        }.onFailure { e ->
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, e.message ?: "删除失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingFolder = null }) { Text("取消") }
            }
        )
    }
}

private fun remapTasks(oldPath: String, newPath: String, isDirectory: Boolean) {
    LocalScriptKit.tasks.list().forEach { task ->
        val matches = if (isDirectory) {
            task.scriptPath == oldPath || task.scriptPath.startsWith("$oldPath/")
        } else {
            task.scriptPath == oldPath
        }
        if (matches) {
            LocalScriptKit.tasks.save(task.copy(scriptPath = newPath + task.scriptPath.removePrefix(oldPath)))
        }
    }
}

@Composable
private fun WorkspaceRow(
    node: WorkspaceNode,
    collapsed: Boolean,
    onToggle: () -> Unit,
    onOpenContent: () -> Unit,
    onOpenDetail: () -> Unit,
    onRunFile: () -> Unit,
    onCopyPath: () -> Unit,
    onCreateTask: () -> Unit,
    onCreateFileInside: () -> Unit,
    onCreateFolderInside: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val isScript = node.file?.lang != null
    val icon = when {
        node.isDirectory -> if (collapsed) Icons.Default.Folder else Icons.Default.FolderOpen
        node.name.endsWith(".py") -> Icons.Default.Code
        node.name.endsWith(".js") -> Icons.Default.Javascript
        node.name.endsWith(".sh") -> Icons.Default.Terminal
        else -> Icons.Default.Description
    }
    // 与远程文件页一致的紧凑树行：层级引导线 + 图标 + 等宽文件名 + 尺寸
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { if (node.isDirectory) onToggle() else onOpenContent() },
        shape = RoundedCornerShape(6.dp),
        color = if (node.isDirectory) MaterialTheme.colorScheme.surfaceVariant
        else MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 2.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                repeat(node.depth) {
                    Spacer(Modifier.width(5.dp))
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(16.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Icon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (node.isDirectory) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = node.name,
                        fontSize = 12.sp,
                        fontWeight = if (node.isDirectory) FontWeight.SemiBold else null,
                        fontFamily = if (node.isDirectory) FontFamily.Default else FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!node.isDirectory) {
                        val sizeText = formatWorkspaceSize(node.file?.sizeBytes ?: 0L)
                        val mtimeText = com.panel.app.util.TimeFormat.short(node.file?.lastModified).takeIf { it != "-" }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = sizeText,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (mtimeText != null) {
                                Text(
                                    text = mtimeText,
                                    fontSize = 9.sp,
                                    lineHeight = 11.sp,
                                    style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
            if (isScript) {
                IconButton(onClick = onRunFile, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = "运行",
                        modifier = Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "更多",
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (node.isDirectory) {
                        DropdownMenuItem(
                            text = { Text("新建文件", fontSize = 12.sp) },
                            leadingIcon = {
                                Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(15.dp))
                            },
                            onClick = {
                                menuOpen = false
                                onCreateFileInside()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("新建文件夹", fontSize = 12.sp) },
                            leadingIcon = {
                                Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(15.dp))
                            },
                            onClick = {
                                menuOpen = false
                                onCreateFolderInside()
                            }
                        )
                        HorizontalDivider()
                    }
                    if (!node.isDirectory) {
                        // 仅脚本文件展示运行/调试/设为任务，普通文本文件保持精简
                        if (node.file?.lang != null) {
                            DropdownMenuItem(
                                text = { Text("运行", fontSize = 12.sp) },
                                leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp)) },
                                onClick = {
                                    menuOpen = false
                                    onRunFile()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("设为任务", fontSize = 12.sp) },
                                leadingIcon = { Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(15.dp)) },
                                onClick = {
                                    menuOpen = false
                                    onCreateTask()
                                }
                            )
                        }
                        // 文件信息、复制路径统一收进详情页
                        DropdownMenuItem(
                            text = { Text("详情", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(15.dp)) },
                            onClick = {
                                menuOpen = false
                                onOpenDetail()
                            }
                        )
                    }
                    if (node.isDirectory) {
                        DropdownMenuItem(
                            text = { Text("复制路径", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp)) },
                            onClick = {
                                menuOpen = false
                                onCopyPath()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("重命名", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        onClick = {
                            menuOpen = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("移动", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        onClick = {
                            menuOpen = false
                            onMove()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}


private fun flattenVisible(nodes: List<WorkspaceNode>, collapsed: Set<String>): List<WorkspaceNode> {
    val out = mutableListOf<WorkspaceNode>()
    fun walk(list: List<WorkspaceNode>) {
        list.forEach { node ->
            out += node
            if (node.isDirectory && node.relativePath !in collapsed) walk(node.children)
        }
    }
    walk(nodes)
    return out
}

private fun flattenAll(nodes: List<WorkspaceNode>): List<WorkspaceNode> {
    val out = mutableListOf<WorkspaceNode>()
    fun walk(list: List<WorkspaceNode>) {
        list.forEach { node ->
            out += node
            walk(node.children)
        }
    }
    walk(nodes)
    return out
}

private fun formatWorkspaceSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / 1024f / 1024f)
}

/** 复制工作区相对路径：列表里长路径会被中间省略，复制后可拿到完整值 */
private fun copyWorkspacePath(context: android.content.Context, path: String) {
    val manager = context.getSystemService(android.content.ClipboardManager::class.java)
    manager?.setPrimaryClip(android.content.ClipData.newPlainText("路径", path))
    Toast.makeText(context, "已复制：$path", Toast.LENGTH_SHORT).show()
}

/** 导入单个文本文件到工作区根目录；同名时自动追加序号 */
private fun importFile(context: android.content.Context, uri: Uri): Result<String> {
    val name = queryDisplayName(context, uri) ?: "imported.txt"
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: error("无法读取文件")
    if (bytes.size > 5 * 1024 * 1024) error("文件过大（上限 5MB）")
    if (bytes.contains(0.toByte())) error("不支持二进制文件")
    val text = bytes.toString(Charsets.UTF_8)
    val workspace = LocalScriptKit.workspace
    val target = uniquePath(workspace, name)
    workspace.createFile(target, text).getOrThrow()
    return Result.success(target)
}

/**
 * 导入 zip：保留 zip 内的相对路径（支持直接导入项目目录），
 * 非法路径与二进制条目跳过；同名文件自动追加序号。
 */
private fun importZip(context: android.content.Context, uri: Uri): Result<Int> = runCatching {
    val workspace = LocalScriptKit.workspace
    var count = 0
    context.contentResolver.openInputStream(uri)?.use { raw ->
        ZipInputStream(raw.buffered()).use { zip ->
            var entry: ZipEntry? = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val rel = com.panel.corescript.store.LocalWorkspaceStore.normalize(entry.name)
                    if (rel != null && rel.isNotBlank()) {
                        val bytes = zip.readBytes()
                        if (bytes.size <= 5 * 1024 * 1024 && !bytes.contains(0.toByte())) {
                            val target = uniquePath(workspace, rel)
                            workspace.createFile(target, bytes.toString(Charsets.UTF_8))
                            count++
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }
    count
}

/** 目录导入上限：避免用户误选超大目录把应用私有空间写满 */
private const val FOLDER_IMPORT_MAX_FILES = 300
private const val FOLDER_IMPORT_MAX_DEPTH = 8

/**
 * 导入系统目录：递归复制文件与子目录（保留结构）。
 * 跳过二进制与超过 5MB 的文件；空目录也会创建，保证导入结果可见。
 */
private fun importFolderTree(context: android.content.Context, treeUri: Uri): Result<Int> = runCatching {
    val workspace = LocalScriptKit.workspace
    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
    val rawName = queryDisplayName(context, rootDocUri)?.trim().orEmpty()
    val rootSegment = LocalWorkspaceStore.normalize(rawName).orEmpty().ifBlank { "导入目录" }
    val topFolder = uniqueFolderPath(workspace, rootSegment)
    workspace.createFolder(topFolder).getOrThrow()

    var count = 0
    fun copyChildren(parentDocId: String, relDir: String, depth: Int) {
        if (count >= FOLDER_IMPORT_MAX_FILES || depth > FOLDER_IMPORT_MAX_DEPTH) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        context.contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (count >= FOLDER_IMPORT_MAX_FILES) return
                val childId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2)
                val segment = LocalWorkspaceStore.normalize(name) ?: continue
                val rel = "$relDir/$segment"
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    runCatching { workspace.createFolder(rel) }
                    copyChildren(childId, rel, depth + 1)
                } else {
                    val bytes = context.contentResolver.openInputStream(
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    )?.use { it.readBytes() } ?: continue
                    if (bytes.size > 5 * 1024 * 1024 || bytes.contains(0.toByte())) continue
                    workspace.createFile(rel, bytes.toString(Charsets.UTF_8)).getOrThrow()
                    count++
                }
            }
        }
    }
    copyChildren(rootDocId, topFolder, 0)
    count
}

private fun uniqueFolderPath(
    workspace: LocalWorkspaceStore,
    path: String
): String {
    if (!workspace.exists(path)) return path
    var index = 1
    while (true) {
        val candidate = "$path($index)"
        if (!workspace.exists(candidate)) return candidate
        index++
    }
}

private fun uniquePath(
    workspace: com.panel.corescript.store.LocalWorkspaceStore,
    path: String
): String {
    if (!workspace.exists(path)) return path
    val dir = path.substringBeforeLast('/', "")
    val name = path.substringAfterLast('/')
    val base = name.substringBeforeLast('.', name)
    val ext = name.substringAfterLast('.', "")
    var index = 1
    while (true) {
        val candidateName = if (ext.isEmpty()) "$base($index)" else "$base($index).$ext"
        val candidate = if (dir.isEmpty()) candidateName else "$dir/$candidateName"
        if (!workspace.exists(candidate)) return candidate
        index++
    }
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
