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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.content.FileProvider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.CodeSearchBar
import com.panel.app.ui.components.SORA_MAX_SYNTAX_CHARS
import com.panel.app.ui.components.SoraCodeEditor
import com.panel.app.ui.components.SoraEditorHandle
import com.panel.app.ui.components.isDarkSurface
import com.panel.app.ui.viewmodel.MainViewModel
import com.panel.app.util.CronExpressionDescriber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 编辑模式硬上限：超过后只允许查看，避免 TextField 全量布局导致 OOM */
private const val MAX_EDITABLE_CHARS = 2 * 1024 * 1024

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun StandaloneScriptEditorScreen(
    scriptName: String,
    initialContent: String = "",
    loadError: String? = null,
    isLoading: Boolean = false,
    isSaving: Boolean = false,
    onRetry: (() -> Unit)? = null,
    viewModel: MainViewModel? = null,
    onSave: ((String, (Boolean, String) -> Unit) -> Unit)? = null,
    onAddToTask: ((name: String, command: String, schedule: String) -> Unit)? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val viewerPrefs = remember { context.getSharedPreferences("script_viewer_prefs", Context.MODE_PRIVATE) }

    var searchQuery by remember { mutableStateOf("") }
    var fontSizeSp by remember { mutableFloatStateOf(12f) }
    var showSearchBar by remember { mutableStateOf(false) }
    var isEditable by remember { mutableStateOf(false) }
    var showAddToTaskDialog by remember { mutableStateOf(false) }
    var showLargeFileEditWarning by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var pendingSaveContent by remember { mutableStateOf<String?>(null) }
    var autoWrap by rememberSaveable {
        mutableStateOf(viewerPrefs.getBoolean("auto_wrap", true))
    }
    var lastSavedCode by remember { mutableStateOf(initialContent) }
    var showExitConfirm by remember { mutableStateOf(false) }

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

    // 外部加载内容；编辑中的真实内容通过 Sora 句柄按需读取，避免持续镜像大文本
    var codeText by remember { mutableStateOf(initialContent) }
    var editorHandle by remember { mutableStateOf<SoraEditorHandle?>(null) }
    var searchMatchCount by remember { mutableIntStateOf(0) }
    var searchMatchIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(initialContent) {
        if (initialContent.isNotEmpty() && initialContent != codeText) {
            codeText = initialContent
            lastSavedCode = initialContent
        }
    }

    fun currentCode(): String {
        val live = editorHandle?.currentText()
        return if (!live.isNullOrEmpty()) live else codeText
    }

    val isLargeFile = remember(codeText) { codeText.length > 256 * 1024 }
    val isTooLargeToEdit = remember(codeText) { codeText.length > MAX_EDITABLE_CHARS }
    val totalLines = remember(codeText) {
        if (codeText.isEmpty()) 1 else codeText.count { it == '\n' } + 1
    }

    fun hasUnsavedChanges(): Boolean = isEditable && currentCode() != lastSavedCode

    fun saveContent(content: String, onSuccess: (() -> Unit)? = null) {
        val save = onSave
        if (save == null) {
            Toast.makeText(context, "当前页面不支持保存", Toast.LENGTH_SHORT).show()
            return
        }
        save(content) { ok, message ->
            if (ok) {
                lastSavedCode = content
                isEditable = false
                onSuccess?.invoke()
            } else {
                Toast.makeText(
                    context,
                    "保存失败：${message.ifBlank { "未知错误" }}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** 退出统一入口：有改动或仍处于编辑模式时先弹二次确认，避免误触丢失编辑 */
    fun requestExit() {
        if (hasUnsavedChanges() || isEditable) {
            showExitConfirm = true
        } else {
            onBack()
        }
    }

    BackHandler { requestExit() }

    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

    fun downloadScript() {
        val content = currentCode()
        if (content.isEmpty()) return
        val fileName = scriptName.substringAfterLast('/')
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
            pendingSaveContent = content
            createDocLauncher.launch(fileName)
        }
    }

    fun shareScript() {
        val content = currentCode()
        if (content.isEmpty()) return
        val fileName = scriptName.substringAfterLast('/')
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

    val isDark = isDarkSurface(MaterialTheme.colorScheme.surface)

    Scaffold(
        topBar = {
            Column {
            TopAppBar(
                title = {
                    Text(
                        text = scriptName.substringAfterLast('/'),
                        modifier = Modifier.basicMarquee(
                            initialDelayMillis = 1500,
                            velocity = 24.dp
                        ),
                        fontSize = 14.sp,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = { requestExit() },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", modifier = Modifier.size(18.dp))
                    }
                },
                actions = {
                    // 图标动作保持紧凑，把顶栏宽度尽量留给文件名
                    CompactEditorAction(
                        icon = Icons.Default.ContentCopy,
                        label = "复制",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = {
                            clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(currentCode()))
                            Toast.makeText(context, "已复制全部内容", Toast.LENGTH_SHORT).show()
                        }
                    )
                    CompactEditorAction(
                        icon = Icons.Default.Search,
                        label = "搜索",
                        tint = if (showSearchBar) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = { showSearchBar = !showSearchBar }
                    )
                    Box {
                        CompactEditorAction(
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
                                text = { Text("添加到定时任务", fontSize = 12.sp) },
                                leadingIcon = {
                                    Icon(Icons.Default.AddAlarm, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    showMoreMenu = false
                                    showAddToTaskDialog = true
                                }
                            )
                            HorizontalDivider()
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
                            DropdownMenuItem(
                                text = { Text("自动换行：${if (autoWrap) "开" else "关"}", fontSize = 12.sp) },
                                onClick = {
                                    autoWrap = !autoWrap
                                    viewerPrefs.edit().putBoolean("auto_wrap", autoWrap).apply()
                                    showMoreMenu = false
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("下载", fontSize = 12.sp) },
                                leadingIcon = {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                enabled = codeText.isNotEmpty() || editorHandle != null,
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
                                enabled = codeText.isNotEmpty() || editorHandle != null,
                                onClick = {
                                    showMoreMenu = false
                                    shareScript()
                                }
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            if (isEditable) {
                                saveContent(currentCode())
                            } else if (isLargeFile) {
                                showLargeFileEditWarning = true
                            } else {
                                isEditable = true
                                editorHandle?.requestFocus()
                            }
                        },
                        enabled = !isSaving,
                        modifier = Modifier.height(30.dp),
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(
                            imageVector = if (isEditable || isSaving) Icons.Default.Save else Icons.Default.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = when {
                                isSaving -> "保存中"
                                isEditable -> "保存"
                                else -> "编辑"
                            },
                            fontSize = 11.sp
                        )
                    }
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
                            text = "已启用流式浏览 (${String.format("%.2f", codeText.length / (1024f * 1024f))} MB, 共 $totalLines 行)" +
                                buildString {
                                    if (codeText.length > SORA_MAX_SYNTAX_CHARS) append(" · 大文件纯文本模式")
                                    if (isTooLargeToEdit) append(" · 超过 2MB 仅支持查看")
                                },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            // 搜索操作栏：Sora 负责搜索与高亮，这里只做计数和前后跳转
            if (showSearchBar) {
                CodeSearchBar(
                    query = searchQuery,
                    onQueryChange = {
                        searchQuery = it
                        searchMatchCount = 0
                        searchMatchIndex = -1
                    },
                    matchCount = searchMatchCount,
                    activeIndex = searchMatchIndex.coerceAtLeast(0),
                    statusText = "",
                    onPrev = {
                        editorHandle?.let {
                            searchMatchIndex = it.previousSearch()
                            searchMatchCount = it.matchCount()
                        }
                    },
                    onNext = {
                        editorHandle?.let {
                            searchMatchIndex = it.nextSearch()
                            searchMatchCount = it.matchCount()
                        }
                    },
                    onClose = {
                        showSearchBar = false
                        searchQuery = ""
                        searchMatchCount = 0
                        searchMatchIndex = -1
                    }
                )
            }

            // 核心代码浏览/编辑区域：Sora Editor 负责虚拟化渲染、行号、自动换行与搜索高亮
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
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
                    SoraCodeEditor(
                        content = codeText,
                        fileName = scriptName,
                        editable = isEditable,
                        wordWrap = autoWrap,
                        fontSizeSp = fontSizeSp.toInt(),
                        isDark = isDark,
                        searchQuery = searchQuery,
                        modifier = Modifier.fillMaxSize(),
                        onReady = { handle ->
                            editorHandle = handle
                            if (isEditable) handle.requestFocus()
                        },
                        onSearchState = { count, index ->
                            searchMatchCount = count
                            searchMatchIndex = index
                        }
                    )
                }
            }
        }
    }

    if (showExitConfirm) {
        val dirty = hasUnsavedChanges()
        AlertDialog(
            onDismissRequest = { showExitConfirm = false },
            title = { Text(if (dirty) "未保存的修改" else "退出编辑", fontSize = 15.sp) },
            text = {
                Text(
                    if (dirty) {
                        "$scriptName 有未保存的修改，直接退出将丢失这些内容。"
                    } else {
                        "当前处于编辑模式，退出后将结束本次编辑。"
                    },
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                if (dirty) {
                    if (onSave != null) {
                        TextButton(onClick = {
                            showExitConfirm = false
                            saveContent(currentCode()) { onBack() }
                        }) { Text("保存并退出") }
                    } else {
                        TextButton(onClick = {
                            showExitConfirm = false
                            onBack()
                        }) { Text("放弃修改并退出", color = MaterialTheme.colorScheme.error) }
                    }
                } else {
                    TextButton(onClick = {
                        showExitConfirm = false
                        onBack()
                    }) { Text("退出") }
                }
            },
            dismissButton = {
                Row {
                    if (dirty && onSave != null) {
                        TextButton(onClick = {
                            showExitConfirm = false
                            onBack()
                        }) { Text("不保存", color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(onClick = { showExitConfirm = false }) { Text("取消") }
                }
            }
        )
    }

    if (showLargeFileEditWarning) {
        AlertDialog(
            onDismissRequest = { showLargeFileEditWarning = false },
            title = { Text("文件过大", fontSize = 15.sp) },
            text = {
                Text(
                    if (isTooLargeToEdit) {
                        "当前脚本 ${String.format("%.2f", codeText.length / (1024f * 1024f))} MB（共 $totalLines 行）。\n\n文件超过 2MB，为避免内存溢出，仅支持流式查看，请在桌面端编辑。"
                    } else {
                        "当前脚本 ${String.format("%.2f", codeText.length / (1024f * 1024f))} MB（共 $totalLines 行）。\n\n移动端全量编辑可能卡顿或占用大量内存，建议优先流式浏览或在桌面端编辑。是否仍要切换为编辑模式？"
                    },
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                if (isTooLargeToEdit) {
                    TextButton(onClick = { showLargeFileEditWarning = false }) { Text("知道了") }
                } else {
                    Button(
                        onClick = {
                            showLargeFileEditWarning = false
                            isEditable = true
                            editorHandle?.requestFocus()
                        }
                    ) {
                        Text("仍要编辑")
                    }
                }
            },
            dismissButton = {
                if (!isTooLargeToEdit) {
                    TextButton(onClick = { showLargeFileEditWarning = false }) { Text("取消") }
                }
            }
        )
    }

    // 从代码编辑器一键添加为定时任务弹窗
    if (showAddToTaskDialog) {
        // parseScriptComment 返回 Pair(名字, cron)，勿反解构
        val dialogCode = currentCode()
        val (parsedName, parsedCron) = remember(dialogCode) {
            parseScriptComment(dialogCode, scriptName.substringAfterLast('/'))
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

/** 紧凑顶栏动作：图标 + 下方小字，避免只剩图标看不出用途 */
@Composable
private fun CompactEditorAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tint else tint.copy(alpha = 0.4f),
            modifier = Modifier.size(17.dp)
        )
        Text(
            text = label,
            fontSize = 8.sp,
            lineHeight = 9.sp,
            maxLines = 1,
            color = if (enabled) tint else tint.copy(alpha = 0.4f)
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
