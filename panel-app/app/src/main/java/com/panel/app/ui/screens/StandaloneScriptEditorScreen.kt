package com.panel.app.ui.screens

import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChanged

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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.core.content.FileProvider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.ActionButtonSmall
import com.panel.app.ui.components.CodeSyntaxVisualTransformation
import com.panel.app.ui.viewmodel.MainViewModel
import com.panel.app.util.CronExpressionDescriber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StandaloneScriptEditorScreen(
    scriptName: String,
    initialContent: String = "",
    loadError: String? = null,
    isLoading: Boolean = false,
    isSaving: Boolean = false,
    onRetry: (() -> Unit)? = null,
    viewModel: MainViewModel? = null,
    onSave: ((String) -> Unit)? = null,
    onAddToTask: ((name: String, command: String, schedule: String) -> Unit)? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    BackHandler {
        onBack()
    }

    var searchQuery by remember { mutableStateOf("") }
    var fontSizeSp by remember { mutableFloatStateOf(12f) }
    var showSearchBar by remember { mutableStateOf(false) }
    var isEditable by remember { mutableStateOf(false) }
    var showAddToTaskDialog by remember { mutableStateOf(false) }
    var showLargeFileEditWarning by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var pendingSaveContent by remember { mutableStateOf<String?>(null) }

    // Android 9 及以下无分区存储，写公共下载目录需要存储权限；
    // 改为系统“另存为”对话框，免权限且用户仍可保存到下载目录。
    val createDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val content = pendingSaveContent
        pendingSaveContent = null
        if (uri != null && content != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(content.toByteArray(Charsets.UTF_8))
                } ?: error("无法写入文件")
            }.onSuccess {
                Toast.makeText(context, "脚本已保存", Toast.LENGTH_SHORT).show()
            }.onFailure { e ->
                Toast.makeText(context, "保存失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // 使用 TextFieldValue 保留选区和光标状态，杜绝纯 String 重组时光标被置零的问题
    var textFieldValue by remember(initialContent) {
        mutableStateOf(TextFieldValue(initialContent))
    }

    LaunchedEffect(initialContent) {
        if (initialContent.isNotEmpty() && textFieldValue.text != initialContent) {
            textFieldValue = TextFieldValue(initialContent)
        }
    }

    val codeText = textFieldValue.text
    val isLargeFile = remember(codeText) { codeText.length > 256 * 1024 }

    // 高效计算行偏移表（仅保存 \n 坐标，占用极少内存，例如 20 万行仅占 800KB IntArray）
    val lineOffsets = remember(codeText) {
        if (codeText.isEmpty()) intArrayOf()
        else {
            val list = java.util.ArrayList<Int>(minOf(codeText.length / 40, 250_000))
            var idx = 0
            while (idx < codeText.length) {
                val nl = codeText.indexOf('\n', idx)
                if (nl == -1) break
                list.add(nl)
                idx = nl + 1
            }
            val arr = IntArray(list.size)
            for (i in list.indices) arr[i] = list[i]
            arr
        }
    }

    val totalLines = remember(codeText, lineOffsets) {
        if (codeText.isEmpty()) 1 else lineOffsets.size + 1
    }

    val lazyListState = rememberLazyListState()

    // 计算搜索匹配项的所有起始下标（限制最多 500 个匹配，避免单字符在大文件中消耗过多内存）
    val searchMatches = remember(codeText, searchQuery) {
        if (searchQuery.isBlank() || (searchQuery.length < 2 && codeText.length > 256 * 1024)) emptyList<Int>()
        else {
            val list = mutableListOf<Int>()
            var idx = 0
            while (idx < codeText.length && list.size < 500) {
                val found = codeText.indexOf(searchQuery, idx, ignoreCase = true)
                if (found == -1) break
                list.add(found)
                idx = found + maxOf(searchQuery.length, 1)
            }
            list
        }
    }
    var currentMatchIndex by remember(searchMatches) { mutableStateOf(0) }

    // 当匹配项变化时重置/限制下标
    LaunchedEffect(searchMatches) {
        if (currentMatchIndex >= searchMatches.size) {
            currentMatchIndex = 0
        }
    }

    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

    fun downloadScript() {
        if (codeText.isEmpty()) return
        val fileName = scriptName.substringAfterLast('/')
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val content = codeText
            coroutineScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { saveScriptToDownloads(context, fileName, content) }
                }
                result.onSuccess { path ->
                    Toast.makeText(context, "已保存到 $path", Toast.LENGTH_LONG).show()
                }.onFailure { e ->
                    Toast.makeText(context, "保存失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            }
        } else {
            pendingSaveContent = codeText
            createDocLauncher.launch(fileName)
        }
    }

    fun shareScript() {
        if (codeText.isEmpty()) return
        val fileName = scriptName.substringAfterLast('/')
        val content = codeText
        coroutineScope.launch {
            val uriResult = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.cacheDir, "share").apply { mkdirs() }
                    val file = File(dir, fileName)
                    file.writeText(content)
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }
            }
            uriResult.onSuccess { uri ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, fileName)
                    clipData = ClipData.newUri(context.contentResolver, fileName, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(send, "分享脚本"))
                }.onFailure { e ->
                    Toast.makeText(context, "分享失败：${e.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { e ->
                Toast.makeText(context, "分享失败：${e.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val isDark = MaterialTheme.colorScheme.surface.let {
        (it.red * 0.299 + it.green * 0.587 + it.blue * 0.114) < 0.5
    }

    // 大脚本不做逐字符语法转换，避免 80KB 以上内容进入 TextField 时卡顿。
    val useSyntaxHighlight = codeText.length <= 64 * 1024
    val syntaxTransformation = remember(scriptName, isDark, searchQuery, currentMatchIndex, searchMatches.size, useSyntaxHighlight) {
        if (useSyntaxHighlight) CodeSyntaxVisualTransformation(
            extension = scriptName, isDark = isDark, searchQuery = searchQuery,
            activeMatchIndex = if (searchMatches.isNotEmpty()) currentMatchIndex else -1
        ) else androidx.compose.ui.text.input.VisualTransformation.None
    }

    Scaffold(
        topBar = {
            Column {
            TopAppBar(
                title = {
                    Text(
                        text = scriptName.substringAfterLast('/'),
                        fontSize = 14.sp,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", modifier = Modifier.size(18.dp))
                    }
                },
                actions = {
                    // 顶栏统一使用 ActionButtonSmall（图标 + 9sp 标签），不再混用 IconButton/Button
                    ActionButtonSmall(
                        icon = Icons.Default.AddAlarm,
                        label = "定时",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = { showAddToTaskDialog = true }
                    )
                    ActionButtonSmall(
                        icon = Icons.Default.ContentCopy,
                        label = "复制",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = {
                            clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(codeText))
                            Toast.makeText(context, "已复制全部内容", Toast.LENGTH_SHORT).show()
                        }
                    )
                    ActionButtonSmall(
                        icon = Icons.Default.Search,
                        label = "搜索",
                        tint = if (showSearchBar) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = { showSearchBar = !showSearchBar }
                    )
                    Box {
                        ActionButtonSmall(
                            icon = Icons.Default.MoreVert,
                            label = "更多",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = { showMoreMenu = true }
                        )
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("字号减小", fontSize = 12.sp) },
                                onClick = {
                                    fontSizeSp = (fontSizeSp - 1f).coerceAtLeast(9f)
                                    showMoreMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("字号增大", fontSize = 12.sp) },
                                onClick = {
                                    fontSizeSp = (fontSizeSp + 1f).coerceAtMost(32f)
                                    showMoreMenu = false
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("下载到下载目录", fontSize = 12.sp) },
                                leadingIcon = {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                enabled = codeText.isNotEmpty(),
                                onClick = {
                                    showMoreMenu = false
                                    downloadScript()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("分享文件", fontSize = 12.sp) },
                                leadingIcon = {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                enabled = codeText.isNotEmpty(),
                                onClick = {
                                    showMoreMenu = false
                                    shareScript()
                                }
                            )
                        }
                    }
                    ActionButtonSmall(
                        icon = if (isEditable || isSaving) Icons.Default.Save else Icons.Default.Edit,
                        label = when {
                            isSaving -> "保存中"
                            isEditable -> "保存"
                            else -> "编辑"
                        },
                        tint = MaterialTheme.colorScheme.primary,
                        enabled = !isSaving,
                        onClick = {
                            if (isEditable) {
                                onSave?.invoke(codeText)
                                isEditable = false
                            } else if (isLargeFile) {
                                showLargeFileEditWarning = true
                            } else {
                                isEditable = true
                            }
                        }
                    )
                }
            )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // 大文件流式虚拟化提示栏
            if (isLargeFile) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Speed,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "已启用流式浏览 (${String.format("%.2f", codeText.length / (1024f * 1024f))} MB, 共 $totalLines 行)",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            // 搜索操作栏 (具备高亮匹配计数与前后跳转)
            if (showSearchBar) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("搜索代码关键词...", fontSize = 11.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(20.dp)) {
                                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).height(44.dp),
                            shape = RoundedCornerShape(8.dp),
                            maxLines = 1,
                            textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                        )

                        // 匹配数量提示
                        val countText = when {
                            searchMatches.isNotEmpty() -> "${currentMatchIndex + 1}/${searchMatches.size}${if (searchMatches.size >= 500) "+" else ""}"
                            searchQuery.isNotEmpty() -> "0/0"
                            else -> ""
                        }
                        if (countText.isNotEmpty()) {
                            Text(
                                text = countText,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // 上一处匹配
                        IconButton(
                            onClick = {
                                if (searchMatches.isNotEmpty()) {
                                    currentMatchIndex = (currentMatchIndex - 1 + searchMatches.size) % searchMatches.size
                                    val targetOffset = searchMatches[currentMatchIndex]
                                    if (isEditable) {
                                        textFieldValue = textFieldValue.copy(
                                            selection = TextRange(targetOffset, targetOffset + searchQuery.length)
                                        )
                                    } else {
                                        val targetLine = lineOffsets.binarySearch(targetOffset).let { if (it < 0) -it - 1 else it }
                                        coroutineScope.launch {
                                            lazyListState.animateScrollToItem(minOf(targetLine, totalLines - 1))
                                        }
                                    }
                                }
                            },
                            enabled = searchMatches.isNotEmpty(),
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "上一个", modifier = Modifier.size(18.dp))
                        }

                        // 下一处匹配
                        IconButton(
                            onClick = {
                                if (searchMatches.isNotEmpty()) {
                                    currentMatchIndex = (currentMatchIndex + 1) % searchMatches.size
                                    val targetOffset = searchMatches[currentMatchIndex]
                                    if (isEditable) {
                                        textFieldValue = textFieldValue.copy(
                                            selection = TextRange(targetOffset, targetOffset + searchQuery.length)
                                        )
                                    } else {
                                        val targetLine = lineOffsets.binarySearch(targetOffset).let { if (it < 0) -it - 1 else it }
                                        coroutineScope.launch {
                                            lazyListState.animateScrollToItem(minOf(targetLine, totalLines - 1))
                                        }
                                    }
                                }
                            },
                            enabled = searchMatches.isNotEmpty(),
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "下一个", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // 核心代码浏览/编辑区域
            if (!isEditable) {
                // 虚拟化按需渲染，零 OOM 风险，11MB/50MB 文件秒开秒滑
                val lineNumWidth = remember(totalLines) {
                    maxOf(40, (totalLines.toString().length * 8 + 18)).dp
                }
                val horizontalScrollState = rememberScrollState()

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.size >= 2) {
                                        val zoom = event.calculateZoom()
                                        if (zoom != 1f) {
                                            val newSize = (fontSizeSp * zoom).coerceIn(9f, 32f)
                                            if (kotlin.math.abs(newSize - fontSizeSp) > 0.05f) {
                                                fontSizeSp = newSize
                                            }
                                            event.changes.forEach {
                                                if (it.positionChanged()) {
                                                    it.consume()
                                                }
                                            }
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                ) {
                    if (codeText.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            if (loadError != null) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        "加载失败: $loadError",
                                        fontSize = fontSizeSp.sp,
                                        color = MaterialTheme.colorScheme.error,
                                        textAlign = TextAlign.Center
                                    )
                                    if (onRetry != null) {
                                        OutlinedButton(onClick = onRetry) {
                                            Text("重试")
                                        }
                                    }
                                }
                            } else if (isLoading) {
                                Text(
                                    "正在读取脚本内容...",
                                    fontSize = fontSizeSp.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Text(
                                    "文件内容为空，点击右上角「编辑」开始编写",
                                    fontSize = fontSizeSp.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        SelectionContainer {
                            LazyColumn(
                                state = lazyListState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .horizontalScroll(horizontalScrollState)
                            ) {
                                items(totalLines) { lineIdx ->
                                    val start = if (lineIdx == 0) 0 else lineOffsets[lineIdx - 1] + 1
                                    val end = if (lineIdx < lineOffsets.size) lineOffsets[lineIdx] else codeText.length
                                    val lineStr = if (start <= end && start < codeText.length) {
                                        codeText.substring(start, minOf(end, codeText.length)).trimEnd('\r')
                                    } else ""

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 1.dp)
                                    ) {
                                        DisableSelection {
                                            Text(
                                                text = "${lineIdx + 1}",
                                                modifier = Modifier
                                                    .width(lineNumWidth)
                                                    .padding(end = 8.dp),
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = fontSizeSp.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                                textAlign = TextAlign.End
                                            )
                                        }
                                        Text(
                                            text = lineStr.ifEmpty { " " },
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = fontSizeSp.sp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // 编辑模式
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    // 行号栏 (仅在行数 <= 1000 时渲染，避免过度创建 Node 触发 OOM)
                    if (totalLines <= 1000) {
                        Column(
                            modifier = Modifier
                                .width(38.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            for (i in 1..maxOf(totalLines, 1)) {
                                Text(
                                    text = "$i",
                                    fontSize = fontSizeSp.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                )
                            }
                        }
                    }

                    TextField(
                        value = textFieldValue,
                        onValueChange = { textFieldValue = it },
                        readOnly = false,
                        visualTransformation = syntaxTransformation,
                        placeholder = {
                            if (codeText.isEmpty()) {
                                Text("请输入或粘贴脚本代码...", fontSize = fontSizeSp.sp, fontFamily = FontFamily.Monospace)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        textStyle = LocalTextStyle.current.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = fontSizeSp.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                }
            }
        }
    }

    if (showLargeFileEditWarning) {
        AlertDialog(
            onDismissRequest = { showLargeFileEditWarning = false },
            title = { Text("文件过大", fontSize = 15.sp) },
            text = {
                Text(
                    "当前脚本 ${String.format("%.2f", codeText.length / (1024f * 1024f))} MB（共 $totalLines 行）。\n\n移动端全量编辑可能卡顿或占用大量内存，建议优先流式浏览或在桌面端编辑。是否仍要切换为编辑模式？",
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showLargeFileEditWarning = false
                        isEditable = true
                    }
                ) {
                    Text("仍要编辑")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLargeFileEditWarning = false }) { Text("取消") }
            }
        )
    }

    // 从代码编辑器一键添加为定时任务弹窗
    if (showAddToTaskDialog) {
        // parseScriptComment 返回 Pair(名字, cron)，勿反解构
        val (parsedName, parsedCron) = remember(codeText) {
            parseScriptComment(codeText, scriptName.substringAfterLast('/'))
        }
        var taskName by remember { mutableStateOf(parsedName) }
        var taskCommand by remember { mutableStateOf("task $scriptName") }
        var taskSchedule by remember { mutableStateOf(parsedCron) }

        val cronDesc = remember(taskSchedule) {
            CronExpressionDescriber.describe(taskSchedule)
        }

        AlertDialog(
            onDismissRequest = { showAddToTaskDialog = false },
            title = { Text("添加任务", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("从当前脚本创建定时任务：", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = taskName,
                        onValueChange = { taskName = it },
                        label = { Text("任务名称", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = taskCommand,
                        onValueChange = { taskCommand = it },
                        label = { Text("执行命令", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = taskSchedule,
                        onValueChange = { taskSchedule = it },
                        label = { Text("定时规则 (Cron)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (cronDesc.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(cronDesc, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (taskName.isNotBlank() && taskCommand.isNotBlank()) {
                            onAddToTask?.invoke(taskName, taskCommand, taskSchedule)
                            Toast.makeText(context, "已成功添加任务 [$taskName]", Toast.LENGTH_SHORT).show()
                            showAddToTaskDialog = false
                        }
                    },
                    enabled = taskName.isNotBlank() && taskCommand.isNotBlank()
                ) {
                    Text("确认添加")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddToTaskDialog = false }) { Text("取消") }
            }
        )
    }
}

/** 写入系统下载目录（Android 10+ 分区存储，无需存储权限） */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
private fun saveScriptToDownloads(context: Context, fileName: String, content: String): String {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, scriptMimeType(fileName))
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

private fun scriptMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
    "js" -> "application/javascript"
    "py" -> "text/x-python"
    "sh" -> "text/x-shellscript"
    "json" -> "application/json"
    "txt", "md", "log" -> "text/plain"
    else -> "application/octet-stream"
}
