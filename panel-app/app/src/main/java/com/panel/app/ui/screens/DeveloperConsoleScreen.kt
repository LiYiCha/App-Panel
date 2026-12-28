package com.panel.app.ui.screens

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.panel.app.data.logger.AppLogger
import com.panel.app.data.logger.DebugCategory
import com.panel.app.data.logger.DebugEvent
import com.panel.app.data.logger.DebugFormat
import com.panel.app.data.logger.DebugLevel
import com.panel.app.data.logger.DebugSettings
import com.panel.app.data.logger.LogStorage
import com.panel.app.ui.components.VerticalScrollbar
import com.panel.app.ui.viewmodel.MainViewModel
import com.panel.app.util.FolderLauncher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 调试控制台。
 *
 * 一级以「操作链路」为单位展示：一次用户操作（[DebugEvent.traceId]）触发的
 * 应用事件、网络请求、异常聚合为一张卡片；没有网络请求的操作明确标注
 * 「无网络请求」，找不到来源操作的请求标注「未关联操作」。
 * 脚本 print/console.log 属于任务日志，不在本控制台。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperConsoleScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsState()

    BackHandler { onBack() }

    val allEvents = AppLogger.events
    val revision = AppLogger.revision.intValue
    var selectedFilter by remember { mutableStateOf("ALL") }
    var networkFilter by remember { mutableStateOf("ALL") }
    var searchQuery by remember { mutableStateOf("") }
    var detailEvent by remember { mutableStateOf<DebugEvent?>(null) }
    var expandedKeys by remember { mutableStateOf(setOf<String>()) }
    var showSettings by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var exportResult by remember { mutableStateOf<ExportResult?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }
    // 开关状态没有 Compose 可观察性，改动后自增此值触发重组
    var settingsVersion by remember { mutableStateOf(0) }

    var viewMode by remember { mutableStateOf(DebugSettings.viewMode) }
    var showStatsSheet by remember { mutableStateOf(false) }
    var pendingDeletion by remember { mutableStateOf<List<DebugEvent>?>(null) }
    var dontAskAgain by remember { mutableStateOf(false) }
    var fullContent by remember { mutableStateOf<FullContent?>(null) }
    val listState = rememberLazyListState()

    val slowMs = DebugSettings.slowThresholdMs
    val categoryCounts = remember(allEvents.size, revision) {
        mapOf(
            "ALL" to allEvents.size,
            "NETWORK" to allEvents.count { it.category == DebugCategory.NETWORK },
            "APP" to allEvents.count { it.category == DebugCategory.APP_EVENT },
            "ERROR" to allEvents.count { it.isError }
        )
    }
    val groups = remember(allEvents.size, revision, selectedFilter, networkFilter, searchQuery, slowMs, settingsVersion) {
        buildOperationGroups(
            filterEvents(allEvents, selectedFilter, networkFilter, searchQuery, slowMs),
            slowMs
        )
    }
    val timelineEvents = remember(allEvents.size, revision, selectedFilter, networkFilter, searchQuery, slowMs) {
        filterEvents(allEvents, selectedFilter, networkFilter, searchQuery, slowMs)
            .sortedByDescending { it.timeMs }
    }
    val sessionStats = remember(allEvents.size, revision, slowMs) {
        val currentSession = allEvents.filter { it.sessionId == AppLogger.sessionId }
        val networks = currentSession.filter { it.category == DebugCategory.NETWORK }
        SessionStats(
            minutes = ((System.currentTimeMillis() - AppLogger.sessionStartMs) / 60000L).coerceAtLeast(0L),
            events = currentSession.size,
            requests = networks.size,
            errors = currentSession.count { it.isError },
            slow = networks.count { (it.durationMs ?: 0L) >= slowMs }
        )
    }

    fun copyText(text: String?, label: String) {
        if (text.isNullOrBlank()) return
        clipboardManager.setText(AnnotatedString(text))
        Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
    }

    fun performDelete(events: List<DebugEvent>) {
        if (events.isEmpty()) return
        AppLogger.removeEvents(events.map { it.id }.toSet())
        scope.launch(Dispatchers.IO) { LogStorage.deleteEvents(events) }
        Toast.makeText(context, "已删除 ${events.size} 条日志", Toast.LENGTH_SHORT).show()
    }

    fun requestDelete(events: List<DebugEvent>) {
        if (events.isEmpty()) return
        if (DebugSettings.confirmDeleteEnabled) {
            dontAskAgain = false
            pendingDeletion = events
        } else {
            performDelete(events)
        }
    }

    fun startExport(json: Boolean) {
        showExportSheet = false
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val events = runCatching { LogStorage.readAllEvents() }.getOrDefault(emptyList())
                if (events.isEmpty()) {
                    null
                } else {
                    val content = if (json) LogStorage.exportAsJson(events) else LogStorage.exportAsText(events)
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    ExportResult(
                        fileName = "panel-debug-$stamp.${if (json) "json" else "txt"}",
                        content = content,
                        eventCount = events.size
                    )
                }
            }
            if (result == null) {
                Toast.makeText(context, "磁盘上没有可导出的日志", Toast.LENGTH_SHORT).show()
            } else {
                exportResult = result
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("调试控制台", fontSize = 16.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    LabeledIconAction(Icons.Default.IosShare, "导出") { showExportSheet = true }
                    LabeledIconAction(Icons.Default.DeleteSweep, "清空") { showClearConfirm = true }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // 状态行：总开关 + 记录设置 + 日志目录
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (uiState.isDevMode) "● 记录中" else "○ 已暂停",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (uiState.isDevMode) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                // 会话统计紧挨状态文字：可点击的“xx 条”，详情走抽屉
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier
                        .padding(start = 5.dp)
                        .clickable { showStatsSheet = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Text(
                            "${sessionStats.events} 条",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Icon(
                            Icons.Default.ChevronRight,
                            contentDescription = "查看会话统计",
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Switch(
                    checked = uiState.isDevMode,
                    onCheckedChange = { viewModel.toggleDevMode(it) },
                    modifier = Modifier.scale(0.65f)
                )
                LabeledIconAction(Icons.Default.Tune, "记录设置") { showSettings = true }
                LabeledIconAction(Icons.Default.FolderOpen, "目录") {
                    FolderLauncher.open(context, LogStorage.logDirPath())
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("搜索 操作 / URL / 页面 / 错误", fontSize = 11.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(20.dp)) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
            )

            // 视图切换：默认时间线（每条请求独立），可切操作链路
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = viewMode == DebugSettings.VIEW_TIMELINE,
                    onClick = {
                        viewMode = DebugSettings.VIEW_TIMELINE
                        DebugSettings.setViewMode(viewMode)
                    },
                    label = { Text("时间线", fontSize = 10.sp) },
                    modifier = Modifier.height(26.dp)
                )
                FilterChip(
                    selected = viewMode == DebugSettings.VIEW_CHAIN,
                    onClick = {
                        viewMode = DebugSettings.VIEW_CHAIN
                        DebugSettings.setViewMode(viewMode)
                    },
                    label = { Text("操作链路", fontSize = 10.sp) },
                    modifier = Modifier.height(26.dp)
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = {
                        val text = if (viewMode == DebugSettings.VIEW_TIMELINE) {
                            timelineEvents.joinToString("\n\n") { it.toClipboardText() }
                        } else {
                            groups.joinToString("\n\n") { group ->
                                group.events.joinToString("\n") { it.toClipboardText() }
                            }
                        }
                        copyText(text, "已复制当前筛选的 ${timelineEvents.size} 条日志")
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    modifier = Modifier.height(26.dp)
                ) { Text("复制", fontSize = 10.sp) }
            }

            // 一级分类
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                listOf(
                    "ALL" to "全部(${categoryCounts["ALL"]})",
                    "NETWORK" to "网络(${categoryCounts["NETWORK"]})",
                    "APP" to "应用事件(${categoryCounts["APP"]})",
                    "ERROR" to "异常(${categoryCounts["ERROR"]})"
                ).forEach { (key, label) ->
                    FilterChip(
                        selected = selectedFilter == key,
                        onClick = {
                            selectedFilter = key
                            if (key != "NETWORK") networkFilter = "ALL"
                        },
                        label = { Text(label, fontSize = 10.sp) },
                        modifier = Modifier.height(26.dp)
                    )
                }
            }

            // 网络子筛选
            if (selectedFilter == "NETWORK") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    listOf(
                        "ALL" to "全部网络",
                        "OK" to "成功",
                        "FAIL" to "失败",
                        "SLOW" to "慢请求"
                    ).forEach { (key, label) ->
                        FilterChip(
                            selected = networkFilter == key,
                            onClick = { networkFilter = key },
                            label = { Text(label, fontSize = 10.sp) },
                            modifier = Modifier.height(26.dp)
                        )
                    }
                }
            }

            val listIsEmpty = if (viewMode == DebugSettings.VIEW_TIMELINE) {
                timelineEvents.isEmpty()
            } else {
                groups.isEmpty()
            }
            if (listIsEmpty) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = when {
                            !uiState.isDevMode -> "调试记录已暂停，开启后开始记录"
                            searchQuery.isNotEmpty() -> "未匹配到事件"
                            else -> "暂无事件"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Row(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(end = 4.dp, bottom = 16.dp)
                    ) {
                        if (viewMode == DebugSettings.VIEW_TIMELINE) {
                            items(timelineEvents, key = { it.id }) { event ->
                                SwipeToDelete(onDelete = { requestDelete(listOf(event)) }) {
                                    TimelineEventRow(
                                        event = event,
                                        slowMs = slowMs,
                                        onClick = { detailEvent = event }
                                    )
                                }
                            }
                        } else {
                            item(key = "chain_hint") {
                                Text(
                                    "同一操作触发的页面事件与请求会聚合展示；切到时间线可逐条查看。",
                                    fontSize = 9.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 2.dp, bottom = 2.dp)
                                )
                            }
                            items(groups, key = { it.key }) { group ->
                                val expanded = group.key in expandedKeys
                                SwipeToDelete(onDelete = { requestDelete(group.events) }) {
                                    OperationGroupCard(
                                        group = group,
                                        expanded = expanded,
                                        slowMs = slowMs,
                                        onToggleExpand = {
                                            expandedKeys = if (expanded) expandedKeys - group.key
                                            else expandedKeys + group.key
                                        },
                                        onOpenEvent = { detailEvent = it }
                                    )
                                }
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

    // ---------------------------------------------------------- 记录设置
    if (showSettings) {
        settingsVersion // 建立读取依赖，保证开关变化后重组
        ModalBottomSheet(onDismissRequest = { showSettings = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("记录设置", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "各开关独立生效；关闭后停止新增对应记录，已有记录仍可查看。崩溃始终记录。",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                SettingSwitchRow(
                    title = "调试记录总开关",
                    subtitle = "关闭后停止新增所有事件（崩溃除外）",
                    checked = uiState.isDevMode,
                    onCheckedChange = { viewModel.toggleDevMode(it) }
                )
                SettingSwitchRow(
                    title = "网络记录",
                    subtitle = "HTTP 请求/响应：方法、URL、状态码、耗时",
                    checked = DebugSettings.networkEnabled,
                    onCheckedChange = {
                        DebugSettings.setNetworkEnabled(it)
                        settingsVersion++
                    }
                )
                SettingSwitchRow(
                    title = "请求体/响应体",
                    subtitle = "关闭后只记方法与状态码，降低开销",
                    checked = DebugSettings.bodiesEnabled,
                    enabled = DebugSettings.networkEnabled,
                    onCheckedChange = {
                        DebugSettings.setBodiesEnabled(it)
                        settingsVersion++
                    }
                )
                SettingSwitchRow(
                    title = "应用事件",
                    subtitle = "页面进入、按钮操作、配置变更、导入导出",
                    checked = DebugSettings.appEventsEnabled,
                    onCheckedChange = {
                        DebugSettings.setAppEventsEnabled(it)
                        settingsVersion++
                    }
                )
                SettingSwitchRow(
                    title = "异常",
                    subtitle = "业务异常与运行错误（堆栈完整保存）",
                    checked = DebugSettings.errorsEnabled,
                    onCheckedChange = {
                        DebugSettings.setErrorsEnabled(it)
                        settingsVersion++
                    }
                )
                SettingSwitchRow(
                    title = "删除日志前二次确认",
                    subtitle = "关闭后右滑可直接删除；删除会同时清理磁盘日志",
                    checked = DebugSettings.confirmDeleteEnabled,
                    onCheckedChange = {
                        DebugSettings.setConfirmDeleteEnabled(it)
                        settingsVersion++
                    }
                )
                Spacer(Modifier.height(6.dp))
                ChoiceRow(
                    title = "慢请求阈值",
                    options = listOf(500L to "500ms", 1000L to "1s", 2000L to "2s", 5000L to "5s"),
                    selected = DebugSettings.slowThresholdMs,
                    onSelect = {
                        DebugSettings.setSlowThresholdMs(it)
                        settingsVersion++
                    }
                )
                ChoiceRow(
                    title = "内存事件上限",
                    options = listOf(500 to "500", 1000 to "1000", 2000 to "2000", 5000 to "5000"),
                    selected = DebugSettings.memoryLimit,
                    onSelect = {
                        DebugSettings.setMemoryLimit(it)
                        settingsVersion++
                    }
                )
                ChoiceRow(
                    title = "日志保留",
                    options = listOf(
                        7 to "7天",
                        30 to "30天",
                        90 to "90天",
                        LogStorage.KEEP_FOREVER to "永久"
                    ),
                    selected = LogStorage.retentionDays(),
                    onSelect = { LogStorage.setRetentionDays(it) }
                )
            }
        }
    }

    // ---------------------------------------------------------- 导出
    if (showExportSheet) {
        ModalBottomSheet(onDismissRequest = { showExportSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("导出完整日志", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "从磁盘按天日志完整读取，包含所有会话、完整请求/响应体与异常堆栈（不受内存截断影响）。",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ExportOptionRow(
                    icon = Icons.Default.Description,
                    title = "文本格式 (.txt)",
                    subtitle = "按事件逐条展开，便于直接阅读"
                ) { startExport(json = false) }
                ExportOptionRow(
                    icon = Icons.Default.DataObject,
                    title = "JSON 格式 (.json)",
                    subtitle = "完整事件结构，便于脚本分析"
                ) { startExport(json = true) }
            }
        }
    }

    exportResult?.let { result ->
        AlertDialog(
            onDismissRequest = { exportResult = null },
            title = { Text("导出完成", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("共 ${result.eventCount} 条事件，${result.content.length} 字符", fontSize = 12.sp)
                    Text(
                        result.fileName,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "复制到剪贴板适合小日志；大日志建议下载。",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        scope.launch {
                            val saved = withContext(Dispatchers.IO) {
                                saveToDownloads(context, result.fileName, result.content)
                            }
                            Toast.makeText(
                                context,
                                if (saved != null) "已下载：$saved" else "下载失败",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }) { Text("下载", fontSize = 12.sp) }
                    TextButton(onClick = {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                shareExport(context, result.fileName, result.content)
                            }
                            if (!ok) Toast.makeText(context, "分享失败", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("分享", fontSize = 12.sp) }
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        copyText(result.content, "完整日志已复制（${result.eventCount} 条）")
                    }) { Text("复制", fontSize = 12.sp) }
                    TextButton(onClick = { exportResult = null }) { Text("关闭", fontSize = 12.sp) }
                }
            }
        )
    }

    // ---------------------------------------------------------- 清空
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清除全部日志", fontSize = 15.sp) },
            text = { Text("将删除所有按天归档的日志文件并清空当前记录，删除后无法恢复。", fontSize = 12.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        LogStorage.clearAll()
                        AppLogger.clear()
                        showClearConfirm = false
                        Toast.makeText(context, "全部日志已清除", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("全部清除", fontSize = 12.sp) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("取消", fontSize = 12.sp) }
            }
        )
    }

    // ---------------------------------------------------------- 会话统计抽屉
    if (showStatsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showStatsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text("本次会话统计", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                StatLine("会话时长", "${sessionStats.minutes} 分钟")
                StatLine("事件总数", "${sessionStats.events} 条")
                StatLine("网络请求", "${sessionStats.requests} 次")
                StatLine("错误", "${sessionStats.errors} 个")
                StatLine("慢请求", "${sessionStats.slow} 个（>${slowMs}ms）")
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
                Text(
                    "当前记录设置",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                StatLine("网络记录", if (DebugSettings.networkEnabled) "开启" else "关闭")
                StatLine("请求/响应体", if (DebugSettings.bodiesEnabled) "记录" else "不记录")
                StatLine("应用事件", if (DebugSettings.appEventsEnabled) "开启" else "关闭")
                StatLine("异常", if (DebugSettings.errorsEnabled) "开启" else "关闭")
                StatLine("删除二次确认", if (DebugSettings.confirmDeleteEnabled) "开启" else "关闭")
                StatLine("内存上限", "${DebugSettings.memoryLimit} 条")
                StatLine(
                    "日志保留",
                    if (LogStorage.retentionDays() == LogStorage.KEEP_FOREVER) "永久"
                    else "${LogStorage.retentionDays()} 天"
                )
            }
        }
    }

    // ---------------------------------------------------------- 删除日志确认
    pendingDeletion?.let { events ->
        AlertDialog(
            onDismissRequest = { pendingDeletion = null },
            title = { Text("删除日志", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (events.size == 1) "确定删除这条日志？"
                        else "该操作链路包含 ${events.size} 条日志，确定全部删除？",
                        fontSize = 12.sp
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { dontAskAgain = !dontAskAgain }
                    ) {
                        Checkbox(checked = dontAskAgain, onCheckedChange = { dontAskAgain = it })
                        Text("不再询问", fontSize = 12.sp)
                    }
                    Text(
                        "日志会同时从内存与磁盘中删除，重启后不会恢复。",
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (dontAskAgain) {
                        DebugSettings.setConfirmDeleteEnabled(false)
                        settingsVersion++
                    }
                    pendingDeletion = null
                    performDelete(events)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletion = null }) { Text("取消", fontSize = 12.sp) }
            }
        )
    }

    fullContent?.let { content ->
        FullContentDialog(
            content = content,
            onDismiss = { fullContent = null },
            onCopy = { copyText(it, "完整内容已复制") }
        )
    }

    // ---------------------------------------------------------- 事件详情
    detailEvent?.let { event ->
        EventDetailSheet(
            event = event,
            slowMs = slowMs,
            onDismiss = { detailEvent = null },
            onCopy = { text, label -> copyText(text, label) },
            onOpenFull = { title, body -> fullContent = FullContent(title, body) }
        )
    }
}

// ---------------------------------------------------------------- 数据

private data class SessionStats(
    val minutes: Long,
    val events: Int,
    val requests: Int,
    val errors: Int,
    val slow: Int
)

private data class FullContent(
    val title: String,
    val body: String
)

private data class ExportResult(
    val fileName: String,
    val content: String,
    val eventCount: Int
)

private data class OperationGroup(
    val key: String,
    val traceId: String?,
    val title: String,
    val timeMs: Long,
    val events: List<DebugEvent>,
    val hasNetwork: Boolean,
    val errorCount: Int
)

private fun filterEvents(
    events: List<DebugEvent>,
    filter: String,
    networkFilter: String,
    query: String,
    slowMs: Long
): List<DebugEvent> {
    val q = query.trim()
    return events.filter { e ->
        val matchCategory = when (filter) {
            "NETWORK" -> e.category == DebugCategory.NETWORK
            "APP" -> e.category == DebugCategory.APP_EVENT
            "ERROR" -> e.isError
            else -> true
        }
        val matchNetwork = if (filter == "NETWORK") {
            when (networkFilter) {
                "OK" -> e.category == DebugCategory.NETWORK && !e.isError
                "FAIL" -> e.category == DebugCategory.NETWORK && e.isError
                "SLOW" -> e.category == DebugCategory.NETWORK && (e.durationMs ?: 0L) >= slowMs
                else -> true
            }
        } else true
        val matchSearch = q.isEmpty() ||
            e.action?.contains(q, ignoreCase = true) == true ||
            e.screen?.contains(q, ignoreCase = true) == true ||
            e.tag.contains(q, ignoreCase = true) ||
            e.message.contains(q, ignoreCase = true) ||
            e.url?.contains(q, ignoreCase = true) == true ||
            e.error?.contains(q, ignoreCase = true) == true ||
            e.meta.any { (k, v) -> k.contains(q, true) || v.contains(q, true) }
        matchCategory && matchNetwork && matchSearch
    }
}

private fun buildOperationGroups(events: List<DebugEvent>, slowMs: Long): List<OperationGroup> {
    val grouped = LinkedHashMap<String, MutableList<DebugEvent>>()
    for (e in events.sortedBy { it.timeMs }) {
        // 没有链路的事件统一归入「未关联操作」，请求逐条展示
        val key = e.traceId ?: UNLINKED_KEY
        grouped.getOrPut(key) { mutableListOf() }.add(e)
    }
    return grouped.map { (key, list) ->
        val traceId = list.first().traceId
        val firstNetwork = list.firstOrNull { it.category == DebugCategory.NETWORK }
        val title = list.firstNotNullOfOrNull { it.action }
            ?: when {
                key == UNLINKED_KEY -> "未关联操作"
                firstNetwork != null -> "网络请求链路"
                else -> "应用事件"
            }
        OperationGroup(
            key = key,
            traceId = traceId,
            title = title,
            timeMs = list.last().timeMs,
            events = list,
            hasNetwork = firstNetwork != null,
            errorCount = list.count { it.isError }
        )
    }.sortedByDescending { it.timeMs }
}

private const val UNLINKED_KEY = "__unlinked__"

// ---------------------------------------------------------------- 列表卡片

@Composable
private fun OperationGroupCard(
    group: OperationGroup,
    expanded: Boolean,
    slowMs: Long,
    onToggleExpand: () -> Unit,
    onOpenEvent: (DebugEvent) -> Unit
) {
    val hasError = group.errorCount > 0
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (hasError) MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier
                    .clickable { onToggleExpand() }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = DebugFormat.time(group.timeMs),
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = group.title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (group.traceId == null) {
                    Badge(containerColor = MaterialTheme.colorScheme.errorContainer) {
                        Text("未关联操作", fontSize = 8.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
                if (group.errorCount > 0) {
                    Badge(containerColor = MaterialTheme.colorScheme.errorContainer) {
                        Text("${group.errorCount} 错误", fontSize = 8.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = group.subtitleLine(slowMs),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
                val shown = group.events.take(MAX_EXPANDED_EVENTS)
                shown.forEach { event ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenEvent(event) }
                            .padding(vertical = 3.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = event.category.icon(),
                            contentDescription = null,
                            tint = event.category.color(),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = DebugFormat.time(event.timeMs),
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = event.summaryLine(),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (event.isError) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (event.repeatCount > 1) {
                            Text("×${event.repeatCount}", fontSize = 9.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (group.events.size > shown.size) {
                    Text(
                        "仅显示前 ${shown.size} 条，完整内容请导出日志",
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 2.dp, top = 2.dp)
                    )
                }
            }
            }
        }
    }
}

private const val MAX_EXPANDED_EVENTS = 100

private fun OperationGroup.subtitleLine(slowMs: Long): String {
    if (!hasNetwork) {
        return if (traceId != null) "无网络请求"
        else events.firstOrNull()?.summaryLine() ?: "无网络请求"
    }
    val requests = events.filter { it.category == DebugCategory.NETWORK }
    val first = requests.first()
    val code = first.code?.takeIf { it > 0 }?.toString() ?: "ERR"
    val duration = first.durationMs?.let {
        val slow = if (it >= slowMs) " 慢" else ""
        " ${it}ms$slow"
    } ?: ""
    val path = first.url?.substringAfter("://")?.substringAfter('/') ?: first.message
    val more = if (requests.size > 1) "  · 共 ${requests.size} 个请求" else ""
    return "${first.method ?: "HTTP"} $path $code$duration$more"
}

// ---------------------------------------------------------------- 详情

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EventDetailSheet(
    event: DebugEvent,
    slowMs: Long,
    onDismiss: () -> Unit,
    onCopy: (String?, String) -> Unit,
    onOpenFull: (String, String) -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.9f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "${DebugFormat.dateTime(event.timeMs)}  ${LogStorage.categoryLabel(event.category)}  ${event.level}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (event.isError) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = buildString {
                        append("会话: ${event.sessionId}")
                        append("  · 链路: ${event.traceId ?: "未关联操作"}")
                        if (!event.screen.isNullOrBlank()) append("  · 页面: ${event.screen}")
                        if (!event.action.isNullOrBlank()) append("  · 操作: ${event.action}")
                    },
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (event.category == DebugCategory.NETWORK) {
                    if (!event.url.isNullOrBlank()) {
                        DetailSection(
                            title = "完整 URL",
                            content = event.url,
                            onCopy = { onCopy(event.url, "URL 已复制") },
                            onOpenFull = { onOpenFull("完整 URL", event.url.orEmpty()) }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("方法: ${event.method ?: "-"}", fontSize = 11.sp)
                        Text("状态码: ${event.code ?: "-"}", fontSize = 11.sp)
                        if (event.durationMs != null) {
                            val slow = (event.durationMs ?: 0L) >= slowMs
                            Text(
                                "耗时: ${event.durationMs}ms${if (slow) "（慢）" else ""}",
                                fontSize = 11.sp,
                                color = if (slow) MaterialTheme.colorScheme.error else Color.Unspecified
                            )
                        }
                    }
                    if (event.requestChars > 0 || event.responseChars > 0) {
                        Text(
                            "完整大小: 请求 ${event.requestChars} 字符 · 响应 ${event.responseChars} 字符（列表内大文本已截断）",
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!event.requestBody.isNullOrBlank()) {
                        DetailSection(
                            title = "请求体",
                            content = event.requestBody,
                            onCopy = { onCopy(event.requestBody, "请求体已复制") },
                            onOpenFull = { onOpenFull("请求体", event.requestBody.orEmpty()) }
                        )
                    }
                    if (!event.responseBody.isNullOrBlank()) {
                        DetailSection(
                            title = "响应体",
                            content = event.responseBody,
                            onCopy = { onCopy(event.responseBody, "响应体已复制") },
                            onOpenFull = { onOpenFull("响应体", event.responseBody.orEmpty()) }
                        )
                    }
                    if (!event.error.isNullOrBlank()) {
                        DetailSection(
                            title = "异常报错",
                            content = event.error,
                            contentColor = MaterialTheme.colorScheme.error,
                            onCopy = { onCopy(event.error, "异常已复制") },
                            onOpenFull = { onOpenFull("异常报错", event.error.orEmpty()) }
                        )
                    }
                    TextButton(
                        onClick = { onCopy(event.toCurl(), "cURL 已复制") },
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.height(26.dp)
                    ) { Text("复制 cURL", fontSize = 11.sp) }
                } else {
                    if (event.message.isNotBlank()) {
                        DetailSection(
                            title = "消息",
                            content = event.message,
                            onCopy = { onCopy(event.message, "消息已复制") },
                            onOpenFull = { onOpenFull("消息", event.message) }
                        )
                    }
                    if (event.meta.isNotEmpty()) {
                        val metaText = event.meta.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                        DetailSection(
                            title = "附加参数",
                            content = metaText,
                            onCopy = {
                                onCopy(event.meta.entries.joinToString("\n") { "${it.key}=${it.value}" }, "参数已复制")
                            },
                            onOpenFull = { onOpenFull("附加参数", metaText) }
                        )
                    }
                    if (!event.error.isNullOrBlank()) {
                        DetailSection(
                            title = "异常",
                            content = event.error,
                            contentColor = MaterialTheme.colorScheme.error,
                            onCopy = { onCopy(event.error, "异常已复制") },
                            onOpenFull = { onOpenFull("异常", event.error.orEmpty()) }
                        )
                    }
                    if (!event.stackTrace.isNullOrBlank()) {
                        DetailSection(
                            title = "堆栈",
                            content = event.stackTrace,
                            contentColor = MaterialTheme.colorScheme.error,
                            onCopy = { onCopy(event.stackTrace, "堆栈已复制") },
                            onOpenFull = { onOpenFull("堆栈", event.stackTrace.orEmpty()) }
                        )
                    }
                }
                if (event.repeatCount > 1) {
                    Text(
                        "相同错误已聚合出现 ${event.repeatCount} 次",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Button(
                    onClick = { onCopy(event.toClipboardText(), "整条事件已复制") },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("复制整条事件", fontSize = 12.sp) }
            }
        }
    }
}

private fun DebugEvent.toClipboardText(): String = buildString {
    append("[${DebugFormat.dateTime(timeMs)}] [${LogStorage.categoryLabel(category)}] [${level}] ")
    append("链路=${traceId ?: "未关联操作"}")
    if (!screen.isNullOrBlank()) append(" 页面=$screen")
    if (!action.isNullOrBlank()) append(" 操作=$action")
    append('\n')
    if (category == DebugCategory.NETWORK) {
        append("${method ?: "HTTP"} ${url ?: ""}")
        if (code != null) append(" 状态码=$code")
        if (durationMs != null) append(" 耗时=${durationMs}ms")
        append('\n')
    }
    if (message.isNotBlank()) append("Msg: $message\n")
    if (!requestBody.isNullOrBlank()) append("Req: $requestBody\n")
    if (!responseBody.isNullOrBlank()) append("Resp: $responseBody\n")
    if (!error.isNullOrBlank()) append("Error: $error\n")
    if (!stackTrace.isNullOrBlank()) append("Stack:\n$stackTrace\n")
}

private fun DebugEvent.toCurl(): String = buildString {
    append("curl -X ").append(method ?: "GET")
    if (!requestBody.isNullOrBlank()) {
        append(" -H 'Content-Type: application/json'")
        append(" --data-raw ").append("'").append(requestBody.replace("'", "'\\''")).append("'")
    }
    append(" '").append(url ?: "").append("'")
}

// ---------------------------------------------------------------- 小部件

@Composable
private fun LabeledIconAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(18.dp))
        }
        Text(
            text = label,
            fontSize = 8.sp,
            maxLines = 1,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.scale(0.75f)
        )
    }
}

@Composable
private fun <T> ChoiceRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit
) {
    Column(modifier = Modifier.padding(vertical = 3.dp)) {
        Text(title, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState())
        ) {
            options.forEach { (value, label) ->
                FilterChip(
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    label = { Text(label, fontSize = 10.sp) },
                    modifier = Modifier.height(26.dp)
                )
            }
        }
    }
}

@Composable
private fun ExportOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeToDelete(
    onDelete: () -> Unit,
    content: @Composable () -> Unit
) {
    val state = rememberSwipeToDismissBoxState(
        positionalThreshold = { distance -> distance * 0.45f },
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) onDelete()
            // 始终回到原位：真正删除由确认流程/内存列表移除完成
            false
        }
    )
    SwipeToDismissBox(
        state = state,
        // 手指从右往左滑：与系统「从左边缘右滑返回」错开，避免误触返回
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.errorContainer),
                contentAlignment = Alignment.CenterEnd
            ) {
                Row(
                    modifier = Modifier.padding(end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        "删除",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    ) {
        content()
    }
}

@Composable
private fun TimelineEventRow(
    event: DebugEvent,
    slowMs: Long,
    onClick: () -> Unit
) {
    val isSlow = event.category == DebugCategory.NETWORK &&
        (event.durationMs ?: 0L) >= slowMs
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (event.isError) MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier
                    .clickable { onClick() }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        DebugFormat.time(event.timeMs),
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Icon(
                        event.category.icon(),
                        contentDescription = null,
                        tint = event.category.color(),
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        LogStorage.categoryLabel(event.category),
                        fontSize = 9.sp,
                        color = event.category.color()
                    )
                    if (isSlow) {
                        Text("慢", fontSize = 9.sp, color = MaterialTheme.colorScheme.error)
                    }
                    if (event.repeatCount > 1) {
                        Text("×${event.repeatCount}", fontSize = 9.sp, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        event.screen.orEmpty(),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = event.summaryLine(),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (event.isError) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun FullContentDialog(
    content: FullContent,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.9f),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        content.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { onCopy(content.body) }) {
                        Text("复制", fontSize = 11.sp)
                    }
                    TextButton(onClick = onDismiss) {
                        Text("关闭", fontSize = 11.sp)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SelectionContainer {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = content.body,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(6.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailSection(
    title: String,
    content: String?,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    onCopy: () -> Unit,
    onOpenFull: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            Row {
                TextButton(onClick = onCopy, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(22.dp)) {
                    Text("复制", fontSize = 10.sp)
                }
                TextButton(onClick = onOpenFull, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(22.dp)) {
                    Text("全屏", fontSize = 10.sp)
                }
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenFull() }
        ) {
            Column(modifier = Modifier.padding(6.dp)) {
                Text(
                    text = content ?: "",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = contentColor,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "点击查看完整内容",
                    fontSize = 8.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun DebugCategory.icon(): ImageVector = when (this) {
    DebugCategory.NETWORK -> Icons.Default.Language
    DebugCategory.APP_EVENT -> Icons.Default.TouchApp
    DebugCategory.ERROR -> Icons.Default.ErrorOutline
    DebugCategory.CRASH -> Icons.Default.BugReport
}

@Composable
private fun DebugCategory.color(): Color = when (this) {
    DebugCategory.NETWORK -> MaterialTheme.colorScheme.primary
    DebugCategory.APP_EVENT -> MaterialTheme.colorScheme.tertiary
    DebugCategory.ERROR, DebugCategory.CRASH -> MaterialTheme.colorScheme.error
}

/** 保存导出文件：Android 10+ 走 MediaStore 下载目录，低版本回退应用外置下载目录 */
private fun saveToDownloads(context: Context, fileName: String, content: String): String? {
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(
                    MediaStore.Downloads.MIME_TYPE,
                    if (fileName.endsWith(".json")) "application/json" else "text/plain"
                )
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri: Uri? = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            )
            uri?.let {
                context.contentResolver.openOutputStream(it)?.use { os ->
                    os.write(content.toByteArray(Charsets.UTF_8))
                }
                return "下载/$fileName"
            }
            null
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            file.writeText(content, Charsets.UTF_8)
            file.absolutePath
        }
    } catch (_: Exception) {
        null
    }
}

/** 写入缓存目录后通过 FileProvider 分享完整日志文件 */
private fun shareExport(context: Context, fileName: String, content: String): Boolean {
    return try {
        val dir = File(context.cacheDir, "debug_exports").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (fileName.endsWith(".json")) "application/json" else "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(intent, "分享调试日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (_: Exception) {
        false
    }
}
