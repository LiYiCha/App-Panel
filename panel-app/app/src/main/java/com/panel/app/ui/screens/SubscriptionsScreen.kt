package com.panel.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.model.UnifiedSubscription
import com.panel.app.data.model.UnifiedTask
import com.panel.app.ui.components.ActionButtonSmall
import com.panel.app.ui.components.VerticalScrollbar
import com.panel.app.ui.shared.LogLineUi
import com.panel.app.ui.shared.LogPage
import com.panel.app.ui.viewmodel.MainViewModel
import com.panel.app.util.CronExpressionDescriber

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit = {},
    showCreateDialog: Boolean = false,
    onDismissCreateDialog: () -> Unit = {},
    onCreateClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val uiState by viewModel.uiState.collectAsState()

    var localShowCreateDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isBatchMode by remember { mutableStateOf(false) }
    var editingSub by remember { mutableStateOf<UnifiedSubscription?>(null) }
    var viewLogSub by remember { mutableStateOf<UnifiedSubscription?>(null) }
    var subLogContent by remember { mutableStateOf("") }
    var isLogLoading by remember { mutableStateOf(false) }
    var isLogFollowing by remember { mutableStateOf(false) }
    var deletingSub by remember { mutableStateOf<UnifiedSubscription?>(null) }
    var inspectingTasksSub by remember { mutableStateOf<UnifiedSubscription?>(null) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val tasksBySubId = remember(uiState.subscriptions, uiState.tasks) {
        uiState.subscriptions.associate { sub ->
            sub.id to findTasksForSubscription(sub, uiState.tasks)
        }
    }

    val filteredSubs = remember(searchQuery, uiState.subscriptions) {
        if (searchQuery.isBlank()) uiState.subscriptions
        else uiState.subscriptions.filter {
            it.name.contains(searchQuery, ignoreCase = true) ||
                    it.url.contains(searchQuery, ignoreCase = true) ||
                    it.schedule.contains(searchQuery, ignoreCase = true) ||
                    it.whitelist.contains(searchQuery, ignoreCase = true)
        }
    }

    val selectedSubs = remember(uiState.subscriptions) { uiState.subscriptions.filter { it.selected } }
    val allSelected = remember(filteredSubs, selectedSubs) { filteredSubs.isNotEmpty() && filteredSubs.all { it.selected } }

    // 查看订阅同步日志（复用共享全屏 LogPage：支持搜索、双指缩放字号、滑块、复制/分享/刷新）
    val activeLogSub = viewLogSub
    if (activeLogSub != null) {
        val logLines = remember(subLogContent) {
            if (subLogContent.isBlank()) emptyList()
            else subLogContent.lines().map { LogLineUi(text = it) }
        }
        LogPage(
            title = activeLogSub.name,
            subtitle = activeLogSub.url,
            lines = logLines,
            isLoading = isLogLoading,
            isFollowing = isLogFollowing,
            onToggleFollowing = { isLogFollowing = !isLogFollowing },
            emptyText = "暂无同步日志",
            onBack = { viewLogSub = null },
            onRefresh = {
                isLogLoading = true
                viewModel.getSubscriptionLog(activeLogSub.id) { log ->
                    subLogContent = log
                    isLogLoading = false
                }
            },
            onCopyAll = { lines ->
                val text = lines.joinToString("\n")
                clipboardManager.setText(AnnotatedString(text))
                Toast.makeText(context, "日志已复制到剪贴板", Toast.LENGTH_SHORT).show()
            },
            onShareAll = { lines ->
                val text = lines.joinToString("\n")
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "${activeLogSub.name} 同步日志")
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                context.startActivity(Intent.createChooser(intent, "分享同步日志"))
            }
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("仓库订阅", fontSize = 15.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
        // 1. 全宽搜索框
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("搜索任务名称、仓库地址、Cron 规则...", fontSize = 12.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            singleLine = true
        )

        // 2. 顶栏操作区：刷新、批量删除、新建/同步仓库
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = { isBatchMode = !isBatchMode },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(30.dp),
                    shape = RoundedCornerShape(8.dp),
                    colors = if (isBatchMode) ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ButtonDefaults.outlinedButtonColors()
                ) {
                    Icon(if (isBatchMode) Icons.Default.Checklist else Icons.Default.ChecklistRtl, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isBatchMode) "退出批量" else "批量", fontSize = 11.sp)
                }

                if (isBatchMode) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clickable { viewModel.selectAllSubs(!allSelected) }
                            .padding(horizontal = 4.dp)
                    ) {
                        Checkbox(
                            checked = allSelected,
                            onCheckedChange = { viewModel.selectAllSubs(it) },
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("全选 (${selectedSubs.size})", fontSize = 11.sp)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (isBatchMode && selectedSubs.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            viewModel.batchToggleSubscriptions(selectedSubs.map { it.id }, enable = true)
                            isBatchMode = false
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("启用", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.batchToggleSubscriptions(selectedSubs.map { it.id }, enable = false)
                            isBatchMode = false
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("禁用", fontSize = 11.sp)
                    }
                    Button(
                        onClick = { showBatchDeleteConfirm = true },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("删除 (${selectedSubs.size})", fontSize = 11.sp)
                    }
                } else {
                    Button(
                        onClick = {
                            localShowCreateDialog = true
                            onCreateClick()
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("新增订阅", fontSize = 11.sp)
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            PullToRefreshBox(
                isRefreshing = uiState.isLoading,
                onRefresh = { viewModel.refreshSubscriptions() },
                modifier = Modifier.fillMaxSize()
            ) {
                if (filteredSubs.isEmpty()) {
                    // PullToRefreshBox 完全依赖 nested scroll 手势，空态必须是可滚动容器，否则下拉无响应
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.CloudSync, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = if (uiState.isLoading) "正在刷新同步任务..." else "暂无同步任务",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Row(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp)
                        ) {
                            items(filteredSubs, key = { it.id }) { sub ->
                                val relatedCount = tasksBySubId[sub.id]?.size ?: 0
                                RepoSyncCard(
                                    sub = sub,
                                    relatedTaskCount = relatedCount,
                                    isBatchMode = isBatchMode,
                                    onSelect = { viewModel.toggleSubSelection(sub.id) },
                                    onRunOrStop = {
                                        if (sub.isRunning) {
                                            viewModel.stopSubscription(sub.id)
                                        } else {
                                            viewModel.runSubscription(sub.id)
                                        }
                                    },
                                    onToggleEnabled = {
                                        viewModel.toggleSubscription(sub.id, enable = sub.isDisabled)
                                    },
                                    onViewLog = {
                                        viewLogSub = sub
                                        subLogContent = ""
                                        isLogLoading = true
                                        viewModel.getSubscriptionLog(sub.id) { log ->
                                            subLogContent = log
                                            isLogLoading = false
                                        }
                                    },
                                    onViewTasks = { inspectingTasksSub = sub },
                                    onEdit = { editingSub = sub },
                                    onDelete = { deletingSub = sub }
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
        }
    }
    }

    // 新建仓库弹窗
    if (showCreateDialog || localShowCreateDialog) {
        SubscriptionDialog(
            initial = null,
            onDismiss = {
                localShowCreateDialog = false
                onDismissCreateDialog()
            },
            onConfirm = { newSub ->
                viewModel.createSubscription(newSub)
                localShowCreateDialog = false
                onDismissCreateDialog()
            }
        )
    }

    // 编辑仓库弹窗
    if (editingSub != null) {
        SubscriptionDialog(
            initial = editingSub,
            onDismiss = { editingSub = null },
            onConfirm = { updated ->
                viewModel.updateSubscription(updated)
                editingSub = null
            }
        )
    }

    // 单个删除确认弹窗
    if (deletingSub != null) {
        AlertDialog(
            onDismissRequest = { deletingSub = null },
            title = { Text("确认删除", fontSize = 15.sp) },
            text = { Text("删除同步任务 [${deletingSub?.name}]？删除后不再自动同步该仓库。", fontSize = 12.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteSubscription(deletingSub!!.id)
                        deletingSub = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingSub = null }) { Text("取消") }
            }
        )
    }

    // 关联任务分类抽屉（仅展示匹配到该订阅的任务，支持搜索、全选、二次确认删除）
    val activeInspectSub = inspectingTasksSub
    if (activeInspectSub != null) {
        val relatedTasks = tasksBySubId[activeInspectSub.id].orEmpty()
        RepoTasksSheet(
            sub = activeInspectSub,
            tasks = relatedTasks,
            onDismiss = { inspectingTasksSub = null },
            onToggleTask = { taskId, enable -> viewModel.toggleTask(taskId, enable) },
            onDeleteTasks = { ids ->
                if (ids.isNotEmpty()) {
                    viewModel.batchDeleteTasks(ids)
                }
            }
        )
    }

    // 批量删除确认弹窗
    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text("确认批量删除", fontSize = 15.sp) },
            text = { Text("删除选中的 ${selectedSubs.size} 个同步任务？该操作不可撤销。", fontSize = 12.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.batchDeleteSubscriptions(selectedSubs.map { it.id })
                        showBatchDeleteConfirm = false
                        isBatchMode = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("批量删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) { Text("取消") }
            }
        )
    }
}

/** 根据仓库 URL / 别名 / 目录名 / 目标路径 / workDir / 名称 匹配该订阅关联的任务（排除订阅自身） */
private fun findTasksForSubscription(
    sub: UnifiedSubscription,
    allTasks: List<UnifiedTask>
): List<UnifiedTask> {
    val cleanUrl = sub.url.trim().trimEnd('/').removeSuffix(".git")
    val repoSlug = cleanUrl.substringAfterLast('/').takeIf { it.length >= 2 }
    val ownerRepo = cleanUrl.substringAfter("://", "")
        .substringAfter('/', "")
        .takeIf { it.contains('/') }
    val ownerRepoUnderscore = ownerRepo?.replace('/', '_')
    val ownerRepoDash = ownerRepo?.replace('/', '-')
    val branch = sub.branch.trim().takeIf { it.isNotEmpty() }?.lowercase()
    val pathTokens = buildSet {
        sub.alias.trim().takeIf { it.length >= 2 }?.let {
            add(it.lowercase())
            if (branch != null) add("${it.lowercase()}_$branch")
        }
        sub.repoDirName?.trim()?.trim('/')?.takeIf { it.length >= 2 }?.let { add(it.lowercase()) }
        sub.targetPath?.trim()?.trim('/')?.takeIf { it.length >= 2 }?.let { add(it.lowercase()) }
        sub.sparsePath?.trim()?.trim('/')?.takeIf { it.length >= 2 }?.let { add(it.lowercase()) }
        repoSlug?.let {
            add(it.lowercase())
            if (branch != null) add("${it.lowercase()}_$branch")
        }
        ownerRepo?.let { add(it.lowercase()) }
        ownerRepoUnderscore?.let {
            add(it.lowercase())
            if (branch != null) add("${it.lowercase()}_$branch")
        }
        ownerRepoDash?.let {
            add(it.lowercase())
            if (branch != null) add("${it.lowercase()}_$branch")
        }
    }
    val tagTokens = buildSet {
        addAll(pathTokens)
        sub.name.trim().takeIf { it.length >= 2 }?.let { add(it.lowercase()) }
    }
    if (tagTokens.isEmpty()) return emptyList()

    // 青龙拉库目录默认为 {owner}_{repo}_{branch}/，因此允许 token 后紧跟 _分支名 再接路径分隔符
    val pathRegexes = pathTokens.map { token ->
        Regex("""(^|[\\/\s"'=:])${Regex.escape(token)}(_[a-z0-9._-]+)?([\\/\s"']|$)""")
    }

    return allTasks.filter { task ->
        if (task.id == sub.id || task.taskType == "repo") return@filter false
        val lowerCmd = task.command.lowercase()
        val lowerWorkDir = task.workDir.orEmpty().lowercase()
        val lowerLabels = task.labels.map { it.lowercase() }
        val matchedLabel = lowerLabels.any { label ->
            tagTokens.any { token -> label == token || label.contains(token) }
        }
        val matchedWorkDir = lowerWorkDir.isNotEmpty() && pathRegexes.any { it.containsMatchIn(lowerWorkDir) }
        val matchedCmd = lowerCmd.isNotEmpty() && pathRegexes.any { it.containsMatchIn(lowerCmd) }
        matchedLabel || matchedWorkDir || matchedCmd
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RepoTasksSheet(
    sub: UnifiedSubscription,
    tasks: List<UnifiedTask>,
    onDismiss: () -> Unit,
    onToggleTask: (String, Boolean) -> Unit,
    onDeleteTasks: (List<String>) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var deletingTask by remember { mutableStateOf<UnifiedTask?>(null) }
    var confirmBatchDelete by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    // 任务列表变化时清理失效选中项
    LaunchedEffect(tasks) {
        val validIds = tasks.map { it.id }.toSet()
        selectedIds = selectedIds.intersect(validIds)
    }

    val filtered = remember(tasks, query) {
        if (query.isBlank()) tasks
        else {
            val q = query.trim()
            tasks.filter {
                it.name.contains(q, ignoreCase = true) ||
                    it.command.contains(q, ignoreCase = true) ||
                    it.workDir.orEmpty().contains(q, ignoreCase = true)
            }
        }
    }
    val allSelected = filtered.isNotEmpty() && filtered.all { it.id in selectedIds }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.82f)
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "关联任务 (${tasks.size})",
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = sub.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (filtered.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = {
                            if (selectedIds.isEmpty()) {
                                selectedIds = filtered.map { it.id }.toSet()
                            }
                            confirmBatchDelete = true
                        },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (selectedIds.isNotEmpty()) "删除所选 (${selectedIds.size})" else "一键全删 (${filtered.size})",
                            fontSize = 12.sp,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                }
            }

            if (tasks.isNotEmpty()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("筛选任务名称或命令...", fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            selectedIds = if (allSelected) {
                                selectedIds - filtered.map { it.id }.toSet()
                            } else {
                                selectedIds + filtered.map { it.id }.toSet()
                            }
                        }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(
                        checked = allSelected,
                        onCheckedChange = { checked ->
                            selectedIds = if (checked) {
                                selectedIds + filtered.map { it.id }.toSet()
                            } else {
                                selectedIds - filtered.map { it.id }.toSet()
                            }
                        },
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "全选当前列表 (${selectedIds.size}/${filtered.size})",
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            Icons.Default.TaskAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = if (query.isNotBlank()) "没有匹配的关联任务" else "暂无匹配到此订阅的任务",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        items(filtered, key = { it.id }) { task ->
                            val isSelected = task.id in selectedIds
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            selectedIds = if (isSelected) selectedIds - task.id else selectedIds + task.id
                                        }
                                        .padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = { checked ->
                                            selectedIds = if (checked) selectedIds + task.id else selectedIds - task.id
                                        },
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = task.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (task.isDisabled) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                            else MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = task.command,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = { onToggleTask(task.id, task.isDisabled) },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            if (task.isDisabled) Icons.Default.CheckCircleOutline else Icons.Default.Block,
                                            contentDescription = if (task.isDisabled) "启用" else "禁用",
                                            tint = if (task.isDisabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { deletingTask = task },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = "删除",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            }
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
    }

    val singleTarget = deletingTask
    if (singleTarget != null) {
        AlertDialog(
            onDismissRequest = { deletingTask = null },
            title = { Text("确认删除任务", fontSize = 16.sp) },
            text = {
                Text(
                    "确定删除任务 [${singleTarget.name}]？该操作不可撤销。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteTasks(listOf(singleTarget.id))
                        deletingTask = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingTask = null }) { Text("取消") }
            }
        )
    }

    if (confirmBatchDelete) {
        val targetIds = if (selectedIds.isNotEmpty()) selectedIds.toList() else filtered.map { it.id }
        AlertDialog(
            onDismissRequest = { confirmBatchDelete = false },
            title = { Text("确认批量删除任务", fontSize = 16.sp) },
            text = {
                Text(
                    "将删除与 [${sub.name}] 关联的 ${targetIds.size} 个任务，操作不可撤销。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteTasks(targetIds)
                        selectedIds = emptySet()
                        confirmBatchDelete = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("确认删除 (${targetIds.size})")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmBatchDelete = false }) { Text("取消") }
            }
        )
    }
}

@Composable
fun RepoSyncCard(
    sub: UnifiedSubscription,
    relatedTaskCount: Int = 0,
    isBatchMode: Boolean,
    onSelect: () -> Unit,
    onRunOrStop: () -> Unit,
    onToggleEnabled: () -> Unit,
    onViewLog: () -> Unit,
    onViewTasks: () -> Unit = {},
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && isBatchMode) 0.98f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 900f),
        label = "repoCardScale"
    )

    val isRunning = sub.isRunning
    val isDisabled = sub.isDisabled
    val statusColor = when {
        isRunning -> MaterialTheme.colorScheme.secondary
        isDisabled -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }
    val statusContainer = when {
        isRunning -> MaterialTheme.colorScheme.secondaryContainer
        isDisabled -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val statusContent = when {
        isRunning -> MaterialTheme.colorScheme.onSecondaryContainer
        isDisabled -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val cronDesc = remember(sub.schedule) { CronExpressionDescriber.describe(sub.schedule) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(
                enabled = isBatchMode,
                interactionSource = interactionSource,
                indication = null
            ) { onSelect() },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = when {
            sub.selected && isBatchMode -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
            isRunning -> BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f))
            else -> null
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. 头部：状态点/复选框 + 仓库名称 + 状态胶囊
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isBatchMode) {
                    Checkbox(
                        checked = sub.selected,
                        onCheckedChange = { onSelect() },
                        modifier = Modifier.size(22.dp)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(statusColor, CircleShape)
                    )
                }

                Text(
                    text = sub.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDisabled) 0.58f else 1f),
                    modifier = Modifier.weight(1f)
                )

                Surface(
                    color = statusContainer,
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = when {
                            isRunning -> "同步中"
                            isDisabled -> "已禁用"
                            else -> "就绪"
                        },
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusContent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.5.dp)
                    )
                }
            }

            // 2. 仓库地址（无嵌套卡片，仅清爽等宽行 + 点击复制）+ 分支标签
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        clipboardManager.setText(AnnotatedString(sub.url))
                        Toast.makeText(context, "仓库地址已复制", Toast.LENGTH_SHORT).show()
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    Icons.Default.ForkRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = sub.url,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isDisabled) 0.6f else 0.92f),
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = sub.branch.ifBlank { "main" },
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .widthIn(max = 72.dp)
                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                    )
                }
            }

            // 3. 调度时间 & 关键元数据
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Icon(
                        Icons.Default.Schedule,
                        contentDescription = null,
                        tint = if (isDisabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = sub.schedule,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        color = if (isDisabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                    )
                    if (cronDesc.isNotBlank()) {
                        Text(
                            text = "· $cronDesc",
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
                if (!sub.lastRunTime.isNullOrBlank() && sub.lastRunTime != "--") {
                    Text(
                        text = sub.lastRunTime,
                        fontSize = 10.sp,
                        maxLines = 1,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }

            // 4. 属性标签与「关联任务」入口（横向滚动，永不撑破布局）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = if (relatedTaskCount > 0) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.clickable { onViewTasks() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            Icons.Default.FolderCopy,
                            contentDescription = null,
                            tint = if (relatedTaskCount > 0) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(11.dp)
                        )
                        Text(
                            text = "关联任务 $relatedTaskCount",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            color = if (relatedTaskCount > 0) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (sub.autoAddCron || sub.commentToTask) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "自动创建任务",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp)
                        )
                    }
                }
                if (sub.whitelist.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "白: ${sub.whitelist}",
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .widthIn(max = 120.dp)
                                .padding(horizontal = 6.dp, vertical = 2.5.dp)
                        )
                    }
                }
                if (sub.blacklist.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "黑: ${sub.blacklist}",
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .widthIn(max = 120.dp)
                                .padding(horizontal = 6.dp, vertical = 2.5.dp)
                        )
                    }
                }
                sub.languages.forEach { lang ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = lang,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp)
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            // 5. 底部均匀操作栏（五项等宽热区，触控清晰不误点）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ActionButtonSmall(
                    icon = if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                    label = if (isRunning) "停止" else "同步",
                    tint = if (isRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                    onClick = onRunOrStop
                )
                ActionButtonSmall(
                    icon = if (isDisabled) Icons.Default.CheckCircleOutline else Icons.Default.Block,
                    label = if (isDisabled) "启用" else "禁用",
                    tint = if (isDisabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onToggleEnabled
                )
                ActionButtonSmall(
                    icon = Icons.AutoMirrored.Filled.Notes,
                    label = "日志",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onViewLog
                )
                ActionButtonSmall(
                    icon = Icons.Default.Edit,
                    label = "编辑",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onEdit
                )
                ActionButtonSmall(
                    icon = Icons.Default.DeleteOutline,
                    label = "删除",
                    tint = MaterialTheme.colorScheme.error,
                    onClick = onDelete
                )
            }
        }
    }
}

@Composable
fun SubscriptionDialog(
    initial: UnifiedSubscription?,
    onDismiss: () -> Unit,
    onConfirm: (UnifiedSubscription) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var url by remember { mutableStateOf(initial?.url ?: "") }
    var branch by remember { mutableStateOf(initial?.branch ?: "main") }
    var schedule by remember { mutableStateOf(initial?.schedule ?: "0 0 * * *") }
    var whitelist by remember { mutableStateOf(initial?.whitelist ?: "") }
    var blacklist by remember { mutableStateOf(initial?.blacklist ?: "") }
    var extensions by remember { mutableStateOf(initial?.extensions ?: "") }
    var alias by remember { mutableStateOf(initial?.alias ?: "") }
    var targetPath by remember { mutableStateOf(initial?.targetPath ?: "") }
    var type by remember { mutableStateOf(initial?.type ?: "public-repo") }

    // 白虎面板高级配置字段
    var showAdvanced by remember { mutableStateOf(
        initial?.proxy?.isNotEmpty() == true ||
        initial?.proxyUrl?.isNotEmpty() == true ||
        initial?.authToken?.isNotEmpty() == true ||
        initial?.sparsePath?.isNotEmpty() == true ||
        initial?.singleFile == true ||
        initial?.repoDirName?.isNotEmpty() == true ||
        initial?.dependences?.isNotEmpty() == true
    ) }
    var proxy by remember { mutableStateOf(initial?.proxy ?: "none") }
    var proxyUrl by remember { mutableStateOf(initial?.proxyUrl ?: "") }
    var authToken by remember { mutableStateOf(initial?.authToken ?: "") }
    var sparsePath by remember { mutableStateOf(initial?.sparsePath ?: "") }
    var singleFile by remember { mutableStateOf(initial?.singleFile ?: false) }
    var repoDirName by remember { mutableStateOf(initial?.repoDirName ?: "") }
    var dependences by remember { mutableStateOf(initial?.dependences ?: "") }

    val cronDesc = remember(schedule) {
        CronExpressionDescriber.describe(schedule)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "同步/新建 Git 仓库" else "编辑仓库同步配置", fontSize = 16.sp) },
        text = {
            ScrollableColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // 类型选择
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("public-repo" to "公开仓库", "private-repo" to "私有仓库", "file" to "单文件")
                        .forEach { (val_, label) ->
                            FilterChip(
                                selected = type == val_,
                                onClick = { type = val_ },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                }

                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        val trimmed = it.trim().trimEnd('/')
                        if (name.isEmpty() && trimmed.contains("/")) {
                            name = trimmed.substringAfterLast("/").removeSuffix(".git")
                        }
                    },
                    label = { Text("仓库地址 (Git URL)") },
                    placeholder = { Text("https://github.com/owner/repo.git") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("同步名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = branch,
                        onValueChange = { branch = it },
                        label = { Text("分支 (Branch)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = schedule,
                        onValueChange = { schedule = it },
                        label = { Text("同步周期 (Cron)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (cronDesc.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(cronDesc, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("唯一别名 (Alias，选填)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = whitelist,
                    onValueChange = { whitelist = it },
                    label = { Text("白名单关键词 (选填)") },
                    placeholder = { Text("多个用 | 分隔，留空不限制") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = blacklist,
                    onValueChange = { blacklist = it },
                    label = { Text("黑名单关键词 (选填)") },
                    placeholder = { Text("多个用 | 分隔，例如 test|backup") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = extensions,
                    onValueChange = { extensions = it },
                    label = { Text("脚本后缀 (选填，空格分隔)") },
                    placeholder = { Text("例如 js py sh") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = targetPath,
                    onValueChange = { targetPath = it },
                    label = { Text("目标路径 (选填)") },
                    placeholder = { Text("留空使用默认目录") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // 高级同步与代理配置折叠项
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("高级配置", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                    Icon(
                        if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (showAdvanced) {
                    // 代理配置
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("none" to "无代理", "http" to "HTTP代理", "socks5" to "Socks5").forEach { (val_, label) ->
                            FilterChip(
                                selected = proxy == val_,
                                onClick = { proxy = val_ },
                                label = { Text(label, fontSize = 10.sp) }
                            )
                        }
                    }

                    if (proxy != "none") {
                        OutlinedTextField(
                            value = proxyUrl,
                            onValueChange = { proxyUrl = it },
                            label = { Text("代理地址 (proxy_url)") },
                            placeholder = { Text("http://127.0.0.1:7890") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    OutlinedTextField(
                        value = authToken,
                        onValueChange = { authToken = it },
                        label = { Text("鉴权 Token / 密码 (auth_token)") },
                        placeholder = { Text("私有仓库访问令牌 (选填)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = sparsePath,
                        onValueChange = { sparsePath = it },
                        label = { Text("部分检出路径 (sparse_path)") },
                        placeholder = { Text("指定只拉取的子目录 (选填)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = repoDirName,
                        onValueChange = { repoDirName = it },
                        label = { Text("本地存放目录名 (repo_dir_name)") },
                        placeholder = { Text("自定义本地目录名称 (选填)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = dependences,
                        onValueChange = { dependences = it },
                        label = { Text("依赖文件/包清单 (dependences)") },
                        placeholder = { Text("例如 requirements.txt 或 package.json") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = singleFile, onCheckedChange = { singleFile = it })
                        Spacer(Modifier.width(4.dp))
                        Text("单文件下载模式 (single_file)", fontSize = 11.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isNotBlank() && url.isNotBlank()) {
                        val sub = UnifiedSubscription(
                            id = initial?.id ?: "",
                            name = name.trim(),
                            type = type,
                            url = url.trim(),
                            branch = branch.trim().ifEmpty { "main" },
                            schedule = schedule.trim().ifEmpty { "0 0 * * *" },
                            whitelist = whitelist.trim(),
                            blacklist = blacklist.trim(),
                            dependences = dependences.trim(),
                            extensions = extensions.trim(),
                            alias = alias.trim(),
                            targetPath = if (targetPath.isBlank()) null else targetPath.trim(),
                            autoAddCron = false,
                            autoDelCron = false,
                            isDisabled = initial?.isDisabled ?: false,
                            proxy = if (proxy == "none" && proxyUrl.isBlank()) null else proxy,
                            proxyUrl = if (proxyUrl.isBlank()) null else proxyUrl.trim(),
                            authToken = if (authToken.isBlank()) null else authToken.trim(),
                            sparsePath = if (sparsePath.isBlank()) null else sparsePath.trim(),
                            singleFile = singleFile,
                            repoDirName = if (repoDirName.isBlank()) null else repoDirName.trim(),
                            commentToTask = false
                        )
                        onConfirm(sub)
                    }
                },
                enabled = name.isNotBlank() && url.isNotBlank()
            ) {
                Text(if (initial == null) "开始同步" else "保存修改")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun ScrollableColumn(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .wrapContentHeight(),
        verticalArrangement = verticalArrangement,
        content = content
    )
}
