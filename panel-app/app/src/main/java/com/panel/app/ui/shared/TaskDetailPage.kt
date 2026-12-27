package com.panel.app.ui.shared

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.components.ActionButtonSmall
import com.panel.app.ui.components.DetailCard
import com.panel.app.ui.components.DetailRow
import com.panel.app.ui.components.NavigableActionCard
import com.panel.app.ui.components.SectionTitle
import com.panel.app.ui.components.StatusBadge
import com.panel.app.ui.components.StatusTone
import com.panel.app.util.CronExpressionDescriber
import com.panel.app.util.CronNextRun

/**
 * 任务详情页共享实现：远程面板与本地模式共用同一套顶栏动作、状态卡、快捷入口与调度卡。
 * 数据差异全部收敛到 [TaskDetailInfo]，页面不再直接依赖 UnifiedTask / LocalTask。
 */
data class TaskDetailInfo(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val command: String = "",
    val schedule: String = "",
    val extraSchedules: List<String> = emptyList(),
    val statusText: String = "已启用",
    val statusTone: StatusTone = StatusTone.SECONDARY,
    val isRunning: Boolean = false,
    val isDisabled: Boolean = false,
    val isPinned: Boolean = false,
    val isEnabled: Boolean = true,
    val pid: Int? = null,
    val scriptSize: String? = null,
    /** 脚本缺失等告警，非空时顶部显示错误条 */
    val warningText: String? = null,
    /** 基础信息卡片中的附加行（参数、通知等） */
    val extraRows: List<Pair<String, String>> = emptyList(),
    /** 上次运行 / 下次运行 / 时长，null 表示不展示 */
    val lastRunTime: String? = null,
    val nextRunTime: String? = null,
    val durationText: String? = null,
    val historyCount: Int = 0,
    val logSubtitle: String? = null,
    val logBadge: String? = null,
    val historySubtitle: String? = null,
    /** 为 null 时隐藏「执行历史」入口（本地没有独立历史页） */
    val onOpenHistory: (() -> Unit)? = null,
    val scriptSubtitle: String = "点击查看并编辑",
    val scriptBadge: String = "源码编辑",
    /** 高级配置行（远程面板字段较多，本地可传空） */
    val advancedRows: List<Pair<String, String>> = emptyList(),
    val labels: List<String> = emptyList(),
    val createdAt: String? = null,
    val updatedAt: String? = null,
    /** 本地模式内联运行历史 */
    val history: List<TaskHistoryItem> = emptyList()
)

data class TaskHistoryItem(
    val runId: String,
    val timeText: String,
    val statusText: String,
    val statusTone: StatusTone,
    val sizeText: String
)

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailPage(
    info: TaskDetailInfo,
    onBack: () -> Unit,
    onTogglePin: () -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onOpenLog: () -> Unit,
    onOpenScript: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    onOpenHistoryItem: (String) -> Unit = {},
    onDeleteHistoryItem: (String) -> Unit = {}
) {
    BackHandler { onBack() }
    var deleting by remember { mutableStateOf(false) }
    var showAllHistory by remember(info.id) { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    title = {
                        Column {
                            Text(
                                text = info.name,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (info.subtitle.isNotBlank()) {
                                Text(
                                    text = info.subtitle,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontFamily = FontFamily.Monospace,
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
                        ActionButtonSmall(
                            icon = if (info.isPinned) Icons.Default.PushPin else Icons.Default.VerticalAlignTop,
                            label = if (info.isPinned) "已置顶" else "置顶",
                            tint = if (info.isPinned) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = onTogglePin
                        )
                        if (info.isRunning) {
                            ActionButtonSmall(
                                icon = Icons.Default.Stop,
                                label = "停止",
                                tint = MaterialTheme.colorScheme.error,
                                onClick = onStop
                            )
                        } else {
                            ActionButtonSmall(
                                icon = Icons.Default.PlayArrow,
                                label = "运行",
                                tint = MaterialTheme.colorScheme.secondary,
                                onClick = onRun
                            )
                        }
                        ActionButtonSmall(
                            icon = Icons.Default.Edit,
                            label = "编辑",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = onEdit
                        )
                        ActionButtonSmall(
                            icon = Icons.Default.Delete,
                            label = "删除",
                            tint = MaterialTheme.colorScheme.error,
                            onClick = { deleting = true }
                        )
                    }
                )
                if (loading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (info.warningText != null) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            info.warningText,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            item { SectionTitle("状态信息") }
            item {
                DetailCard(title = "基础信息", icon = Icons.Default.Info) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("任务状态", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                StatusBadge(
                                    text = info.statusText,
                                    tone = info.statusTone,
                                    pulsing = info.isRunning
                                )
                                if (info.isPinned) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.PushPin,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(10.dp)
                                            )
                                            Text(
                                                "已置顶",
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                }
                                if (info.pid != null && info.pid > 0) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Text(
                                            "PID: ${info.pid}",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                        Switch(
                            checked = info.isEnabled,
                            onCheckedChange = onToggleEnabled,
                            modifier = Modifier.scale(0.8f)
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    DetailRow(label = "任务名称", value = info.name)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    DetailRow(label = "任务 ID", value = info.id, isMonospace = true)

                    if (info.command.isNotBlank()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("执行命令", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (!info.scriptSize.isNullOrBlank()) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Text(
                                            text = "脚本大小: ${info.scriptSize}",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = info.command,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    info.extraRows.forEach { (label, value) ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        DetailRow(label = label, value = value)
                    }
                }
            }

            item { SectionTitle("快捷入口") }
            item {
                NavigableActionCard(
                    icon = Icons.Default.Terminal,
                    title = "执行日志",
                    subtitle = info.logSubtitle
                        ?: if (info.isRunning) "任务正在运行，点击跟随实时日志流" else "点击查看最新日志输出",
                    badge = info.logBadge ?: if (info.isRunning) "实时流" else "查看日志",
                    badgeColor = if (info.isRunning) MaterialTheme.colorScheme.secondary
                    else MaterialTheme.colorScheme.primary,
                    onClick = onOpenLog
                )
            }
            if (info.onOpenHistory != null) {
                item {
                    NavigableActionCard(
                        icon = Icons.Default.History,
                        title = "执行历史",
                        subtitle = info.historySubtitle ?: "已记录 ${info.historyCount} 条，点击查看完整历史",
                        badge = "${info.historyCount} 条记录",
                        badgeColor = MaterialTheme.colorScheme.tertiary,
                        onClick = info.onOpenHistory
                    )
                }
            }
            item {
                NavigableActionCard(
                    icon = Icons.Default.Code,
                    title = "脚本源码",
                    subtitle = info.scriptSubtitle,
                    badge = info.scriptBadge,
                    badgeColor = MaterialTheme.colorScheme.secondary,
                    onClick = onOpenScript
                )
            }

            item { SectionTitle("调度周期") }
            item {
                DetailCard(title = "规则与时间", icon = Icons.Default.Schedule) {
                    val cronDesc = remember(info.schedule) {
                        if (info.schedule.isBlank()) "" else CronExpressionDescriber.describe(info.schedule)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text("主定时规则 (Cron)", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(2.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = info.schedule.ifBlank { "未设置定时" },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (cronDesc.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Text(
                                        text = cronDesc,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (info.extraSchedules.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                "额外定时规则 (${info.extraSchedules.size} 条)",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(4.dp))
                            info.extraSchedules.forEach { extra ->
                                val desc = remember(extra) { CronExpressionDescriber.describe(extra) }
                                Row(
                                    modifier = Modifier.padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(extra, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    if (desc.isNotBlank()) {
                                        Text("($desc)", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    DetailRow(
                        label = "下次计划运行",
                        value = info.nextRunTime?.ifBlank { null }
                            ?: remember(info.schedule) { CronNextRun.computeNext(info.schedule) }
                            ?: "--"
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    DetailRow(
                        label = "上次运行时间",
                        value = info.lastRunTime?.ifBlank { null } ?: "尚未记录执行时间"
                    )
                    if (info.durationText != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        DetailRow(label = "上次运行时长", value = info.durationText)
                    }
                }
            }

            if (info.history.isNotEmpty()) {
                item { SectionTitle("运行历史") }
                val visibleHistory = if (showAllHistory) info.history else info.history.take(3)
                items(visibleHistory, key = { it.runId }) { entry ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(9.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 1.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(entry.timeText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    StatusBadge(text = entry.statusText, tone = entry.statusTone)
                                    Text(entry.sizeText, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            IconButton(
                                onClick = { onOpenHistoryItem(entry.runId) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.Terminal,
                                    contentDescription = "查看输出",
                                    modifier = Modifier.size(15.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { onDeleteHistoryItem(entry.runId) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "删除记录",
                                    modifier = Modifier.size(15.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                if (info.history.size > 3) {
                    item {
                        TextButton(
                            onClick = { showAllHistory = !showAllHistory },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (showAllHistory) "收起" else "展开全部 ${info.history.size} 条",
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }

            val hasAdvanced = info.advancedRows.isNotEmpty() || info.labels.isNotEmpty() ||
                info.createdAt != null || info.updatedAt != null
            if (hasAdvanced) {
                item { SectionTitle("高级配置") }
                item {
                    DetailCard(title = "高级属性", icon = Icons.Default.Tune) {
                        info.advancedRows.forEachIndexed { index, (label, value) ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            }
                            DetailRow(label = label, value = value)
                        }
                        if (info.labels.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp)) {
                                Text("任务标签 (Labels)", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(3.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    info.labels.take(6).forEach { label ->
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant,
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                label,
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (info.createdAt != null || info.updatedAt != null) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            DetailRow(label = "创建时间", value = info.createdAt ?: "未知")
                            if (info.updatedAt != null) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                DetailRow(label = "更新时间", value = info.updatedAt)
                            }
                        }
                    }
                }
            }
        }
    }

    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("确认删除任务？", fontSize = 16.sp) },
            text = { Text("此操作将永久删除任务「${info.name}」及其执行记录，不可恢复。", fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        deleting = false
                        onDelete()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("确认删除", color = MaterialTheme.colorScheme.onError) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text("取消") }
            }
        )
    }
}
