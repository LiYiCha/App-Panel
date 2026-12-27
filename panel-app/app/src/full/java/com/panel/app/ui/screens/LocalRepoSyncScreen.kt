package com.panel.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.local.LocalRepoStore
import com.panel.app.data.local.LocalRepoSub
import com.panel.app.util.LocalRepoFetcher
import com.panel.app.util.LocalScriptKit
import com.panel.app.util.formatRelativeTime
import com.panel.app.util.middleEllipsize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 本地拉库独立页（与远程「仓库订阅」同为整页）：
 * 管理仓库地址并一键同步到工作区，支持 GitHub / Gitee 仓库页、zip 直链与 raw 单文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalRepoSyncScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { LocalRepoStore(context) }
    var repos by remember { mutableStateOf<List<LocalRepoSub>>(emptyList()) }
    var showEditor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<LocalRepoSub?>(null) }
    var syncingId by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<LocalRepoSub?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(refresh) {
        repos = withContext(Dispatchers.IO) { store.list() }
    }

    fun syncOne(item: LocalRepoSub) {
        if (syncingId != null) return
        syncingId = item.id
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val r = LocalRepoFetcher.sync(item, LocalScriptKit.workspace)
                val at = System.currentTimeMillis()
                r.onSuccess { report ->
                    store.markSynced(item.id, at, report.message, report.files)
                }.onFailure { e ->
                    store.markSynced(item.id, at, e.message ?: "同步失败", 0)
                }
                r
            }
            syncingId = null
            refresh++
            result.onSuccess {
                // 通知本地文件页重新加载
                LocalScriptKit.bumpWorkspaceRevision()
                Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(context, "拉取失败：${it.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = { Text("仓库拉取", fontSize = 15.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = {
                        editing = null
                        showEditor = true
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(2.dp))
                        Text("添加", fontSize = 12.sp)
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp)
        ) {
            Text(
                "GitHub / Gitee 仓库页、zip 直链或 raw 单文件，脚本会写入工作区",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 6.dp)
            )
            if (repos.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(38.dp),
                        tint = MaterialTheme.colorScheme.outlineVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("还没有添加仓库", fontSize = 13.sp)
                    Text(
                        "例：https://github.com/owner/repo",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(repos, key = { it.id }) { item ->
                        RepoRow(
                            item = item,
                            syncing = syncingId == item.id,
                            onSync = { syncOne(item) },
                            onEdit = {
                                editing = item
                                showEditor = true
                            },
                            onDelete = { deleting = item }
                        )
                    }
                }
            }
        }
    }

    if (showEditor) {
        RepoEditorDialog(
            initial = editing,
            onDismiss = { showEditor = false },
            onSave = { draft ->
                scope.launch(Dispatchers.IO) {
                    store.save(draft)
                    withContext(Dispatchers.Main) {
                        showEditor = false
                        refresh++
                    }
                }
            }
        )
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除仓库", fontSize = 15.sp) },
            text = { Text("删除「${item.name}」的拉取配置？已同步的文件不会被删除。", fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        store.delete(item.id)
                        withContext(Dispatchers.Main) {
                            deleting = null
                            refresh++
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun RepoRow(
    item: LocalRepoSub,
    syncing: Boolean,
    onSync: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(item.name, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                Text(
                    middleEllipsize(item.url, 38),
                    fontSize = 9.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    buildString {
                        append("目标：").append(item.target.ifBlank { item.name })
                        if (item.branch.isNotBlank()) append(" · ").append(item.branch)
                        append(" · ")
                        if (item.lastSyncAt <= 0) append("未同步")
                        else append("上次 ").append(formatRelativeTime(item.lastSyncAt))
                        if (item.lastResult.isNotBlank() && item.lastSyncAt > 0) {
                            append(" · ").append(item.lastResult)
                        }
                    },
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (syncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
            } else {
                IconButton(onClick = onSync, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Download,
                        contentDescription = "拉取",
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
                    DropdownMenuItem(
                        text = { Text("编辑", fontSize = 12.sp) },
                        leadingIcon = {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                        },
                        onClick = {
                            menuOpen = false
                            onEdit()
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

@Composable
private fun RepoEditorDialog(
    initial: LocalRepoSub?,
    onDismiss: () -> Unit,
    onSave: (LocalRepoSub) -> Unit
) {
    var url by remember(initial) { mutableStateOf(initial?.url ?: "") }
    var branch by remember(initial) { mutableStateOf(initial?.branch ?: "main") }
    var target by remember(initial) { mutableStateOf(initial?.target ?: "") }
    var extensions by remember(initial) { mutableStateOf(initial?.extensions ?: "js,py,sh,txt,json") }
    val valid = url.trim().length > 8

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加仓库" else "编辑仓库", fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("仓库地址", fontSize = 11.sp) },
                    placeholder = { Text("https://github.com/owner/repo", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                )
                OutlinedTextField(
                    value = branch,
                    onValueChange = { branch = it },
                    label = { Text("分支", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                )
                OutlinedTextField(
                    value = target,
                    onValueChange = { target = it },
                    label = { Text("目标目录（留空用仓库名）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                )
                OutlinedTextField(
                    value = extensions,
                    onValueChange = { extensions = it },
                    label = { Text("同步类型（逗号分隔，留空为全部）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                )
                Text(
                    "同名文件会被覆盖更新；仓库里的图片等二进制会跳过。",
                    fontSize = 9.5.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    val finalTarget = target.trim()
                    val name = LocalRepoStore.repoNameOf(url)
                    onSave(
                        LocalRepoSub(
                            id = initial?.id ?: "",
                            name = initial?.name ?: name,
                            url = url.trim(),
                            branch = branch.trim().ifBlank { "main" },
                            target = finalTarget,
                            extensions = extensions.trim()
                        )
                    )
                }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
