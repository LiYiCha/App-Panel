package com.panel.app.ui.shared

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.panel.app.ui.components.VerticalScrollbar
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.panel.app.ui.components.SearchPillField
import com.panel.app.ui.components.StatusBadge
import com.panel.app.ui.components.StatusTone

/**
 * 环境变量页共享实现：远程面板与本地模式共用搜索、批量栏、可拖拽排序的变量卡。
 * 数据来源差异收敛到 [EnvListItem]；编辑/导入/导出等弹窗仍由各宿主负责。
 */
data class EnvListItem(
    val id: String,
    val name: String,
    val value: String,
    val remarks: String = "",
    val enabled: Boolean = true,
    val secret: Boolean = false,
    val pinned: Boolean = false,
    val selected: Boolean = false
)

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun EnvListPage(
    items: List<EnvListItem>,
    batchMode: Boolean,
    selectedIds: Set<String>,
    onSelect: (String) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onCopy: (EnvListItem) -> Unit,
    onEdit: (EnvListItem) -> Unit,
    onSubEdit: (EnvListItem) -> Unit,
    onPin: (EnvListItem) -> Unit,
    onDelete: (EnvListItem) -> Unit,
    onMove: (id: String, from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    emptyText: String = "暂无环境变量",
    searchPlaceholder: String = "搜索变量名称或备注...",
    revealedIds: Set<String> = emptySet(),
    onToggleReveal: (String) -> Unit = {},
    showPinAction: Boolean = true,
    onBatchEnable: (List<String>) -> Unit = {},
    onBatchDisable: (List<String>) -> Unit = {},
    onBatchDelete: (List<String>) -> Unit = {},
    onBatchExport: ((List<String>) -> Unit)? = null
) {
    var searchQuery by remember { mutableStateOf("") }
    var ordered by remember { mutableStateOf(items) }
    val listState = rememberLazyListState()
    var draggingIndex by remember { mutableIntStateOf(-1) }
    var draggingOffset by remember { mutableFloatStateOf(0f) }
    var initialIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(items) {
        if (draggingIndex < 0) ordered = items
    }

    val filtered = remember(ordered, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) ordered else ordered.filter {
            it.name.contains(q, true) || it.value.contains(q, true) || it.remarks.contains(q, true)
        }
    }
    val selectedItems = remember(items, selectedIds) { items.filter { it.id in selectedIds } }
    val allSelected = filtered.isNotEmpty() && filtered.all { it.id in selectedIds }

    Column(modifier = modifier.fillMaxSize()) {
        SearchPillField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = searchPlaceholder,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))

        if (batchMode) {
            EnvBatchBar(
                selectedCount = selectedItems.size,
                allSelected = allSelected,
                ids = selectedItems.map { it.id },
                onSelectAll = onSelectAll,
                onBatchEnable = onBatchEnable,
                onBatchDisable = onBatchDisable,
                onBatchDelete = onBatchDelete,
                onBatchExport = onBatchExport
            )
            Spacer(Modifier.height(4.dp))
        }

        Box(modifier = Modifier.weight(1f)) {
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize()
            ) {
                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(top = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (searchQuery.isBlank()) emptyText else "没有匹配的变量",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                if (searchQuery.isBlank()) "变量会在任务运行时注入" else "换个关键词试试",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Row(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        itemsIndexed(filtered, key = { _, env -> env.id }) { index, env ->
                            val isDragging = draggingIndex == index
                            val dragModifier = if (batchMode) Modifier else Modifier.pointerInput(Unit) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        val idx = ordered.indexOfFirst { it.id == env.id }
                                        if (idx >= 0) {
                                            initialIndex = idx
                                            draggingIndex = idx
                                            draggingOffset = 0f
                                        }
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        draggingOffset += dragAmount.y
                                        val currentIdx = draggingIndex
                                        if (currentIdx < 0) return@detectDragGesturesAfterLongPress
                                        val itemHeight = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.index == currentIdx }?.size?.toFloat() ?: 110f
                                        if (
                                            draggingOffset > itemHeight * 0.6f &&
                                            currentIdx < ordered.lastIndex &&
                                            ordered[currentIdx].pinned == ordered[currentIdx + 1].pinned
                                        ) {
                                            val mutable = ordered.toMutableList()
                                            java.util.Collections.swap(mutable, currentIdx, currentIdx + 1)
                                            ordered = mutable
                                            draggingIndex = currentIdx + 1
                                            draggingOffset -= itemHeight
                                        } else if (
                                            draggingOffset < -itemHeight * 0.6f &&
                                            currentIdx > 0 &&
                                            ordered[currentIdx].pinned == ordered[currentIdx - 1].pinned
                                        ) {
                                            val mutable = ordered.toMutableList()
                                            java.util.Collections.swap(mutable, currentIdx, currentIdx - 1)
                                            ordered = mutable
                                            draggingIndex = currentIdx - 1
                                            draggingOffset += itemHeight
                                        }
                                    },
                                    onDragEnd = {
                                        val from = initialIndex
                                        val to = draggingIndex
                                        val movedId = ordered.getOrNull(to)?.id
                                        draggingIndex = -1
                                        draggingOffset = 0f
                                        initialIndex = -1
                                        if (from >= 0 && to >= 0 && from != to && movedId != null) {
                                            onMove(movedId, from, to)
                                        }
                                    },
                                    onDragCancel = {
                                        draggingIndex = -1
                                        draggingOffset = 0f
                                        initialIndex = -1
                                    }
                                )
                            }
                            EnvRowCard(
                                env = env,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .zIndex(if (isDragging) 10f else 0f)
                                    .graphicsLayer {
                                        if (isDragging) {
                                            translationY = draggingOffset
                                            shadowElevation = 12f
                                        }
                                    },
                                dragModifier = dragModifier,
                                isBatchMode = batchMode,
                                isDragging = isDragging,
                                revealed = env.id in revealedIds,
                                onSelect = { onSelect(env.id) },
                                onToggleEnable = { onToggleEnabled(env.id, it) },
                                onToggleReveal = { onToggleReveal(env.id) },
                                onCopy = { onCopy(env) },
                                onEdit = { onEdit(env) },
                                onSubEdit = { onSubEdit(env) },
                                onPin = { onPin(env) },
                                onDelete = { onDelete(env) },
                                showPinAction = showPinAction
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

@Composable
private fun EnvBatchBar(
    selectedCount: Int,
    allSelected: Boolean,
    ids: List<String>,
    onSelectAll: (Boolean) -> Unit,
    onBatchEnable: (List<String>) -> Unit,
    onBatchDisable: (List<String>) -> Unit,
    onBatchDelete: (List<String>) -> Unit,
    onBatchExport: ((List<String>) -> Unit)?
) {
    val enabled = ids.isNotEmpty()
    val disabledTint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = allSelected,
                    onCheckedChange = onSelectAll,
                    modifier = Modifier.size(28.dp)
                )
                Text(
                    if (selectedCount == 0) "全选" else "已选 $selectedCount",
                    fontSize = 11.sp,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = { onBatchEnable(ids) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = "启用",
                        tint = if (enabled) MaterialTheme.colorScheme.primary else disabledTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { onBatchDisable(ids) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Block,
                        contentDescription = "禁用",
                        tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else disabledTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (onBatchExport != null) {
                    IconButton(onClick = { onBatchExport(ids) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Download,
                            contentDescription = "导出 JSON",
                            tint = if (enabled) MaterialTheme.colorScheme.primary else disabledTint,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(onClick = { onBatchDelete(ids) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "删除",
                        tint = if (enabled) MaterialTheme.colorScheme.error else disabledTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EnvRowCard(
    env: EnvListItem,
    modifier: Modifier = Modifier,
    dragModifier: Modifier = Modifier,
    isBatchMode: Boolean,
    isDragging: Boolean,
    revealed: Boolean,
    onSelect: () -> Unit,
    onToggleEnable: (Boolean) -> Unit,
    onToggleReveal: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onSubEdit: () -> Unit,
    onPin: () -> Unit,
    onDelete: () -> Unit,
    showPinAction: Boolean
) {
    var menuOpen by remember(env.id) { mutableStateOf(false) }
    Surface(
        modifier = modifier
            .then(if (isBatchMode) Modifier.clickable(onClick = onSelect) else Modifier)
            .border(
                width = if (isDragging) 2.dp else 0.8.dp,
                color = if (isDragging) MaterialTheme.colorScheme.primary
                else if (isBatchMode && env.selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(8.dp)
            ),
        shape = RoundedCornerShape(8.dp),
        color = if (isDragging) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        else MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(34.dp)
                    .background(
                        if (env.enabled) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
                        RoundedCornerShape(2.dp)
                    )
            )
            Spacer(Modifier.width(5.dp))
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .then(dragModifier),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.DragHandle,
                    contentDescription = "长按拖拽排序",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isBatchMode) 0.2f else 0.45f),
                    modifier = Modifier.size(13.dp)
                )
            }
            if (isBatchMode) {
                Checkbox(
                    checked = env.selected,
                    onCheckedChange = { onSelect() },
                    modifier = Modifier.padding(end = 4.dp).size(20.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        if (env.pinned) {
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = "已置顶",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                        Text(
                            text = env.name,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        StatusBadge(
                            text = if (env.enabled) "启用" else "已禁用",
                            tone = if (env.enabled) StatusTone.SECONDARY else StatusTone.NEUTRAL,
                            icon = if (env.enabled) Icons.Default.CheckCircle else Icons.Default.Block
                        )
                        if (env.secret) {
                            StatusBadge(text = "密钥", tone = StatusTone.TERTIARY)
                        }
                        if (env.remarks.isNotBlank()) {
                            Text(
                                "(${env.remarks})",
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                            )
                        }
                    }
                    if (!isBatchMode) {
                        Switch(
                            checked = env.enabled,
                            onCheckedChange = onToggleEnable,
                            modifier = Modifier.scale(0.7f).height(24.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (env.secret && !revealed) "••••••••" else env.value.trimStart('=').ifEmpty { "(空值)" },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    if (env.secret) {
                        IconButton(onClick = onToggleReveal, modifier = Modifier.size(26.dp)) {
                            Icon(
                                if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (revealed) "隐藏值" else "显示值",
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EnvActionIcon(Icons.Default.Tune, "分段", MaterialTheme.colorScheme.primary, onSubEdit)
                        Box {
                            EnvActionIcon(Icons.Default.MoreVert, "更多", MaterialTheme.colorScheme.onSurfaceVariant) {
                                menuOpen = true
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("复制值", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    onClick = {
                                        menuOpen = false
                                        onCopy()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("编辑", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    onClick = {
                                        menuOpen = false
                                        onEdit()
                                    }
                                )
                                if (showPinAction && !isBatchMode) {
                                    DropdownMenuItem(
                                        text = { Text(if (env.pinned) "取消置顶" else "置顶", fontSize = 12.sp) },
                                        leadingIcon = {
                                            Icon(
                                                if (env.pinned) Icons.Default.Pin else Icons.Default.PushPin,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            onPin()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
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
        }
    }
}

@Composable
private fun EnvActionIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = Modifier.size(26.dp)) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(15.dp), tint = tint)
    }
}
