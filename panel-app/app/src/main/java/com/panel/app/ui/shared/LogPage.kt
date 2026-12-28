package com.panel.app.ui.shared

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.panel.app.ui.components.VerticalScrollbar
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.ActionButtonSmall
import kotlinx.coroutines.launch

/**
 * 日志页共享实现：远程面板日志与本地运行控制台共用同一套搜索、字号缩放、
 * 跟随滚动、复制/分享/下载入口与日志渲染，数据流由宿主各自提供。
 */
data class LogLineUi(
    val text: String,
    /** 本地控制台的 HH:mm:ss 时间列；远程日志为空，改用行号 */
    val time: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogPage(
    title: String,
    subtitle: String,
    lines: List<LogLineUi>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    isFollowing: Boolean = true,
    onToggleFollowing: () -> Unit = {},
    onRefresh: (() -> Unit)? = null,
    emptyText: String = "暂无日志输出",
    truncatedNotice: String? = null,
    header: (@Composable () -> Unit)? = null,
    topBarActions: (@Composable RowScope.() -> Unit)? = null,
    onCopyAll: ((List<String>) -> Unit)? = null,
    onShareAll: ((List<String>) -> Unit)? = null,
    onDownload: (() -> Unit)? = null,
    searchPlaceholder: String = "搜索日志内容（双指缩放字号）",
    showLineNumbers: Boolean = true,
    autoScrollEnabled: Boolean = true
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val prefs = remember { context.getSharedPreferences("log_viewer_prefs", android.content.Context.MODE_PRIVATE) }
    var fontSizeSp by remember { mutableFloatStateOf(prefs.getFloat("font_size", 11f)) }
    var menuOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val filtered = remember(lines, searchQuery) {
        if (searchQuery.isBlank()) lines.mapIndexed { idx, line -> idx to line }
        else lines.mapIndexedNotNull { idx, line ->
            if (line.text.contains(searchQuery, ignoreCase = true)) idx to line else null
        }
    }
    val matchCount = remember(searchQuery, lines) {
        if (searchQuery.isBlank()) 0 else lines.count { it.text.contains(searchQuery, ignoreCase = true) }
    }

    fun updateFontSize(newSize: Float) {
        val clamped = newSize.coerceIn(8f, 22f)
        fontSizeSp = clamped
        prefs.edit().putFloat("font_size", clamped).apply()
    }

    LaunchedEffect(filtered.size, autoScrollEnabled, isFollowing, searchQuery) {
        if (autoScrollEnabled && isFollowing && filtered.isNotEmpty()) {
            // 流式追加频繁，直接定位到最后一行再补齐换行高度，避免动画排队
            listState.scrollToItem(filtered.size - 1)
            listState.dispatchRawDelta(Float.MAX_VALUE)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Column {
                        Text(
                            text = title,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Clip,
                            // 文件名过长时横向滚动完整展示
                            modifier = Modifier.basicMarquee(
                                iterations = Int.MAX_VALUE,
                                initialDelayMillis = 1200,
                                repeatDelayMillis = 2000
                            ),
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Clip,
                                // 日志名称/路径同样滚动展示
                                modifier = Modifier.basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    initialDelayMillis = 1200,
                                    repeatDelayMillis = 2000
                                )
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
                    topBarActions?.invoke(this)
                    ActionButtonSmall(
                        icon = Icons.Default.VerticalAlignBottom,
                        label = "滚动",
                        tint = if (isFollowing) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = onToggleFollowing
                    )
                    ActionButtonSmall(
                        icon = if (searchOpen) Icons.Default.Clear else Icons.Default.Search,
                        label = if (searchOpen) "关闭" else "搜索",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = {
                            searchOpen = !searchOpen
                            if (!searchOpen) searchQuery = ""
                        }
                    )
                    if (onRefresh != null) {
                        ActionButtonSmall(
                            icon = Icons.Default.Refresh,
                            label = "刷新",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = onRefresh
                        )
                    }
                    if (onCopyAll != null || onShareAll != null || onDownload != null) {
                        Box {
                            ActionButtonSmall(
                                icon = Icons.Default.MoreVert,
                                label = "更多",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                onClick = { menuOpen = true }
                            )
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (onCopyAll != null) {
                                    DropdownMenuItem(
                                        text = { Text("复制日志", fontSize = 12.sp) },
                                        leadingIcon = {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                        },
                                        enabled = filtered.isNotEmpty(),
                                        onClick = {
                                            menuOpen = false
                                            onCopyAll(filtered.map { it.second.text })
                                        }
                                    )
                                }
                                if (onShareAll != null) {
                                    DropdownMenuItem(
                                        text = { Text("分享日志", fontSize = 12.sp) },
                                        leadingIcon = {
                                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                        },
                                        enabled = filtered.isNotEmpty(),
                                        onClick = {
                                            menuOpen = false
                                            onShareAll(filtered.map { it.second.text })
                                        }
                                    )
                                }
                                if (onDownload != null) {
                                    DropdownMenuItem(
                                        text = { Text("下载日志", fontSize = 12.sp) },
                                        leadingIcon = {
                                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                        },
                                        enabled = filtered.isNotEmpty(),
                                        onClick = {
                                            menuOpen = false
                                            onDownload()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.surface)
        ) {
            header?.invoke()

            if (searchOpen) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(searchPlaceholder, fontSize = 11.sp) },
                    singleLine = true,
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Text(
                                        "$matchCount 处",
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

            if (truncatedNotice != null) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = truncatedNotice,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
            }

            Crossfade(
                targetState = when {
                    isLoading -> 0
                    filtered.isEmpty() -> 1
                    else -> 2
                },
                animationSpec = tween(180),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                label = "log_content"
            ) { state ->
                when (state) {
                    0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(12.dp))
                            Text("正在读取运行日志...", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        }
                    }
                    1 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (searchQuery.isNotBlank()) "没有匹配的日志" else emptyText,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp
                        )
                    }
                    else -> Row(Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            SelectionContainer(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(Unit) {
                                        detectTransformGestures { _, _, zoom, _ ->
                                            if (kotlin.math.abs(zoom - 1f) > 0.02f) updateFontSize(fontSizeSp * zoom)
                                        }
                                    }
                            ) {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    state = listState,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    itemsIndexed(filtered, key = { _, item -> item.first }) { _, item ->
                                        val originalIndex = item.first
                                        val line = item.second
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 1.dp)
                                        ) {
                                            if (line.time != null) {
                                                // 时间列只做展示：移出选择范围，自由复制只带走日志正文
                                                DisableSelection {
                                                    Text(
                                                        line.time,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = maxOf(8f, fontSizeSp - 1f).sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                                        modifier = Modifier
                                                            .width(58.dp)
                                                            .clearAndSetSemantics { }
                                                    )
                                                }
                                            } else if (showLineNumbers) {
                                                // 行号列同理，避免复制结果混入序号
                                                DisableSelection {
                                                    Text(
                                                        "${originalIndex + 1}".padStart(4, ' '),
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = maxOf(8f, fontSizeSp - 1f).sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                                        modifier = Modifier
                                                            .width(36.dp)
                                                            .clearAndSetSemantics { }
                                                    )
                                                }
                                            }
                                            Text(
                                                text = highlight(line.text, searchQuery),
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = fontSizeSp.sp,
                                                color = when {
                                                    line.text.contains("error", true) || line.text.contains("failed", true) ->
                                                        MaterialTheme.colorScheme.error
                                                    line.text.contains("success", true) || line.text.contains("done", true) ->
                                                        MaterialTheme.colorScheme.primary
                                                    line.text.contains("warn", true) -> MaterialTheme.colorScheme.tertiary
                                                    else -> MaterialTheme.colorScheme.onSurface
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(bottom = 16.dp, end = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                SmallFloatingActionButton(
                                    onClick = { scope.launch { listState.animateScrollToItem(0) } },
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        Icons.Default.KeyboardArrowUp,
                                        contentDescription = "回到顶部",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                SmallFloatingActionButton(
                                    onClick = {
                                        scope.launch {
                                            if (filtered.isNotEmpty()) {
                                                listState.animateScrollToItem(filtered.size - 1)
                                            }
                                        }
                                    },
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        Icons.Default.KeyboardArrowDown,
                                        contentDescription = "滚到底部",
                                        modifier = Modifier.size(20.dp)
                                    )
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
    }
}

private fun highlight(text: String, query: String) = buildAnnotatedString {
    if (query.isBlank()) {
        append(text)
        return@buildAnnotatedString
    }
    val lower = text.lowercase()
    val target = query.lowercase()
    var start = 0
    while (true) {
        val index = lower.indexOf(target, start)
        if (index < 0) break
        append(text.substring(start, index))
        pushStyle(
            SpanStyle(
                background = androidx.compose.ui.graphics.Color(0x66FFC107),
                fontWeight = FontWeight.Bold
            )
        )
        append(text.substring(index, index + query.length))
        pop()
        start = index + query.length
    }
    append(text.substring(start))
}
