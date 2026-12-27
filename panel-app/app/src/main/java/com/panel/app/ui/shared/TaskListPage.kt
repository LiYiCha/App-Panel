package com.panel.app.ui.shared

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.SearchPillField
import com.panel.app.ui.components.StatusBadge
import com.panel.app.ui.components.StatusTone
import com.panel.app.ui.components.VerticalScrollbar
import com.panel.app.ui.components.debouncedClickable
import com.panel.app.ui.viewmodel.RunningAnimStyle
import com.panel.app.ui.viewmodel.RunningCardAnimConfig
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 任务页共享实现：远程面板与本地模式都走这里。
 * 页面只认 [TaskListItem] + 回调，不关心数据来自 MainViewModel 还是 LocalScriptKit。
 */

enum class TaskSortType(val label: String) {
    DEFAULT("默认排序"),
    NAME_ASC("名称 A-Z"),
    NAME_DESC("名称 Z-A"),
    NEXT_RUN("下次运行"),
    LAST_RUN("上次运行"),
    STATUS("运行状态")
}

/**
 * 任务卡/列表项的统一模型。
 * 远程把 UnifiedTask 映射过来；本地把 LocalTask + 最近运行记录映射过来。
 */
data class TaskListItem(
    val id: String,
    val name: String,
    val command: String,
    val schedule: String,
    val isRunning: Boolean = false,
    val isDisabled: Boolean = false,
    val isPinned: Boolean = false,
    val isQueued: Boolean = false,
    /** 覆盖默认状态徽章（本地用最近一次运行结果：成功/失败/从未运行） */
    val statusText: String? = null,
    val statusTone: StatusTone? = null,
    /** 卡片右上角时间文案，如「今天 12:30」「3 分钟前」 */
    val lastRunText: String? = null,
    /** 上次运行耗时，共享层统一格式化 */
    val durationSeconds: Long? = null,
    /** 脚本大小等附加徽章 */
    val scriptSize: String? = null,
    /** Cron 中文解读，追加在表达式后 */
    val scheduleDescription: String? = null,
    /** 下次运行时间文案，追加在 Cron 行 */
    val nextRunText: String? = null,
    /** 附加信息（参数个数、通知状态等），追加在底部小字行 */
    val metaText: String? = null,
    /** 告警文案（脚本缺失等），以错误色展示 */
    val warningText: String? = null,
    val selected: Boolean = false,
    val labels: List<String> = emptyList()
)

/** 任务卡 ⋮ 菜单项（远程不需要，本地用于保留「最近日志/复制路径」等动作） */
data class TaskCardMenuItem(
    val label: String,
    val icon: ImageVector,
    val destructive: Boolean = false,
    val onClick: () -> Unit
)

/** 任务列表页共享内容：搜索 + 状态筛选 + 批量栏 + 列表（含右滑动作） */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TaskListPage(
    items: List<TaskListItem>,
    sortType: TaskSortType,
    batchMode: Boolean,
    selectedIds: Set<String>,
    onSelect: (String) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onOpenDetail: (String) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onTogglePin: (String) -> Unit,
    onRunOrStop: (String) -> Unit,
    onOpenLog: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit,
    onBatchRun: (List<String>) -> Unit,
    onBatchStop: (List<String>) -> Unit,
    onBatchEnable: (List<String>, Boolean) -> Unit,
    onBatchPin: (List<String>, Boolean) -> Unit,
    onBatchDelete: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    runningAnimConfig: RunningCardAnimConfig = RunningCardAnimConfig(),
    emptyText: String = "暂无定时任务",
    showSortMenu: Boolean = false,
    cardMenuItems: (TaskListItem) -> List<TaskCardMenuItem> = { emptyList() }
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf("all") }
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    var visibleCount by rememberSaveable { mutableIntStateOf(TASK_PAGE_SIZE) }
    // LazyListState.Saver 保存滚动位置；不要在
    // 任务详情返回时把首次恢复误判成“筛选条件变化”而强制滚回顶部。
    // 仅在当前列表实例内区分“首次进入”和筛选条件变化；不能保存该标志，
    // 否则从详情页返回时恢复为 true，又会把已恢复的滚动位置置顶。
    var filterStateInitialized by remember { mutableStateOf(false) }

    val searchFiltered = remember(items, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) items else items.filter {
            it.name.contains(q, true) || it.command.contains(q, true) ||
                it.schedule.contains(q, true) || it.scheduleDescription?.contains(q, true) == true
        }
    }
    val filtered = remember(searchFiltered, selectedFilter, sortType) {
        val byFilter = when (selectedFilter) {
            "running" -> searchFiltered.filter { it.isRunning }
            "pinned" -> searchFiltered.filter { it.isPinned }
            "enabled" -> searchFiltered.filter { !it.isDisabled }
            "disabled" -> searchFiltered.filter { it.isDisabled }
            else -> searchFiltered
        }
        sortTasks(byFilter, sortType)
    }
    val selectedItems = remember(items, selectedIds) { items.filter { it.id in selectedIds } }
    val allSelected = filtered.isNotEmpty() && filtered.all { it.id in selectedIds }

    LaunchedEffect(searchQuery, selectedFilter, sortType) {
        if (filterStateInitialized) {
            visibleCount = TASK_PAGE_SIZE
            listState.scrollToItem(0)
        } else {
            filterStateInitialized = true
        }
    }
    LaunchedEffect(filtered.size, listState) {
        androidx.compose.runtime.snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        }.collect { lastVisible ->
            if (visibleCount < filtered.size && lastVisible >= visibleCount - 6) {
                visibleCount = (visibleCount + TASK_PAGE_SIZE).coerceAtMost(filtered.size)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SearchPillField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = "搜索任务名称、执行命令或 Cron 规则..."
        )

        TaskFilterRow(
            source = searchFiltered,
            selectedFilter = selectedFilter,
            onSelectFilter = { selectedFilter = it }
        )

        if (batchMode && interactive) {
            TaskBatchBar(
                selectedCount = selectedItems.size,
                allSelected = allSelected,
                allPinned = selectedItems.isNotEmpty() && selectedItems.all { it.isPinned },
                ids = selectedItems.map { it.id },
                onSelectAll = onSelectAll,
                onBatchRun = onBatchRun,
                onBatchStop = onBatchStop,
                onBatchEnable = onBatchEnable,
                onBatchPin = onBatchPin,
                onBatchDelete = onBatchDelete
            )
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
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(44.dp)
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                if (isRefreshing) "正在刷新任务..." else emptyText,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    val pinned = remember(filtered) { filtered.filter { it.isPinned } }
                    val normal = remember(filtered) { filtered.filter { !it.isPinned } }
                    val showSections = selectedFilter == "all" && pinned.isNotEmpty() && normal.isNotEmpty()
                    val visiblePinned = remember(pinned, visibleCount) { pinned.take(visibleCount) }
                    val normalBudget = (visibleCount - visiblePinned.size).coerceAtLeast(0)
                    val visibleNormal = remember(normal, normalBudget) { normal.take(normalBudget) }

                    Row(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        if (showSections) {
                            item(key = "section_pinned_header") {
                                SectionHeader("置顶任务 (${pinned.size})", Icons.Default.PushPin, true)
                            }
                            items(visiblePinned, key = { it.id }) { task ->
                                SharedTaskCard(
                                    modifier = Modifier.animateItem(fadeInSpec = null),
                                    item = task,
                                    isBatchMode = batchMode,
                                    interactive = interactive,
                                    runningAnimConfig = runningAnimConfig,
                                    menuItems = cardMenuItems(task),
                                    onSelect = { onSelect(task.id) },
                                    onClick = { onOpenDetail(task.id) },
                                    onToggle = { onToggleEnabled(task.id, it) },
                                    onTogglePin = { onTogglePin(task.id) },
                                    onRunOrStop = { onRunOrStop(task.id) },
                                    onOpenLog = { onOpenLog(task.id) },
                                    onEdit = { onEdit(task.id) },
                                    onDelete = { onDelete(task.id) }
                                )
                            }
                            item(key = "section_normal_header") {
                                SectionHeader("常规任务 (${normal.size})", null, false)
                            }
                            items(visibleNormal, key = { it.id }) { task ->
                                SharedTaskCard(
                                    modifier = Modifier.animateItem(fadeInSpec = null),
                                    item = task,
                                    isBatchMode = batchMode,
                                    interactive = interactive,
                                    runningAnimConfig = runningAnimConfig,
                                    menuItems = cardMenuItems(task),
                                    onSelect = { onSelect(task.id) },
                                    onClick = { onOpenDetail(task.id) },
                                    onToggle = { onToggleEnabled(task.id, it) },
                                    onTogglePin = { onTogglePin(task.id) },
                                    onRunOrStop = { onRunOrStop(task.id) },
                                    onOpenLog = { onOpenLog(task.id) },
                                    onEdit = { onEdit(task.id) },
                                    onDelete = { onDelete(task.id) }
                                )
                            }
                        } else {
                            items(filtered.take(visibleCount), key = { it.id }) { task ->
                                SharedTaskCard(
                                    modifier = Modifier.animateItem(fadeInSpec = null),
                                    item = task,
                                    isBatchMode = batchMode,
                                    interactive = interactive,
                                    runningAnimConfig = runningAnimConfig,
                                    menuItems = cardMenuItems(task),
                                    onSelect = { onSelect(task.id) },
                                    onClick = { onOpenDetail(task.id) },
                                    onToggle = { onToggleEnabled(task.id, it) },
                                    onTogglePin = { onTogglePin(task.id) },
                                    onRunOrStop = { onRunOrStop(task.id) },
                                    onOpenLog = { onOpenLog(task.id) },
                                    onEdit = { onEdit(task.id) },
                                    onDelete = { onDelete(task.id) }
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

private fun sortTasks(list: List<TaskListItem>, sortType: TaskSortType): List<TaskListItem> = when (sortType) {
    TaskSortType.DEFAULT -> list.sortedWith(
        compareByDescending<TaskListItem> { it.isPinned }
            .thenByDescending { it.isRunning }
            .thenBy { it.isDisabled }
            .thenBy { it.name }
    )
    TaskSortType.NAME_ASC -> list.sortedWith(
        compareByDescending<TaskListItem> { it.isPinned }
            .thenByDescending { it.isRunning }
            .thenBy { it.name.lowercase() }
    )
    TaskSortType.NAME_DESC -> list.sortedWith(
        compareByDescending<TaskListItem> { it.isPinned }
            .thenByDescending { it.isRunning }
            .thenByDescending { it.name.lowercase() }
    )
    TaskSortType.NEXT_RUN -> list.sortedWith(
        compareByDescending<TaskListItem> { it.isPinned }
            .thenByDescending { it.isRunning }
            .thenBy { it.nextRunText.orEmpty().ifEmpty { "9999" } }
    )
    TaskSortType.LAST_RUN -> list.sortedWith(
        compareByDescending<TaskListItem> { it.isPinned }
            .thenByDescending { it.isRunning }
            .thenByDescending { it.lastRunText.orEmpty() }
    )
    TaskSortType.STATUS -> list.sortedWith(
        compareByDescending<TaskListItem> { it.isPinned }
            .thenByDescending { it.isRunning }
            .thenBy { it.isDisabled }
            .thenBy { it.name }
    )
}

@Composable
private fun SectionHeader(text: String, icon: ImageVector?, primary: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = if (primary) 2.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(12.dp)
            )
        }
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
            color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 状态筛选药丸行（全部 / 置顶 / 运行中 / 已启用 / 已禁用） */
@Composable
private fun TaskFilterRow(
    source: List<TaskListItem>,
    selectedFilter: String,
    onSelectFilter: (String) -> Unit
) {
    val totalCount = source.size
    val pinnedCount = source.count { it.isPinned }
    val runningCount = source.count { it.isRunning }
    val enabledCount = source.count { !it.isDisabled }
    val disabledCount = source.count { it.isDisabled }
    val pulseTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha = pulseTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(800), repeatMode = RepeatMode.Reverse),
        label = "pulseAlpha"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        TaskFilterPill(
            label = "全部 $totalCount",
            selected = selectedFilter == "all",
            color = MaterialTheme.colorScheme.primary,
            container = MaterialTheme.colorScheme.primaryContainer,
            onClick = { onSelectFilter("all") }
        )
        if (pinnedCount > 0 || selectedFilter == "pinned") {
            TaskFilterPill(
                label = "已置顶 $pinnedCount",
                selected = selectedFilter == "pinned",
                color = MaterialTheme.colorScheme.primary,
                container = MaterialTheme.colorScheme.primaryContainer,
                icon = Icons.Default.PushPin,
                onClick = { onSelectFilter(if (selectedFilter == "pinned") "all" else "pinned") }
            )
        }
        Surface(
            shape = RoundedCornerShape(50),
            color = when {
                selectedFilter == "running" -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f)
                runningCount > 0 -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.12f)
                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            },
            border = when {
                selectedFilter == "running" -> BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
                runningCount > 0 -> BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f))
                else -> null
            },
            modifier = Modifier.clickable {
                onSelectFilter(if (selectedFilter == "running") "all" else "running")
            }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (runningCount > 0) {
                    val dotColor = MaterialTheme.colorScheme.secondary
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .drawBehind { drawCircle(color = dotColor.copy(alpha = pulseAlpha.value)) }
                    )
                }
                Text(
                    text = "运行中 $runningCount",
                    fontSize = 11.sp,
                    fontWeight = if (selectedFilter == "running" || runningCount > 0) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selectedFilter == "running" || runningCount > 0) MaterialTheme.colorScheme.secondary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        TaskFilterPill(
            label = "已启用 $enabledCount",
            selected = selectedFilter == "enabled",
            color = MaterialTheme.colorScheme.primary,
            container = MaterialTheme.colorScheme.primaryContainer,
            onClick = { onSelectFilter(if (selectedFilter == "enabled") "all" else "enabled") }
        )
        TaskFilterPill(
            label = "已禁用 $disabledCount",
            selected = selectedFilter == "disabled",
            color = MaterialTheme.colorScheme.secondary,
            container = MaterialTheme.colorScheme.secondaryContainer,
            onClick = { onSelectFilter(if (selectedFilter == "disabled") "all" else "disabled") }
        )
    }
}

@Composable
private fun TaskFilterPill(
    label: String,
    selected: Boolean,
    color: Color,
    container: Color,
    icon: ImageVector? = null,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) container else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = if (selected) BorderStroke(1.dp, color.copy(alpha = 0.6f)) else null,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (icon == null) 8.dp else 7.dp, vertical = 3.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (selected) color else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(11.dp)
                )
            }
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) color else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 批量操作栏：运行/停止/启用/禁用/置顶/删除 */
@Composable
private fun TaskBatchBar(
    selectedCount: Int,
    allSelected: Boolean,
    allPinned: Boolean,
    ids: List<String>,
    onSelectAll: (Boolean) -> Unit,
    onBatchRun: (List<String>) -> Unit,
    onBatchStop: (List<String>) -> Unit,
    onBatchEnable: (List<String>, Boolean) -> Unit,
    onBatchPin: (List<String>, Boolean) -> Unit,
    onBatchDelete: (List<String>) -> Unit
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
                    text = if (selectedCount == 0) "全选" else "已选 $selectedCount",
                    fontSize = 11.sp,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = { onBatchRun(ids) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = "运行",
                        tint = if (enabled) MaterialTheme.colorScheme.primary else disabledTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { onBatchStop(ids) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Stop,
                        contentDescription = "停止",
                        tint = if (enabled) MaterialTheme.colorScheme.error else disabledTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { onBatchEnable(ids, true) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = "启用",
                        tint = if (enabled) MaterialTheme.colorScheme.primary else disabledTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { onBatchEnable(ids, false) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Block,
                        contentDescription = "禁用",
                        tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else disabledTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { onBatchPin(ids, !allPinned) }, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.PushPin,
                        contentDescription = if (allPinned) "取消置顶" else "置顶",
                        tint = if (enabled) {
                            if (allPinned) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                        } else disabledTint,
                        modifier = Modifier.size(18.dp)
                    )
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

private enum class TaskVisualState { Running, Queued, Disabled, Ready }

/** 任务卡：远程/本地共用的紧凑卡片，支持右滑快捷动作 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SharedTaskCard(
    item: TaskListItem,
    modifier: Modifier = Modifier,
    isBatchMode: Boolean = false,
    interactive: Boolean = true,
    runningAnimConfig: RunningCardAnimConfig = RunningCardAnimConfig(),
    menuItems: List<TaskCardMenuItem> = emptyList(),
    onSelect: () -> Unit = {},
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onTogglePin: () -> Unit,
    onRunOrStop: () -> Unit,
    onOpenLog: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val state = when {
        item.isRunning -> TaskVisualState.Running
        item.isDisabled -> TaskVisualState.Disabled
        item.isQueued -> TaskVisualState.Queued
        else -> TaskVisualState.Ready
    }
    val mutedAlpha = if (state == TaskVisualState.Disabled) 0.75f else 1f
    val cardAlpha = if (state == TaskVisualState.Disabled) 0.55f else 1f

    val showBorderAnim = state == TaskVisualState.Running && runningAnimConfig.enabled &&
        (runningAnimConfig.style == RunningAnimStyle.BORDER_AND_SHIMMER || runningAnimConfig.style == RunningAnimStyle.BORDER_ONLY)
    val showShimmerAnim = state == TaskVisualState.Running && runningAnimConfig.enabled &&
        (runningAnimConfig.style == RunningAnimStyle.BORDER_AND_SHIMMER || runningAnimConfig.style == RunningAnimStyle.SHIMMER_ONLY)
    val runningTransition = if (showBorderAnim || showShimmerAnim) {
        rememberInfiniteTransition(label = "task_running")
    } else null
    val maxIntensity = runningAnimConfig.intensity.coerceIn(0.35f, 1.0f)
    val minBorderAlpha = (maxIntensity * 0.28f).coerceAtLeast(0.12f)
    val runningBorderAlpha = runningTransition?.animateFloat(
        initialValue = minBorderAlpha,
        targetValue = maxIntensity,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = runningAnimConfig.speed.borderDurationMs, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "running_border_alpha"
    ) ?: remember { mutableFloatStateOf(0f) }
    val runningShimmerProgress = runningTransition?.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = runningAnimConfig.speed.shimmerDurationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "running_shimmer"
    ) ?: remember { mutableFloatStateOf(0f) }

    val swipeState = rememberTaskSwipeState()
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    val swipeActionsVisible by remember(swipeState) {
        derivedStateOf {
            runCatching {
                swipeState.requireOffset() < -0.5f ||
                    swipeState.currentValue != TaskSwipeValue.Closed ||
                    swipeState.targetValue != TaskSwipeValue.Closed
            }.getOrDefault(false)
        }
    }
    LaunchedEffect(item.id) {
        if (swipeState.currentValue != TaskSwipeValue.Closed) {
            swipeState.snapTo(TaskSwipeValue.Closed)
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        if (!isBatchMode && interactive && swipeActionsVisible) {
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                SwipeAction(
                    container = if (item.isRunning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                    content = if (item.isRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                    icon = if (item.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                    label = if (item.isRunning) "停止" else "运行",
                    onClick = {
                        onRunOrStop()
                        scope.launch { swipeState.animateTo(TaskSwipeValue.Closed) }
                    }
                )
                Spacer(Modifier.width(3.dp))
                SwipeAction(
                    container = if (item.isDisabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    content = if (item.isDisabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    icon = if (item.isDisabled) Icons.Default.CheckCircle else Icons.Default.Block,
                    label = if (item.isDisabled) "启用" else "禁用",
                    onClick = {
                        onToggle(item.isDisabled)
                        scope.launch { swipeState.animateTo(TaskSwipeValue.Closed) }
                    }
                )
                Spacer(Modifier.width(3.dp))
                SwipeAction(
                    container = if (item.isPinned) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    content = if (item.isPinned) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    icon = Icons.Default.PushPin,
                    label = if (item.isPinned) "取消" else "置顶",
                    onClick = {
                        onTogglePin()
                        scope.launch { swipeState.animateTo(TaskSwipeValue.Closed) }
                    }
                )
                Spacer(Modifier.width(3.dp))
                SwipeAction(
                    container = MaterialTheme.colorScheme.surfaceVariant,
                    content = MaterialTheme.colorScheme.onSurfaceVariant,
                    icon = Icons.Default.Edit,
                    label = "编辑",
                    onClick = {
                        scope.launch { swipeState.animateTo(TaskSwipeValue.Closed) }
                        onEdit()
                    }
                )
                Spacer(Modifier.width(3.dp))
                SwipeAction(
                    container = MaterialTheme.colorScheme.errorContainer,
                    content = MaterialTheme.colorScheme.error,
                    icon = Icons.Default.Delete,
                    label = "删除",
                    onClick = {
                        scope.launch { swipeState.animateTo(TaskSwipeValue.Closed) }
                        onDelete()
                    }
                )
            }
        }

        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (!isBatchMode && interactive) Modifier
                        .offset { IntOffset(swipeState.requireOffset().roundToInt(), 0) }
                        .anchoredDraggable(swipeState, Orientation.Horizontal)
                    else Modifier
                )
                .then(
                    if (showBorderAnim) {
                        val borderColor = MaterialTheme.colorScheme.primary
                        Modifier.drawWithContent {
                            drawContent()
                            val stroke = 1.dp.toPx()
                            drawRoundRect(
                                color = borderColor.copy(alpha = runningBorderAlpha.value),
                                topLeft = Offset(stroke / 2f, stroke / 2f),
                                size = Size(size.width - stroke, size.height - stroke),
                                cornerRadius = CornerRadius(10.dp.toPx() - stroke / 2f),
                                style = Stroke(width = stroke)
                            )
                        }
                    } else Modifier
                )
                .then(
                    if (interactive) {
                        Modifier.debouncedClickable(debounceMs = 400L) {
                            when {
                                !isBatchMode && (swipeState.currentValue != TaskSwipeValue.Closed || swipeState.targetValue != TaskSwipeValue.Closed) ->
                                    scope.launch { swipeState.animateTo(TaskSwipeValue.Closed) }
                                isBatchMode -> onSelect()
                                else -> onClick()
                            }
                        }
                    } else Modifier
                ),
            shape = RoundedCornerShape(10.dp),
            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { alpha = cardAlpha }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(38.dp)
                            .background(
                                when (state) {
                                    TaskVisualState.Running -> MaterialTheme.colorScheme.primary
                                    TaskVisualState.Queued -> MaterialTheme.colorScheme.tertiary
                                    TaskVisualState.Disabled -> MaterialTheme.colorScheme.outlineVariant
                                    TaskVisualState.Ready -> MaterialTheme.colorScheme.secondary
                                },
                                RoundedCornerShape(2.dp)
                            )
                    )
                    Spacer(Modifier.width(7.dp))
                    if (isBatchMode) {
                        Checkbox(
                            checked = item.selected,
                            onCheckedChange = { onSelect() },
                            modifier = Modifier.padding(end = 4.dp).size(22.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                if (item.isPinned) {
                                    Icon(
                                        Icons.Default.PushPin,
                                        contentDescription = "已置顶",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(11.dp)
                                    )
                                }
                                Text(
                                    text = item.name,
                                    fontSize = 13.sp,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (state == TaskVisualState.Disabled) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                StateBadge(state, item.statusText, item.statusTone)
                            }
                            Spacer(Modifier.width(6.dp))
                            if (item.lastRunText != null) {
                                Text(
                                    text = item.lastRunText,
                                    fontSize = 9.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(Modifier.height(2.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Default.Schedule,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = buildString {
                                        append(item.schedule.ifBlank { "未设置定时" })
                                        item.scheduleDescription?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                                        item.nextRunText?.takeIf { it.isNotBlank() }?.let { append(" · 下次 ").append(it) }
                                    },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = mutedAlpha)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Default.Code,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = item.command,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = mutedAlpha)
                            )
                            item.durationSeconds?.takeIf { it > 0 }?.let { seconds ->
                                MiniBadge(
                                    text = com.panel.app.data.adapter.QinglongApiHelpers.formatSeconds(seconds),
                                    container = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f),
                                    content = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!item.scriptSize.isNullOrBlank()) {
                                MiniBadge(
                                    text = item.scriptSize,
                                    container = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                    content = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (menuItems.isNotEmpty() && !isBatchMode) {
                                Box {
                                    IconButton(
                                        onClick = { menuOpen = true },
                                        modifier = Modifier.size(20.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            contentDescription = "更多",
                                            modifier = Modifier.size(14.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        menuItems.forEach { action ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        action.label,
                                                        fontSize = 12.sp,
                                                        color = if (action.destructive) MaterialTheme.colorScheme.error
                                                        else MaterialTheme.colorScheme.onSurface
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        action.icon,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp),
                                                        tint = if (action.destructive) MaterialTheme.colorScheme.error
                                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                },
                                                onClick = {
                                                    menuOpen = false
                                                    action.onClick()
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (item.warningText != null || item.metaText != null) {
                            Row(
                                modifier = Modifier.padding(top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                item.warningText?.let {
                                    Text(
                                        it,
                                        fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                item.metaText?.let {
                                    Text(
                                        it,
                                        fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
                if (showShimmerAnim) {
                    val primaryColor = MaterialTheme.colorScheme.primary
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.5.dp)
                            .align(Alignment.BottomCenter)
                    ) {
                        drawRect(color = primaryColor.copy(alpha = (maxIntensity * 0.16f).coerceIn(0.06f, 0.2f)))
                        val beamWidth = size.width * 0.35f
                        val startX = (runningShimmerProgress.value * size.width) - beamWidth * 0.5f
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    primaryColor.copy(alpha = (maxIntensity * 1.05f).coerceAtMost(1f)),
                                    Color.Transparent
                                ),
                                startX = startX,
                                endX = startX + beamWidth
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniBadge(text: String, container: Color, content: Color) {
    Surface(color = container, shape = RoundedCornerShape(3.dp)) {
        Text(
            text = text,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            color = content,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}

private enum class TaskSwipeValue { Closed, Open }

private val TaskSwipeOpenWidth = 202.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun rememberTaskSwipeState(): AnchoredDraggableState<TaskSwipeValue> {
    val density = LocalDensity.current
    val state = remember {
        AnchoredDraggableState(
            initialValue = TaskSwipeValue.Closed,
            positionalThreshold = { totalDistance -> totalDistance * 0.4f },
            velocityThreshold = { with(density) { 80.dp.toPx() } },
            snapAnimationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            decayAnimationSpec = exponentialDecay()
        )
    }
    SideEffect {
        state.updateAnchors(
            DraggableAnchors {
                TaskSwipeValue.Closed at 0f
                TaskSwipeValue.Open at -with(density) { TaskSwipeOpenWidth.toPx() }
            }
        )
    }
    return state
}

@Composable
private fun SwipeAction(
    container: Color,
    content: Color,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = container,
        modifier = Modifier
            .width(38.dp)
            .fillMaxHeight()
            .debouncedClickable(debounceMs = 450L, onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = label, tint = content, modifier = Modifier.size(15.dp))
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                color = content,
                maxLines = 1
            )
        }
    }
}

/** 状态徽章：优先使用调用方传入的最近运行结果，否则按启停/运行态推导 */
@Composable
private fun StateBadge(state: TaskVisualState, overrideText: String?, overrideTone: StatusTone?) {
    if (overrideText != null && overrideTone != null) {
        StatusBadge(overrideText, overrideTone, pulsing = state == TaskVisualState.Running)
        return
    }
    when (state) {
        TaskVisualState.Running -> StatusBadge("运行中", StatusTone.PRIMARY, pulsing = true)
        TaskVisualState.Queued -> StatusBadge("排队中", StatusTone.TERTIARY)
        TaskVisualState.Disabled -> StatusBadge("已禁用", StatusTone.NEUTRAL, icon = Icons.Default.Block)
        TaskVisualState.Ready -> StatusBadge("已启用", StatusTone.SECONDARY, icon = Icons.Default.CheckCircle)
    }
}

private const val TASK_PAGE_SIZE = 50
