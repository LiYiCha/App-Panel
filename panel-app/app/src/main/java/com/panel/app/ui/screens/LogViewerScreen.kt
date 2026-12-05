package com.panel.app.ui.screens

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.core.content.FileProvider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.ActionButtonSmall
import com.panel.app.ui.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_LOG_CHARS = 1024 * 1024  // 与前端 MAX_LOG_VIEW_CHARS 一致（1MB）

/** 面板无日志时返回的占位文案，导出时按空日志处理 */
private val EMPTY_LOG_PLACEHOLDERS = setOf(
    "暂无日志内容",
    "暂无运行日志输出",
    "暂无任务执行日志记录",
    "任务正在运行中，正在等待日志输出..."
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogViewerScreen(
    title: String,
    logPath: String = "",
    taskId: String = "",
    initialContent: String = "",
    viewModel: MainViewModel,
    onBack: () -> Unit,
    taskRunning: Boolean = false
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    val cachedLog = remember(taskId, logPath) {
        if (logPath.isNotBlank()) viewModel.getLogFromCache(logPath)
        else if (taskId.isNotBlank()) viewModel.getLogFromCache(taskId)
        else null
    }
    var logContent by remember { mutableStateOf(if (initialContent.isNotBlank()) initialContent else (cachedLog ?: "")) }
    // 实时流超 1MB 时页面只保留末尾，仅影响显示；导出会重新从面板读取完整日志
    var isDisplayTruncated by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(initialContent.isBlank() && cachedLog.isNullOrBlank()) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearchOpen by remember { mutableStateOf(false) }
    val prefs = remember { context.getSharedPreferences("log_viewer_prefs", Context.MODE_PRIVATE) }
    var fontSizeSp by remember { mutableFloatStateOf(prefs.getFloat("font_size", 11f)) }
    var showLogMenu by remember { mutableStateOf(false) }
    var pendingLogSave by remember { mutableStateOf<String?>(null) }
    // 导出的是重新从面板拉取的完整日志，可能比页面显示的多（页面超 1MB 只保留末尾）
    var isExporting by remember { mutableStateOf(false) }

    // Android 9 及以下用系统“另存为”避免申请存储权限
    val createLogDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val content = pendingLogSave
        pendingLogSave = null
        if (uri != null && content != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(content.toByteArray(Charsets.UTF_8))
                } ?: error("无法写入文件")
            }.onSuccess {
                Toast.makeText(context, "日志已保存", Toast.LENGTH_SHORT).show()
            }.onFailure { e ->
                Toast.makeText(context, "保存失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun logFileName(): String {
        val base = title.ifBlank {
            taskId.ifBlank { logPath.ifBlank { "log" } }
        }.substringAfterLast('/')
        val safe = base.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_')
            .ifBlank { "log" }
        return if (safe.endsWith(".log", true) || safe.endsWith(".txt", true)) safe else "$safe.log"
    }

    /**
     * 下载/分享前先向面板重新读取完整日志。
     * 页面里的 logContent 在流式更新时超 1MB 会截尾（只保留末尾），直接导出会丢内容。
     */
    fun exportFullLog(action: (String) -> Unit) {
        if (isExporting) return
        isExporting = true
        viewModel.loadFullLogForExport(logPath, taskId) { result ->
            isExporting = false
            val content = result.getOrNull()
            if (result.isFailure || content.isNullOrBlank() || content.trim() in EMPTY_LOG_PLACEHOLDERS) {
                val reason = result.exceptionOrNull()?.message ?: "日志为空"
                Toast.makeText(context, "读取完整日志失败：$reason", Toast.LENGTH_LONG).show()
                return@loadFullLogForExport
            }
            action(content)
        }
    }

    fun downloadLog() {
        val name = logFileName()
        exportFullLog { content ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { saveLogToDownloads(context, name, content) }
                    }
                    result.onSuccess { path ->
                        Toast.makeText(context, "已保存完整日志到 $path", Toast.LENGTH_LONG).show()
                    }.onFailure { e ->
                        Toast.makeText(context, "保存失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                    }
                }
            } else {
                pendingLogSave = content
                createLogDocLauncher.launch(name)
            }
        }
    }

    fun shareLog() {
        val name = logFileName()
        exportFullLog { content ->
            scope.launch {
                val uriResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val dir = File(context.cacheDir, "log_share").apply { mkdirs() }
                        val file = File(dir, name)
                        file.writeText(content)
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    }
                }
                uriResult.onSuccess { uri ->
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, name)
                        clipData = ClipData.newUri(context.contentResolver, name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(send, "分享日志"))
                    }.onFailure { e ->
                        Toast.makeText(context, "分享失败：${e.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { e ->
                    Toast.makeText(context, "分享失败：${e.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun updateFontSize(newSize: Float) {
        val clamped = newSize.coerceIn(8f, 22f)
        fontSizeSp = clamped
        prefs.edit().putFloat("font_size", clamped).apply()
    }

    fun fetchLog(silent: Boolean = false) {
        if (!silent) isLoading = true
        if (logPath.isNotBlank()) {
            val normalized = logPath.replace('\\', '/')
            val fileName = normalized.substringAfterLast('/')
            val dirPath = if (normalized.contains('/')) normalized.substringBeforeLast('/') else ""
            viewModel.loadServerLogDetail(dirPath, fileName, fallbackTaskId = taskId) { content ->
                logContent = content
                isDisplayTruncated = false
                if (!silent) isLoading = false
            }
        } else if (taskId.isNotBlank()) {
            viewModel.getTaskLog(taskId) { content ->
                logContent = content
                isDisplayTruncated = false
                if (!silent) isLoading = false
            }
        } else {
            isLoading = false
        }
    }

    LaunchedEffect(title, logPath, taskId) {
        if (initialContent.isBlank() && (taskId.isNotBlank() || logPath.isNotBlank())) {
            fetchLog()
        }
    }

    // 跟随模式：只要有明确的日志目标就默认连接。任务列表 / 任务详情 / 执行历史等入口
    // 都不带 running 参数，若仅靠 taskRunning 判断会导致所有面板都无法实时滚动；
    // 服务端对已结束任务会立即下发全量并断开（白虎 finish 帧 / 青龙首轮轮询即止），开销可控。
    // 仅"静态日志文件路径"（无 taskId 且非运行中）不建立流。
    val streamTargetId = when {
        taskRunning && taskId.isNotBlank() -> taskId
        taskRunning && logPath.isNotBlank() -> logPath
        logPath.isBlank() && taskId.isNotBlank() -> taskId
        else -> ""
    }
    var isFollowing by remember { mutableStateOf(streamTargetId.isNotBlank()) }
    var isStreamActive by remember { mutableStateOf(false) }

    // 注意：isStreamActive 不能放进 key —— 在 effect 内部写它会使 key 立即变化，
    // 导致协程被取消后重新执行一遍，日志流被重复启动。
    LaunchedEffect(isFollowing, streamTargetId) {
        if (!isFollowing || streamTargetId.isBlank()) {
            isStreamActive = false
            return@LaunchedEffect
        }
        isStreamActive = true
        try {
            viewModel.streamTaskLog(streamTargetId)
                .catch { e ->
                    if (e !is kotlinx.coroutines.CancellationException) {
                        if (logContent.isBlank() && isLoading) {
                            logContent = "日志流已结束或中断: ${e.message ?: ""}"
                        }
                    }
                }
                .collect { latest ->
                    // 与前端一致：超 1MB 时截取末尾部分，避免内存溢出（仅影响显示，导出会读完整日志）
                    if (latest.isNotBlank()) {
                        val truncated = latest.length > MAX_LOG_CHARS
                        isDisplayTruncated = truncated
                        logContent = if (truncated) latest.takeLast(MAX_LOG_CHARS) else latest
                    }
                    android.util.Log.d("QLStream", "UI collect: len=${latest.length}")
                    isLoading = false
                }
        } finally {
            // 流结束 = 任务已结束。SSE 只推增量与最近 100 行缓冲（白虎），历史日志页
            // 不会主动更新，回到服务端拉一次落库后的全量日志做校准（静默，不转圈）。
            isStreamActive = false
            isFollowing = false
            isLoading = false
            if (streamTargetId.isNotBlank()) fetchLog(silent = true)
        }
    }

    val lines = remember(logContent) {
        if (logContent.isBlank()) emptyList() else logContent.lines()
    }

    val filteredLines = remember(lines, searchQuery) {
        if (searchQuery.isBlank()) {
            lines.mapIndexed { idx, line -> idx to line }
        } else {
            lines.mapIndexedNotNull { idx, line ->
                if (line.contains(searchQuery, ignoreCase = true)) idx to line else null
            }
        }
    }

    var autoScrollToBottom by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()

    // 自动滚动到最新日志底部
    LaunchedEffect(filteredLines.size, autoScrollToBottom) {
        if (autoScrollToBottom && filteredLines.isNotEmpty()) {
            // 日志流可能每秒追加多次；动画会排队并造成明显卡顿，直接定位到尾部。
            listState.scrollToItem(filteredLines.size - 1)
            // scrollToItem 只能把最后一行顶部对齐视口顶部，超长换行行的尾部仍在屏外；
            // 补一次正向滚动钳到真正的底部（等价网页端 scrollTop = scrollHeight）。
            listState.dispatchRawDelta(Float.MAX_VALUE)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = title,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (logPath.isNotBlank() || taskId.isNotBlank()) {
                            Text(
                                text = logPath.ifBlank { "Task ID: $taskId" },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    // 自动滚动到底部开关
                    ActionButtonSmall(
                        icon = Icons.Default.VerticalAlignBottom,
                        label = "滚动",
                        tint = if (autoScrollToBottom) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = {
                            autoScrollToBottom = !autoScrollToBottom
                            Toast.makeText(context, if (autoScrollToBottom) "已开启自动滚动" else "已关闭自动滚动", Toast.LENGTH_SHORT).show()
                        }
                    )
                    // 搜索 / 关闭搜索
                    ActionButtonSmall(
                        icon = if (isSearchOpen) Icons.Default.Close else Icons.Default.Search,
                        label = if (isSearchOpen) "关闭" else "搜索",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = {
                            isSearchOpen = !isSearchOpen
                            if (!isSearchOpen) searchQuery = ""
                        }
                    )
                    // 实时跟随指示器与刷新按钮
                    if (taskId.isNotBlank() || logPath.isNotBlank()) {
                        if (isFollowing && isStreamActive) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                VerticalDivider(modifier = Modifier.height(16.dp), color = MaterialTheme.colorScheme.primary)
                                Icon(Icons.Default.PlayArrow, contentDescription = "实时跟随中", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            }
                        } else if (!isFollowing) {
                            // 任务已结束或查看历史日志，显示手动刷新按钮
                            ActionButtonSmall(
                                icon = Icons.Default.Refresh,
                                label = "刷新",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                onClick = { fetchLog() }
                            )
                        }
                    }
                    if (isExporting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "读取完整日志",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Box {
                            ActionButtonSmall(
                                icon = Icons.Default.MoreVert,
                                label = "更多",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                onClick = { showLogMenu = true }
                            )
                            DropdownMenu(
                                expanded = showLogMenu,
                                onDismissRequest = { showLogMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("下载日志", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    },
                                    enabled = logContent.isNotEmpty(),
                                    onClick = {
                                        showLogMenu = false
                                        downloadLog()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("分享日志", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    },
                                    enabled = logContent.isNotEmpty(),
                                    onClick = {
                                        showLogMenu = false
                                        shareLog()
                                    }
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 搜索栏移到内容区顶部，彻底解决在 TopAppBar 内部被截断、挤压的问题
                if (isSearchOpen) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索日志内容 (支持双指手势缩放字号)...", fontSize = 11.sp) },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(end = 4.dp)
                                ) {
                                    val matchCount = remember(searchQuery, lines) {
                                        lines.count { it.contains(searchQuery, ignoreCase = true) }
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(4.dp),
                                        modifier = Modifier.padding(end = 2.dp)
                                    ) {
                                        Text(
                                            text = "$matchCount 处",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                        )
                                    }
                                    IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(24.dp)) {
                                        Icon(Icons.Default.Clear, contentDescription = "清除", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(8.dp)
                    )
                }

                if (isDisplayTruncated) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "日志超过 1MB，页面仅显示末尾部分；下载/分享会保存完整日志",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }

                Crossfade(
                    targetState = when {
                        isLoading -> 0
                        lines.isEmpty() -> 1
                        else -> 2
                    },
                    animationSpec = tween(180),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    label = "log_content_crossfade"
                ) { state ->
                    when (state) {
                        0 -> {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.height(12.dp))
                                    Text("正在读取运行日志...", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                                }
                            }
                        }
                        1 -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("暂无日志输出", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                            }
                        }
                        else -> {
                            SelectionContainer(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(Unit) {
                                        detectTransformGestures { _, _, zoom, _ ->
                                            if (kotlin.math.abs(zoom - 1f) > 0.02f) {
                                                updateFontSize(fontSizeSp * zoom)
                                            }
                                        }
                                    }
                            ) {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    state = listState,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    itemsIndexed(filteredLines, key = { _, item -> item.first }) { _, (originalIndex, line) ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 1.dp)
                                        ) {
                                            Text(
                                                text = "${originalIndex + 1}".padStart(4, ' '),
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = maxOf(8f, fontSizeSp - 1f).sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                                modifier = Modifier.width(36.dp)
                                            )
                                            val annotated = if (searchQuery.isNotEmpty() && line.contains(searchQuery, ignoreCase = true)) {
                                                buildAnnotatedString {
                                                    val startIdx = line.indexOf(searchQuery, ignoreCase = true)
                                                    append(line.substring(0, startIdx))
                                                    pushStyle(SpanStyle(background = MaterialTheme.colorScheme.primaryContainer, color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold))
                                                    append(line.substring(startIdx, startIdx + searchQuery.length))
                                                    pop()
                                                    append(line.substring(startIdx + searchQuery.length))
                                                }
                                            } else buildAnnotatedString { append(line) }
                                            Text(
                                                text = annotated,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = fontSizeSp.sp,
                                                color = when {
                                                    line.contains("error", true) || line.contains("failed", true) -> MaterialTheme.colorScheme.error
                                                    line.contains("success", true) || line.contains("done", true) -> MaterialTheme.colorScheme.primary
                                                    line.contains("warn", true) -> MaterialTheme.colorScheme.tertiary
                                                    else -> MaterialTheme.colorScheme.onSurface
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 快速回顶与到底部悬浮小控制器 (快速滑轮滑动辅助)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = 16.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SmallFloatingActionButton(
                    onClick = { scope.launch { listState.animateScrollToItem(0) } },
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "回到顶部", modifier = Modifier.size(20.dp))
                }
                SmallFloatingActionButton(
                    onClick = { scope.launch { if (filteredLines.isNotEmpty()) listState.animateScrollToItem(filteredLines.size - 1) } },
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "滚到底部", modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** 写入系统下载目录（Android 10+ 分区存储，无需存储权限） */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
private fun saveLogToDownloads(context: Context, fileName: String, content: String): String {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: error("无法创建下载文件")
    try {
        resolver.openOutputStream(uri)?.use {
            it.write(content.toByteArray(Charsets.UTF_8))
        } ?: error("无法写入下载文件")
        resolver.update(
            uri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null,
            null
        )
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
    return "下载目录/$fileName"
}
