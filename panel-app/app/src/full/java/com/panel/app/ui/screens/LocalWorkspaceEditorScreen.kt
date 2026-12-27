package com.panel.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.CodeSearchBar
import com.panel.app.ui.components.SoraCodeEditor
import com.panel.app.ui.components.SoraEditorHandle
import com.panel.app.ui.components.isDarkSurface
import com.panel.app.util.LocalScriptKit
import com.panel.corescript.engine.ScriptLang
import com.panel.corescript.runner.ConsoleLine
import com.panel.corescript.runner.RunStatus
import com.panel.corescript.runner.ScriptRunBus
import com.panel.corescript.runner.ScriptRunnerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 本地工作区编辑器：Sora 视口渲染，行号 / 自动换行 / 搜索。
 * 运行/调试直接用编辑器里的内容（临时文件，不动真实文件），
 * 输出从右侧滑出日志面板实时查看；只有点「保存」或退出时选保存才写回工作区。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LocalWorkspaceEditorScreen(
    path: String,
    onBack: () -> Unit,
    onOpenConsole: (String) -> Unit,
    initialLine: Int = 0
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fileName = path.substringAfterLast('/')
    var content by remember(path) { mutableStateOf("") }
    var savedContent by remember(path) { mutableStateOf("") }
    var loading by remember(path) { mutableStateOf(true) }
    var loadError by remember(path) { mutableStateOf<String?>(null) }
    var handle by remember(path) { mutableStateOf<SoraEditorHandle?>(null) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var matchCount by remember { mutableIntStateOf(0) }
    var matchIndex by remember { mutableIntStateOf(-1) }
    var showExitConfirm by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    // 调试运行：缓冲区内容 → 临时文件，真实文件不动
    var bufferRunId by remember(path) { mutableStateOf<String?>(null) }
    val liveRun by ScriptRunBus.currentRun.collectAsState()
    val runRevision by ScriptRunBus.revision.collectAsState()
    val bufferRun = liveRun?.takeIf { it.runId == bufferRunId }
    val running = bufferRun?.status == RunStatus.RUNNING || bufferRun?.status == RunStatus.PAUSED
    val paused = bufferRun?.status == RunStatus.PAUSED
    val runLines: List<ConsoleLine> = if (bufferRun != null) {
        remember(runRevision) { ScriptRunBus.currentLines }
    } else {
        emptyList()
    }

    // 右侧日志面板：侧滑出现，向右滑动收起
    var showLogPanel by remember { mutableStateOf(false) }
    var panelDragX by remember { mutableFloatStateOf(0f) }
    val panelWidthPx = with(LocalDensity.current) { 320.dp.toPx() }
    var showArgsDialog by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var runArgs by remember(path) { mutableStateOf("") }

    fun load() {
        loading = true
        loadError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { LocalScriptKit.workspace.read(path) }
            result.onSuccess {
                content = it
                savedContent = it
                loading = false
            }.onFailure {
                loadError = it.message ?: "读取失败"
                loading = false
            }
        }
    }

    LaunchedEffect(path) { load() }

    fun currentText(): String = handle?.currentText()?.takeIf { it.isNotEmpty() } ?: content
    fun dirty(): Boolean = handle != null && currentText() != savedContent

    fun save(): Boolean {
        if (saving) return false
        saving = true
        val text = currentText()
        val result = LocalScriptKit.workspace.write(path, text)
        saving = false
        return result.fold(
            onSuccess = {
                savedContent = text
                content = text
                true
            },
            onFailure = {
                Toast.makeText(context, it.message ?: "保存失败", Toast.LENGTH_LONG).show()
                false
            }
        )
    }

    fun runBuffer() {
        val args = runArgs.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        LocalScriptKit.startBuffer(
            context = context,
            relativePath = path,
            content = currentText(),
            args = args
        ).onSuccess { (runId, _) ->
            bufferRunId = runId
            showLogPanel = true
            panelDragX = 0f
        }.onFailure { e ->
            Toast.makeText(context, e.message ?: "运行失败", Toast.LENGTH_LONG).show()
        }
    }

    fun stopRun() {
        bufferRunId?.let { ScriptRunnerService.stop(context, it) }
    }

    BackHandler {
        when {
            showLogPanel -> showLogPanel = false
            dirty() -> showExitConfirm = true
            else -> onBack()
        }
    }

    val isDark = isDarkSurface(MaterialTheme.colorScheme.surface)
    val runnable = LocalScriptKit.workspace.isRunnable(path)

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                Column {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onSurface,
                            actionIconContentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = fileName,
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .basicMarquee(initialDelayMillis = 1500, velocity = 24.dp),
                                    fontSize = 14.sp,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Clip
                                )
                                if (dirty()) {
                                    Text(
                                        "未保存",
                                        fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(start = 6.dp)
                                    )
                                }
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = {
                                if (dirty()) showExitConfirm = true else onBack()
                            }, modifier = Modifier.size(36.dp)) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "返回",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        },
                        actions = {
                            CompactEditorAction(
                                icon = Icons.Default.Search,
                                label = "搜索",
                                tint = if (showSearch) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                onClick = { showSearch = !showSearch }
                            )
                            CompactEditorAction(
                                icon = Icons.Default.Terminal,
                                label = "日志",
                                tint = if (showLogPanel) MaterialTheme.colorScheme.primary
                                else if (running) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                onClick = {
                                    showLogPanel = !showLogPanel
                                    panelDragX = 0f
                                }
                            )
                            CompactEditorAction(
                                icon = Icons.Default.Save,
                                label = "保存",
                                tint = if (dirty()) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                enabled = !saving,
                                onClick = {
                                    if (save()) Toast.makeText(context, "已保存", Toast.LENGTH_SHORT).show()
                                }
                            )
                            Box {
                                CompactEditorAction(
                                    icon = Icons.Default.MoreVert,
                                    label = "更多",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    onClick = { moreMenuOpen = true }
                                )
                                DropdownMenu(
                                    expanded = moreMenuOpen,
                                    onDismissRequest = { moreMenuOpen = false }
                                ) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (runArgs.isBlank()) "运行参数（未设置）" else "运行参数：$runArgs",
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        onClick = {
                                            moreMenuOpen = false
                                            showArgsDialog = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("查看完整控制台", fontSize = 12.sp) },
                                        enabled = bufferRunId != null,
                                        onClick = {
                                            moreMenuOpen = false
                                            bufferRunId?.let(onOpenConsole)
                                        }
                                    )
                                }
                            }
                            if (runnable) {
                                FilledTonalButton(
                                    onClick = { if (running) stopRun() else runBuffer() },
                                    modifier = Modifier.height(30.dp),
                                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    colors = if (running) ButtonDefaults.filledTonalButtonColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                    ) else ButtonDefaults.filledTonalButtonColors()
                                ) {
                                    Icon(
                                        if (running) Icons.Default.Stop else Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(if (running) "停止" else "运行", fontSize = 11.sp)
                                }
                            }
                        }
                    )
                    if (showSearch) {
                        CodeSearchBar(
                            query = searchQuery,
                            onQueryChange = {
                                searchQuery = it
                                matchCount = 0
                                matchIndex = -1
                            },
                            matchCount = matchCount,
                            activeIndex = matchIndex.coerceAtLeast(0),
                            statusText = "",
                            onPrev = {
                                handle?.let {
                                    matchIndex = it.previousSearch()
                                    matchCount = it.matchCount()
                                }
                            },
                            onNext = {
                                handle?.let {
                                    matchIndex = it.nextSearch()
                                    matchCount = it.matchCount()
                                }
                            },
                            onClose = {
                                showSearch = false
                                searchQuery = ""
                                matchCount = 0
                                matchIndex = -1
                            }
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    loadError != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                "加载失败: $loadError",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                            OutlinedButton(onClick = { load() }) { Text("重试") }
                        }
                    }
                    else -> SoraCodeEditor(
                        content = content,
                        fileName = fileName,
                        editable = true,
                        wordWrap = true,
                        fontSizeSp = 12,
                        isDark = isDark,
                        searchQuery = searchQuery,
                        initialLine = initialLine,
                        modifier = Modifier.fillMaxSize(),
                        onReady = { handle = it },
                        onSearchState = { count, index ->
                            matchCount = count
                            matchIndex = index
                        }
                    )
                }
            }
        }

        // 运行中且面板收起时的侧边提示：点一下滑出日志
        if (runnable && !showLogPanel && (running || bufferRunId != null)) {
            Surface(
                onClick = { showLogPanel = true },
                shape = RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp),
                color = if (running) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(30.dp)
                    .height(96.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Default.Terminal,
                        contentDescription = "日志",
                        modifier = Modifier.size(16.dp),
                        tint = if (running) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "日志",
                        fontSize = 9.sp,
                        color = if (running) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 遮罩 + 右侧日志面板（从右侧滑入；向右滑动或点遮罩收起）
        AnimatedVisibility(
            visible = showLogPanel,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(120))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .pointerInput(Unit) { detectTapGestures { showLogPanel = false } }
            )
        }
        AnimatedVisibility(
            visible = showLogPanel,
            enter = slideInHorizontally(tween(200)) { it },
            exit = slideOutHorizontally(tween(160)) { it }
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp),
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(320.dp)
                        .fillMaxHeight()
                        .graphicsLayer { translationX = panelDragX }
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    if (panelDragX > panelWidthPx * 0.28f) showLogPanel = false
                                    panelDragX = 0f
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    panelDragX = (panelDragX + dragAmount).coerceAtLeast(0f)
                                }
                            )
                        }
                ) {
                    DebugLogPanel(
                        fileName = fileName,
                        status = bufferRun?.status,
                        finishedDetail = bufferRun?.finishedDetail,
                        lines = runLines,
                        lang = bufferRun?.lang,
                        onPause = {
                            bufferRunId?.let { ScriptRunnerService.pause(context, it) }
                        },
                        onResume = {
                            bufferRunId?.let { ScriptRunnerService.resume(context, it) }
                        },
                        onStop = { stopRun() },
                        onClose = { showLogPanel = false },
                        onOpenConsole = { bufferRunId?.let(onOpenConsole) }
                    )
                }
            }
        }
    }

    if (showExitConfirm) {
        AlertDialog(
            onDismissRequest = { showExitConfirm = false },
            title = { Text("未保存的修改", fontSize = 15.sp) },
            text = {
                Text(
                    if (savedContent == currentText()) "$fileName 已改动，是否保存？"
                    else "$fileName 有未保存的修改，退出将丢失。",
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showExitConfirm = false
                    if (save()) onBack()
                }) { Text("保存并退出") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showExitConfirm = false
                        onBack()
                    }) { Text("放弃修改", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { showExitConfirm = false }) { Text("继续编辑") }
                }
            }
        )
    }

    if (showArgsDialog) {
        var draft by remember(runArgs) { mutableStateOf(runArgs) }
        AlertDialog(
            onDismissRequest = { showArgsDialog = false },
            title = { Text("运行参数", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        label = { Text("空格分隔，可留空", fontSize = 11.sp) },
                        placeholder = { Text("--verbose 2", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                    )
                    Text(
                        "仅在调试运行时生效，不影响任务里的固定参数。",
                        fontSize = 9.5.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    runArgs = draft.trim()
                    showArgsDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showArgsDialog = false }) { Text("取消") }
            }
        )
    }
}

/** 编辑器内嵌的调试输出面板：实时输出 / 状态 / 停止 / 暂停 / 跳完整控制台 */
@Composable
private fun DebugLogPanel(
    fileName: String,
    status: RunStatus?,
    finishedDetail: String?,
    lines: List<ConsoleLine>,
    lang: ScriptLang?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
    onOpenConsole: () -> Unit
) {
    val listState = rememberLazyListState()
    val running = status == RunStatus.RUNNING || status == RunStatus.PAUSED
    val statusLabel = when (status) {
        RunStatus.RUNNING -> "运行中"
        RunStatus.PAUSED -> "已暂停"
        RunStatus.SUCCESS -> "成功"
        RunStatus.FAILED -> "失败"
        RunStatus.STOPPED -> "已停止"
        null -> "未运行"
    }
    val statusColor = when (status) {
        RunStatus.RUNNING, RunStatus.PAUSED -> MaterialTheme.colorScheme.primary
        RunStatus.SUCCESS -> Color(0xFF4CAF50)
        RunStatus.FAILED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    // 新输出自动跟到底部
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            listState.scrollToItem(lines.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("调试输出", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    buildString {
                        append("临时运行 · 不会写入原文件")
                        if (finishedDetail?.isNotBlank() == true) append(" · ").append(finishedDetail)
                    },
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(statusLabel, fontSize = 10.sp, color = statusColor)
            if (running) {
                if (lang == ScriptLang.PYTHON) {
                    IconButton(onClick = if (status == RunStatus.PAUSED) onResume else onPause,
                        modifier = Modifier.size(30.dp)) {
                        Icon(
                            if (status == RunStatus.PAUSED) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (status == RunStatus.PAUSED) "继续" else "暂停",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                IconButton(onClick = onStop, modifier = Modifier.size(30.dp)) {
                    Icon(
                        Icons.Default.Stop,
                        contentDescription = "停止",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Default.Close, contentDescription = "收起日志", modifier = Modifier.size(16.dp))
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        if (lines.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.Terminal,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.outlineVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (running) "等待输出…" else "点顶栏「运行」开始调试 $fileName",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                contentPadding = PaddingValues(vertical = 6.dp)
            ) {
                items(lines.size) { index ->
                    val line = lines[index]
                    Text(
                        text = line.text,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp,
                        color = if (line.stream == com.panel.corescript.engine.OutputStream.STDERR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onOpenConsole, enabled = lines.isNotEmpty()) {
                Text("完整控制台", fontSize = 11.sp)
            }
            Spacer(Modifier.weight(1f))
            Text(
                "${lines.size} 行",
                fontSize = 9.sp,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

@Composable
private fun CompactEditorAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tint else tint.copy(alpha = 0.4f),
            modifier = Modifier.size(19.dp)
        )
    }
}
