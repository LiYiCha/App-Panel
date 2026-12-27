package com.panel.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.BuildConfig
import com.panel.app.ui.components.StatusBadge
import com.panel.app.ui.components.StatusTone
import com.panel.app.ui.viewmodel.MainViewModel
import com.panel.app.ui.viewmodel.RunningAnimSpeed
import com.panel.app.ui.viewmodel.RunningAnimStyle
import com.panel.app.ui.viewmodel.RunningCardAnimConfig
import com.panel.app.util.AppUpdateInfo
import com.panel.app.util.AppUpdateManager
import kotlinx.coroutines.launch

/**
 * 「其他」设置二级页：应用级杂项收敛地 —— 网络超时 / 清除缓存 /
 * 应用权限（含通知授权） / 下载加速镜像（紧凑选择行） / 调试日志 / 检查更新 / 关于。
 * 从设置页「应用设置 → 其他」进入，替代原先在设置主页平铺的长列表。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtherSettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onOpenPermissions: () -> Unit = {},
    onOpenDevLog: () -> Unit = {},
    onReplayGuide: () -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsState()
    BackHandler { onBack() }

    var selectedTimeout by remember { mutableIntStateOf(15) }
    var showTimeoutDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showRunningAnimDialog by remember { mutableStateOf(false) }

    // 缓存明细（分类识别，支持单独清理）
    var cacheEntries by remember { mutableStateOf<List<AppCacheEntry>>(emptyList()) }
    var showCacheDialog by remember { mutableStateOf(false) }
    fun refreshCacheEntries() {
        cacheEntries = collectAppCacheEntries(context)
    }
    LaunchedEffect(Unit) { refreshCacheEntries() }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurface
                ),
                title = {
                    Column {
                        Text("其他设置", fontSize = 15.sp, style = MaterialTheme.typography.titleMedium)
                        Text("通知 · 缓存 · 更新 · 加速", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", modifier = Modifier.size(18.dp))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val totalCacheBytes = cacheEntries.sumOf { it.sizeBytes }
            val animConfig = uiState.runningCardAnim

            // ==================== 顶部概览卡（增强层次感） ====================
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                ),
                elevation = CardDefaults.elevatedCardElevation(defaultElevation = 0.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            0.5.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                            RoundedCornerShape(14.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            "烛龙 Panel · v${BuildConfig.VERSION_NAME}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "缓存 ${formatBytes(totalCacheBytes)} · ${if (animConfig.enabled) "动效已开启" else "动效已关闭"}",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            if (isCheckingUpdate) return@FilledTonalButton
                            coroutineScope.launch {
                                isCheckingUpdate = true
                                val res = AppUpdateManager.checkForUpdate()
                                isCheckingUpdate = false
                                res.onSuccess { info ->
                                    updateInfo = info
                                    showUpdateDialog = true
                                }.onFailure { err ->
                                    Toast.makeText(context, err.message ?: "检查更新失败", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        if (isCheckingUpdate) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(if (isCheckingUpdate) "检测中" else "检查更新", fontSize = 11.sp)
                    }
                }
            }

            // ==================== 外观与动效 ====================
            SettingsGroupHeader("外观与动效")
            SettingsGroupCard {
                SettingsSwitchRow(
                    icon = Icons.Default.AutoAwesome,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "运行卡片动画",
                    subtitle = if (animConfig.enabled) "运行中任务显示呼吸微光与流光" else "已关闭，仅保留静态高亮",
                    checked = animConfig.enabled,
                    onCheckedChange = { viewModel.updateRunningCardAnim(animConfig.copy(enabled = it)) },
                    onRowClick = { showRunningAnimDialog = true }
                )
                GroupRowDivider()
                SettingsRow(
                    icon = Icons.Default.Tune,
                    iconTint = MaterialTheme.colorScheme.secondary,
                    title = "动画样式与自定义",
                    subtitle = "${animConfig.style.label} · ${animConfig.speed.label}",
                    value = "${(animConfig.intensity * 100).toInt()}%",
                    onClick = { showRunningAnimDialog = true }
                )
            }

            // ==================== 网络与安全 ====================
            SettingsGroupHeader("网络与安全")
            SettingsGroupCard {
                SettingsRow(
                    icon = Icons.Default.Timer,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "网络超时",
                    subtitle = "面板请求等待上限",
                    value = "${selectedTimeout}s",
                    onClick = { showTimeoutDialog = true }
                )
                GroupRowDivider()
                SettingsSwitchRow(
                    icon = Icons.Default.VerifiedUser,
                    iconTint = MaterialTheme.colorScheme.tertiary,
                    title = "信任自签名证书",
                    subtitle = if (uiState.allowInsecureTls) "已开启，适配局域网自签名 HTTPS" else "已关闭，仅接受系统信任的证书",
                    checked = uiState.allowInsecureTls,
                    onCheckedChange = { viewModel.setAllowInsecureTls(it) }
                )
                GroupRowDivider()
                // 下载加速镜像：紧凑单行入口，点击弹出源选择
                // （Python 依赖源已移至 本地运行-依赖 Tab 就近管理）
                MirrorPickerRow(
                    label = "应用更新源",
                    subtitle = "更新 APK 下载镜像",
                    type = com.panel.app.util.MirrorManager.Type.UPDATE,
                    divider = {},
                    leadingIcon = Icons.Default.Speed,
                    iconTint = MaterialTheme.colorScheme.secondary
                )
            }

            // ==================== 存储与权限 ====================
            SettingsGroupHeader("存储与权限")
            SettingsGroupCard {
                SettingsRow(
                    icon = Icons.Default.CleaningServices,
                    iconTint = MaterialTheme.colorScheme.error,
                    title = "清除缓存",
                    subtitle = "安装包 · 快照 · 临时文件",
                    value = formatBytes(totalCacheBytes),
                    valueTint = MaterialTheme.colorScheme.error,
                    onClick = { showCacheDialog = true }
                )
                GroupRowDivider()
                SettingsRow(
                    icon = Icons.Default.AdminPanelSettings,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "权限管理",
                    subtitle = "通知 · 安装 · 存储",
                    value = "管理",
                    onClick = onOpenPermissions
                )
            }

            // ==================== 调试与关于 ====================
            SettingsGroupHeader("调试与关于")
            SettingsGroupCard {
                SettingsRow(
                    icon = Icons.Default.BugReport,
                    iconTint = if (uiState.isDevMode) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    title = "调试日志",
                    subtitle = if (uiState.isDevMode) "点击查看网络与运行日志" else "开启后可抓包与排错",
                    value = if (uiState.isDevMode) "已开启" else "未开启",
                    valueTint = if (uiState.isDevMode) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = {
                        if (uiState.isDevMode) onOpenDevLog() else viewModel.toggleDevMode(true)
                    }
                )
                GroupRowDivider()
                SettingsRow(
                    icon = Icons.Default.SystemUpdate,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "检查更新",
                    subtitle = "当前 v${BuildConfig.VERSION_NAME}",
                    value = if (isCheckingUpdate) null else "检测",
                    onClick = {
                        if (isCheckingUpdate) return@SettingsRow
                        coroutineScope.launch {
                            isCheckingUpdate = true
                            val res = AppUpdateManager.checkForUpdate()
                            isCheckingUpdate = false
                            res.onSuccess { info ->
                                updateInfo = info
                                showUpdateDialog = true
                            }.onFailure { err ->
                                Toast.makeText(context, err.message ?: "检查更新失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    trailing = {
                        if (isCheckingUpdate) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        }
                    }
                )
                GroupRowDivider()
                SettingsRow(
                    icon = Icons.Default.Explore,
                    iconTint = MaterialTheme.colorScheme.tertiary,
                    title = "新手引导",
                    subtitle = "重看核心功能介绍",
                    value = "查看",
                    onClick = onReplayGuide
                )
                GroupRowDivider()
                SettingsRow(
                    icon = Icons.Default.Info,
                    iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    title = "关于烛龙",
                    subtitle = "版本信息与功能说明",
                    value = "详情",
                    onClick = { showAboutDialog = true }
                )
            }
        }
    }

    // 超时设置弹窗
    if (showTimeoutDialog) {
        AlertDialog(
            onDismissRequest = { showTimeoutDialog = false },
            title = { Text("超时设置", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(10, 15, 30, 60).forEach { seconds ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedTimeout = seconds
                                    showTimeoutDialog = false
                                    Toast.makeText(context, "超时已设置为 ${seconds}s", Toast.LENGTH_SHORT).show()
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            RadioButton(selected = selectedTimeout == seconds, onClick = null)
                            Text("$seconds 秒" + if (seconds == 15) " (推荐默认)" else "", fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTimeoutDialog = false }) { Text("关闭", fontSize = 12.sp) }
            }
        )
    }

    // 缓存分类明细弹窗
    if (showCacheDialog) {
        AlertDialog(
            onDismissRequest = { showCacheDialog = false },
            title = { Text("清除缓存", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    cacheEntries.forEach { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.title, fontSize = 12.sp)
                                Text(
                                    "${entry.desc} · ${formatBytes(entry.sizeBytes)}",
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = {
                                entry.clear()
                                refreshCacheEntries()
                                Toast.makeText(context, "已清理${entry.title}", Toast.LENGTH_SHORT).show()
                            }) { Text("清理", fontSize = 11.sp) }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    cacheEntries.forEach { it.clear() }
                    refreshCacheEntries()
                    Toast.makeText(context, "缓存已全部清除", Toast.LENGTH_SHORT).show()
                }) { Text("全部清理", fontSize = 12.sp) }
            },
            dismissButton = {
                TextButton(onClick = { showCacheDialog = false }) { Text("关闭", fontSize = 12.sp) }
            }
        )
    }

    // 关于弹窗
    if (showAboutDialog) {
        val isFullEdition = BuildConfig.FLAVOR == "full"
        val editionName = if (isFullEdition) "完整版" else "精简版"
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("关于烛龙", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "版本: v${BuildConfig.VERSION_NAME} · $editionName",
                        fontSize = 12.sp,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text("全面适配青龙面板 (v2.10 - v2.20.2) 与白虎面板。支持定时任务多状态联动、代码语法高亮与行号、Git 订阅同步、多模式环境变量解析与还原、配置文件树浏览及依赖包状态监控。", fontSize = 11.sp)
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                    Text(
                        text = if (isFullEdition) {
                            "当前版本：完整版\n包含远程面板管理 + 设备内本地脚本引擎（JS / Python 运行、依赖管理、本地定时）。"
                        } else {
                            "当前版本：精简版\n包含远程面板管理，不含本地脚本引擎；本地脚本相关入口不会显示。"
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = { showAboutDialog = false }) { Text("确认", fontSize = 12.sp) }
            }
        )
    }

    // 版本更新弹窗（自治组件，见 SettingsDialogs.kt）
    if (showUpdateDialog && updateInfo != null) {
        // 关闭弹窗时刷新缓存明细：下载完成/取消会增删缓存目录中的 APK 文件
        UpdateCheckDialog(info = updateInfo!!, onDismiss = {
            showUpdateDialog = false
            refreshCacheEntries()
        })
    }

    // 运行卡片动画自定义弹窗（含实时预览）
    if (showRunningAnimDialog) {
        RunningAnimCustomizeDialog(
            initial = uiState.runningCardAnim,
            onDismiss = { showRunningAnimDialog = false },
            onSave = { updated ->
                viewModel.updateRunningCardAnim(updated)
                showRunningAnimDialog = false
                Toast.makeText(context, "运行卡片动画设置已保存", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

/** 运行卡片动画自定义弹窗：实时微缩预览 + 样式 / 节奏 / 光效强度 */
@Composable
private fun RunningAnimCustomizeDialog(
    initial: RunningCardAnimConfig,
    onDismiss: () -> Unit,
    onSave: (RunningCardAnimConfig) -> Unit
) {
    var draft by remember(initial) { mutableStateOf(initial) }
    val showBorderAnim = draft.enabled &&
        (draft.style == RunningAnimStyle.BORDER_AND_SHIMMER || draft.style == RunningAnimStyle.BORDER_ONLY)
    val showShimmerAnim = draft.enabled &&
        (draft.style == RunningAnimStyle.BORDER_AND_SHIMMER || draft.style == RunningAnimStyle.SHIMMER_ONLY)
    val transition = if (showBorderAnim || showShimmerAnim) {
        rememberInfiniteTransition(label = "preview_running")
    } else null
    val maxIntensity = draft.intensity.coerceIn(0.35f, 1.0f)
    val borderAlpha by transition?.animateFloat(
        initialValue = (maxIntensity * 0.28f).coerceAtLeast(0.12f),
        targetValue = maxIntensity,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = draft.speed.borderDurationMs, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "preview_border"
    ) ?: remember { mutableFloatStateOf(0f) }
    val shimmerProgress by transition?.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = draft.speed.shimmerDurationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "preview_shimmer"
    ) ?: remember { mutableFloatStateOf(0f) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("运行卡片动画设置", fontSize = 15.sp) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 实时效果预览卡片
                Text("效果预览", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ElevatedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (showBorderAnim) Modifier.border(
                                1.dp,
                                MaterialTheme.colorScheme.primary.copy(alpha = borderAlpha),
                                RoundedCornerShape(10.dp)
                            ) else Modifier
                        ),
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(34.dp)
                                    .padding(0.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.fillMaxSize(),
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = RoundedCornerShape(2.dp)
                                ) {}
                            }
                            Spacer(Modifier.width(7.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        "示例定时任务",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    StatusBadge("运行中", StatusTone.PRIMARY, pulsing = true)
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(10.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("0 8 * * *", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(10.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("task demo.js", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                val startX = (shimmerProgress * size.width) - beamWidth * 0.5f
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

                // 开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("启用动画", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Switch(
                        checked = draft.enabled,
                        onCheckedChange = { draft = draft.copy(enabled = it) }
                    )
                }

                // 样式选择
                Text("动画样式", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    RunningAnimStyle.entries.forEach { style ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = draft.enabled) { draft = draft.copy(style = style) }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            RadioButton(
                                selected = draft.style == style,
                                onClick = null,
                                enabled = draft.enabled
                            )
                            Text(
                                style.label,
                                fontSize = 12.sp,
                                color = if (draft.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // 动画节奏
                Text("动画节奏", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RunningAnimSpeed.entries.forEach { speed ->
                        FilterChip(
                            selected = draft.speed == speed,
                            onClick = { draft = draft.copy(speed = speed) },
                            enabled = draft.enabled,
                            label = { Text(speed.label, fontSize = 11.sp) }
                        )
                    }
                }

                // 光效强度
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("光效强度", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${(draft.intensity * 100).toInt()}%", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = draft.intensity,
                    onValueChange = { draft = draft.copy(intensity = it) },
                    valueRange = 0.35f..1.0f,
                    enabled = draft.enabled
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(draft) }) { Text("保存", fontSize = 12.sp) }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { draft = RunningCardAnimConfig() }) { Text("恢复默认", fontSize = 12.sp) }
                TextButton(onClick = onDismiss) { Text("取消", fontSize = 12.sp) }
            }
        }
    )
}

/** 分组标题 */
@Composable
private fun SettingsGroupHeader(title: String) {
    Text(
        text = title,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

/** 分组卡片容器：带微投影与细腻描边，替代扁平纯色框 */
@Composable
private fun SettingsGroupCard(content: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.5.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp),
            content = content
        )
    }
}

@Composable
private fun GroupRowDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
        modifier = Modifier.padding(start = 40.dp)
    )
}

/** 设置分组行：图标徽章 + 标题/副标题居左，状态胶囊 + 箭头居右 */
@Composable
private fun SettingsRow(
    icon: ImageVector,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    title: String,
    subtitle: String,
    value: String?,
    valueTint: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = iconTint.copy(alpha = 0.12f),
                modifier = Modifier.size(30.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(16.dp))
                }
            }
            Column {
                Text(title, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            value?.let {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = valueTint.copy(alpha = 0.1f)
                ) {
                    Text(
                        text = it,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = valueTint,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            trailing?.invoke()
            if (trailing == null) {
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/** 带开关的设置行：图标徽章 + 标题/副标题 + Switch */
@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onRowClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onRowClick != null) Modifier.clickable { onRowClick() } else Modifier)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = iconTint.copy(alpha = 0.12f),
                modifier = Modifier.size(30.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(16.dp))
                }
            }
            Column {
                Text(title, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}
