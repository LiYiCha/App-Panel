package com.panel.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.BuildConfig
import com.panel.app.data.local.LocalSettingsPrefs
import com.panel.app.data.local.LocalTaskLogs
import com.panel.app.ui.components.ActionButtonSmall
import com.panel.app.ui.components.isDarkSurface
import com.panel.app.ui.shared.TaskSortType
import com.panel.app.util.AppUpdateInfo
import com.panel.app.util.AppUpdateManager
import com.panel.app.util.LocalScriptKit
import com.panel.app.data.logger.DebugSettings
import com.panel.corescript.engine.ScriptRuntimeSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private enum class LocalPage(val title: String, val icon: ImageVector) {
    Tasks("任务", Icons.Default.TaskAlt),
    Env("变量", Icons.Default.DataObject),
    Files("文件", Icons.Default.Folder),
    Settings("设置", Icons.Default.Settings)
}

/**
 * 本地模式主页：任务 / 环境 / 文件 / 设置。
 * 顶部左侧显示当前页面标题；远程切换在设置页的卡片里。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalModeScreen(
    onOpenEditor: (String) -> Unit,
    onOpenEditorAtLine: (String, Int) -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenConsole: (String) -> Unit,
    onSwitchToRemote: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenOtherSettings: () -> Unit,
    onOpenDevConsole: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenDeps: () -> Unit,
    onOpenEnvRules: () -> Unit,
    onOpenFileDetail: (String) -> Unit,
    onOpenRunHistory: () -> Unit,
    onOpenRepoSync: () -> Unit,
    onBack: () -> Unit
) {
    var pageName by rememberSaveable { mutableStateOf(LocalPage.Tasks.name) }
    val page = runCatching { LocalPage.valueOf(pageName) }.getOrDefault(LocalPage.Tasks)
    var refreshKey by rememberSaveable { mutableIntStateOf(0) }
    var showCreateTask by remember { mutableStateOf(false) }
    var createTaskInitialPath by remember { mutableStateOf("") }
    // 顶栏动作通过请求计数下发给各页面（新建/导入统一收进标题栏）
    var envCreateRequest by remember { mutableIntStateOf(0) }
    var fileCreateRequest by remember { mutableIntStateOf(0) }
    var fileImportRequest by remember { mutableIntStateOf(0) }
    var fileStatsRequest by remember { mutableIntStateOf(0) }
    var showFileCreateMenu by remember { mutableStateOf(false) }
    var showFileImportMenu by remember { mutableStateOf(false) }
    var showFileMoreMenu by remember { mutableStateOf(false) }
    // 任务排序/批量与远程一致收进顶栏；本地任务页与远程共用 TaskListPage
    var taskSort by remember { mutableStateOf(TaskSortType.DEFAULT) }
    var showTaskSortMenu by remember { mutableStateOf(false) }
    var taskBatchMode by remember { mutableStateOf(false) }
    var envBatchMode by remember { mutableStateOf(false) }
    var envImportRequest by remember { mutableIntStateOf(0) }

    // 离开任务/环境页时退出批量模式，回来不残留勾选
    LaunchedEffect(page) {
        if (page != LocalPage.Tasks) taskBatchMode = false
        if (page != LocalPage.Env) envBatchMode = false
    }

    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurface
                ),
                title = {
                    Text(page.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                },
                actions = {
                    when (page) {
                        LocalPage.Tasks -> {
                            TaskSortMenu(
                                current = taskSort,
                                expanded = showTaskSortMenu,
                                onExpandedChange = { showTaskSortMenu = it },
                                onSelect = { taskSort = it }
                            )
                            ActionButtonSmall(
                                icon = Icons.Default.Checklist,
                                label = if (taskBatchMode) "完成" else "批量",
                                tint = if (taskBatchMode) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                onClick = { taskBatchMode = !taskBatchMode }
                            )
                            ActionButtonSmall(
                                icon = Icons.Default.Add,
                                label = "新建",
                                tint = MaterialTheme.colorScheme.onSurface,
                                onClick = {
                                    createTaskInitialPath = ""
                                    showCreateTask = true
                                }
                            )
                        }
                        LocalPage.Env -> {
                            ActionButtonSmall(
                                icon = Icons.Default.Tune,
                                label = "规则",
                                tint = MaterialTheme.colorScheme.onSurface,
                                onClick = onOpenEnvRules
                            )
                            ActionButtonSmall(
                                icon = Icons.Default.Checklist,
                                label = if (envBatchMode) "完成" else "批量",
                                tint = if (envBatchMode) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                onClick = { envBatchMode = !envBatchMode }
                            )
                            ActionButtonSmall(
                                icon = Icons.Default.PostAdd,
                                label = "导入",
                                tint = MaterialTheme.colorScheme.onSurface,
                                onClick = { envImportRequest++ }
                            )
                            ActionButtonSmall(
                                icon = Icons.Default.Add,
                                label = "新建",
                                tint = MaterialTheme.colorScheme.primary,
                                onClick = { envCreateRequest++ }
                            )
                        }
                        LocalPage.Files -> {
                            // 创建/导入/低频操作拆成三个短菜单，避免一个下拉里堆 7 项
                            Box {
                                ActionButtonSmall(
                                    icon = Icons.Default.Upload,
                                    label = "导入",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    onClick = { showFileImportMenu = true }
                                )
                                DropdownMenu(
                                    expanded = showFileImportMenu,
                                    onDismissRequest = { showFileImportMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("导入文件", fontSize = 12.sp) },
                                        onClick = {
                                            showFileImportMenu = false
                                            fileImportRequest = 1
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("导入文件夹", fontSize = 12.sp) },
                                        onClick = {
                                            showFileImportMenu = false
                                            fileImportRequest = 2
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("导入 ZIP", fontSize = 12.sp) },
                                        onClick = {
                                            showFileImportMenu = false
                                            fileImportRequest = 3
                                        }
                                    )
                                }
                            }
                            Box {
                                ActionButtonSmall(
                                    icon = Icons.Default.Add,
                                    label = "新建",
                                    tint = MaterialTheme.colorScheme.primary,
                                    onClick = { showFileCreateMenu = true }
                                )
                                DropdownMenu(
                                    expanded = showFileCreateMenu,
                                    onDismissRequest = { showFileCreateMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("新建文件", fontSize = 12.sp) },
                                        onClick = {
                                            showFileCreateMenu = false
                                            fileCreateRequest = 1
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("新建文件夹", fontSize = 12.sp) },
                                        onClick = {
                                            showFileCreateMenu = false
                                            fileCreateRequest = 2
                                        }
                                    )
                                }
                            }
                            Box {
                                ActionButtonSmall(
                                    icon = Icons.Default.MoreVert,
                                    label = "更多",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    onClick = { showFileMoreMenu = true }
                                )
                                DropdownMenu(
                                    expanded = showFileMoreMenu,
                                    onDismissRequest = { showFileMoreMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("仓库拉取", fontSize = 12.sp) },
                                        onClick = {
                                            showFileMoreMenu = false
                                            onOpenRepoSync()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("文件统计", fontSize = 12.sp) },
                                        onClick = {
                                            showFileMoreMenu = false
                                            fileStatsRequest++
                                        }
                                    )
                                }
                            }
                        }
                        LocalPage.Settings -> {}
                    }
                }
            )
        },
        bottomBar = {
            // 本地模式导航：贴底整宽栏 + 顶部短指示条，与远程的悬浮胶囊 Dock 区分
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        LocalPage.entries.forEach { item ->
                            val selected = page == item
                            val tint = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { pageName = item.name }
                                    .padding(vertical = 3.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .height(3.dp)
                                        .width(18.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primary
                                            else Color.Transparent
                                        )
                                )
                                Spacer(Modifier.height(5.dp))
                                Icon(
                                    item.icon,
                                    contentDescription = item.title,
                                    modifier = Modifier.size(20.dp),
                                    tint = tint
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    item.title,
                                    fontSize = 10.sp,
                                    color = tint,
                                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (page) {
                LocalPage.Tasks -> LocalTaskListContent(
                    refreshKey = refreshKey,
                    onOpenTask = onOpenTask,
                    onChanged = { refreshKey++ },
                    onCreateTask = {
                        createTaskInitialPath = ""
                        showCreateTask = true
                    },
                    sort = taskSort,
                    batchMode = taskBatchMode,
                    onBatchModeChange = { taskBatchMode = it }
                )
                LocalPage.Env -> LocalEnvContent(
                    refreshKey = refreshKey,
                    onChanged = { refreshKey++ },
                    createRequest = envCreateRequest,
                    onRequestConsumed = { envCreateRequest = 0 },
                    importRequest = envImportRequest,
                    batchMode = envBatchMode,
                    onBatchModeChange = { envBatchMode = it }
                )
                LocalPage.Files -> LocalWorkspaceContent(
                    // 仓库拉取页写入文件后自增版本号，回到文件页自动重新加载
                    refreshKey = refreshKey + LocalScriptKit.workspaceRevision,
                    onOpenEditor = onOpenEditor,
                    onOpenEditorAtLine = onOpenEditorAtLine,
                    onOpenFileDetail = onOpenFileDetail,
                    onOpenConsole = onOpenConsole,
                    onRequestCreateTask = { path ->
                        createTaskInitialPath = path
                        showCreateTask = true
                    },
                    onChanged = { refreshKey++ },
                    createRequest = fileCreateRequest,
                    importRequest = fileImportRequest,
                    statsRequest = fileStatsRequest,
                    onActionConsumed = {
                        fileCreateRequest = 0
                        fileImportRequest = 0
                        fileStatsRequest = 0
                    }
                )
                LocalPage.Settings -> LocalSettingsContent(
                    onSwitchToRemote = onSwitchToRemote,
                    onToggleTheme = onToggleTheme,
                    onOpenBackup = onOpenBackup,
                    onOpenOtherSettings = onOpenOtherSettings,
                    onOpenDevConsole = onOpenDevConsole,
                    onOpenPermissions = onOpenPermissions,
                    onOpenDeps = onOpenDeps,
                    onOpenRunHistory = onOpenRunHistory
                )
            }
        }
    }

    if (showCreateTask) {
        LocalCreateTaskDialog(
            initialScriptPath = createTaskInitialPath,
            onDismiss = { showCreateTask = false },
            onCreated = {
                showCreateTask = false
                refreshKey++
                pageName = LocalPage.Tasks.name
            }
        )
    }
}

@Composable
private fun LocalSettingsContent(
    onSwitchToRemote: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenOtherSettings: () -> Unit,
    onOpenDevConsole: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenDeps: () -> Unit,
    onOpenRunHistory: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDark = isDarkSurface(MaterialTheme.colorScheme.surface)

    var stats by remember {
        mutableStateOf(0 to 0L)
    }
    var showRetentionDialog by remember { mutableStateOf(false) }
    var showClearLogsConfirm by remember { mutableStateOf(false) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }

    LaunchedEffect(Unit) {
        stats = withContext(Dispatchers.IO) {
            val files = LocalScriptKit.workspace.listFiles()
            files.size to files.sumOf { it.sizeBytes }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { exportWorkspace(context, uri) }
                result.onSuccess { count ->
                    Toast.makeText(context, "已导出 $count 个文件", Toast.LENGTH_SHORT).show()
                }.onFailure { e ->
                    Toast.makeText(context, e.message ?: "导出失败", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    var favorites by remember { mutableStateOf(LocalSettingsPrefs.favorites(context)) }
    var collapsedGroups by remember { mutableStateOf(LocalSettingsPrefs.collapsedGroups(context)) }

    fun toggleFavorite(key: String) {
        favorites = LocalSettingsPrefs.toggleFavorite(context, key)
    }

    fun toggleGroup(key: String) {
        collapsedGroups = LocalSettingsPrefs.toggleGroup(context, key)
    }

    val localItems = listOf(
        LocalSettingSpec(
            key = "secret_redaction",
            icon = Icons.Default.Security,
            tint = MaterialTheme.colorScheme.primary,
            title = "脚本 Secret 脱敏",
            subtitle = DebugSettings.scriptSecretRedactionNotice(),
            isSwitch = true,
            checked = DebugSettings.redactScriptSecrets,
            onCheckedChange = {
                DebugSettings.setRedactScriptSecrets(it)
                ScriptRuntimeSettings.redactSecrets = it
            }
        ),
        LocalSettingSpec(
            key = "script_permissions",
            icon = Icons.Default.Warning,
            tint = MaterialTheme.colorScheme.error,
            title = "脚本权限说明",
            subtitle = "本地脚本拥有文件、网络和变量权限，不是沙箱",
            value = "查看说明",
            onClick = { }
        ),
        LocalSettingSpec(
            key = "workspace",
            icon = Icons.Default.Folder,
            tint = MaterialTheme.colorScheme.primary,
            title = "工作区",
            subtitle = "${stats.first} 个文件 · ${formatSize(stats.second)}",
            value = "应用私有目录"
        ),
        LocalSettingSpec(
            key = "log_retention",
            icon = Icons.Default.Schedule,
            tint = MaterialTheme.colorScheme.secondary,
            title = "运行日志保留",
            subtitle = "过期日志自动清理",
            value = "${LocalTaskLogs.retentionDays(context)} 天",
            onClick = { showRetentionDialog = true }
        ),
        LocalSettingSpec(
            key = "export_workspace",
            icon = Icons.Default.FolderZip,
            tint = MaterialTheme.colorScheme.tertiary,
            title = "导出工作区",
            subtitle = "打包为 zip，保留目录结构",
            value = "导出",
            onClick = {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.getDefault())
                    .format(java.util.Date())
                exportLauncher.launch("local_workspace_$stamp.zip")
            }
        ),
        LocalSettingSpec(
            key = "clear_logs",
            icon = Icons.Default.Delete,
            tint = MaterialTheme.colorScheme.error,
            title = "清空运行日志",
            subtitle = "删除全部任务运行日志",
            value = "清空",
            valueTint = MaterialTheme.colorScheme.error,
            onClick = { showClearLogsConfirm = true }
        )
    )

    val appItems = listOf(
        LocalSettingSpec(
            key = "dark_mode",
            icon = Icons.Default.DarkMode,
            tint = MaterialTheme.colorScheme.primary,
            title = "深色模式",
            subtitle = if (isDark) "当前使用深色主题" else "当前使用浅色主题",
            isSwitch = true,
            checked = isDark,
            onCheckedChange = { onToggleTheme() }
        ),
        LocalSettingSpec(
            key = "deps",
            icon = Icons.Default.Extension,
            tint = MaterialTheme.colorScheme.tertiary,
            title = "依赖管理",
            subtitle = "Python / JS 运行时依赖安装与卸载",
            value = "管理",
            onClick = onOpenDeps
        ),
        LocalSettingSpec(
            key = "run_history",
            icon = Icons.Default.History,
            tint = MaterialTheme.colorScheme.secondary,
            title = "运行日志",
            subtitle = "查看文件与任务的运行输出",
            value = "查看",
            onClick = onOpenRunHistory
        ),
        LocalSettingSpec(
            key = "other_settings",
            icon = Icons.Default.Settings,
            tint = MaterialTheme.colorScheme.secondary,
            title = "其他设置",
            subtitle = "通知 · 缓存 · 下载加速",
            value = "打开",
            onClick = onOpenOtherSettings
        ),
        LocalSettingSpec(
            key = "dev_console",
            icon = Icons.Default.BugReport,
            tint = MaterialTheme.colorScheme.secondary,
            title = "开发者控制台",
            subtitle = "查看网络请求与应用事件",
            value = "打开",
            onClick = onOpenDevConsole
        ),
        LocalSettingSpec(
            key = "permissions",
            icon = Icons.Default.AdminPanelSettings,
            tint = MaterialTheme.colorScheme.primary,
            title = "权限管理",
            subtitle = "通知 · 安装 · 存储",
            value = "管理",
            onClick = onOpenPermissions
        )
    )

    val dataItems = listOf(
        LocalSettingSpec(
            key = "backup_restore",
            icon = Icons.Default.CloudUpload,
            tint = MaterialTheme.colorScheme.primary,
            title = "备份与恢复",
            subtitle = "工作区 / 任务 / 变量 / 运行日志",
            value = "打开",
            onClick = onOpenBackup
        )
    )

    val modeItems = listOf(
        LocalSettingSpec(
            key = "switch_remote",
            icon = Icons.Default.SwapHoriz,
            tint = MaterialTheme.colorScheme.tertiary,
            title = "远程模式",
            subtitle = "切换到远程面板模式",
            value = "切换",
            onClick = onSwitchToRemote
        )
    )

    val aboutItems = listOf(
        LocalSettingSpec(
            key = "check_update",
            icon = Icons.Default.SystemUpdate,
            tint = MaterialTheme.colorScheme.primary,
            title = "检查更新",
            subtitle = "当前 v${BuildConfig.VERSION_NAME}",
            value = if (isCheckingUpdate) "检测中" else "检查",
            onClick = {
                if (isCheckingUpdate) return@LocalSettingSpec
                scope.launch {
                    isCheckingUpdate = true
                    val res = AppUpdateManager.checkForUpdate()
                    isCheckingUpdate = false
                    res.onSuccess { info ->
                        if (info.hasUpdate) updateInfo = info
                        else Toast.makeText(context, "已是最新版本", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "检查更新失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        ),
        LocalSettingSpec(
            key = "about_version",
            icon = Icons.Default.Info,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            title = "烛龙 Panel",
            subtitle = if (BuildConfig.FLAVOR == "full") "完整版 · 含本地脚本引擎" else "精简版",
            value = "v${BuildConfig.VERSION_NAME}"
        )
    )

    val allItems = (localItems + appItems + dataItems + modeItems + aboutItems).associateBy { it.key }
    val favoriteItems = favorites.mapNotNull { allItems[it] }
    val favoriteSet = favorites.toSet()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text("本地工作区", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "管理脚本运行、安全策略、数据备份和应用偏好。高风险操作会再次确认。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (favoriteItems.isNotEmpty()) {
            SettingGroup(
                title = "常用",
                collapsed = false,
                onToggleCollapse = {},
                collapsible = false,
                items = favoriteItems,
                favoriteKeys = favoriteSet,
                onToggleFavorite = ::toggleFavorite
            )
        }
        SettingGroup(
            title = "本地执行",
            collapsed = "local" in collapsedGroups,
            onToggleCollapse = { toggleGroup("local") },
            items = localItems,
            favoriteKeys = favoriteSet,
            onToggleFavorite = ::toggleFavorite
        )
        SettingGroup(
            title = "应用偏好与工具",
            collapsed = "app" in collapsedGroups,
            onToggleCollapse = { toggleGroup("app") },
            items = appItems,
            favoriteKeys = favoriteSet,
            onToggleFavorite = ::toggleFavorite
        )
        SettingGroup(
            title = "工作区与数据",
            collapsed = "data" in collapsedGroups,
            onToggleCollapse = { toggleGroup("data") },
            items = dataItems,
            favoriteKeys = favoriteSet,
            onToggleFavorite = ::toggleFavorite
        )
        SettingGroup(
            title = "模式切换",
            collapsed = "mode" in collapsedGroups,
            onToggleCollapse = { toggleGroup("mode") },
            items = modeItems,
            favoriteKeys = favoriteSet,
            onToggleFavorite = ::toggleFavorite
        )
        SettingGroup(
            title = "关于",
            collapsed = "about" in collapsedGroups,
            onToggleCollapse = { toggleGroup("about") },
            items = aboutItems,
            favoriteKeys = favoriteSet,
            onToggleFavorite = ::toggleFavorite
        )
    }

    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = { updateInfo = null },
            title = { Text("发现新版本 ${info.latestVersion}", fontSize = 15.sp) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(info.releaseTitle, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text(
                        info.releaseNotes,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = info.downloadUrl ?: info.releasePageUrl
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }.onFailure {
                        Toast.makeText(context, "无法打开下载链接", Toast.LENGTH_SHORT).show()
                    }
                    updateInfo = null
                }) { Text("前往下载", fontSize = 12.sp) }
            },
            dismissButton = {
                TextButton(onClick = { updateInfo = null }) { Text("取消", fontSize = 12.sp) }
            }
        )
    }

    if (showRetentionDialog) {
        val current = LocalTaskLogs.retentionDays(context)
        AlertDialog(
            onDismissRequest = { showRetentionDialog = false },
            title = { Text("运行日志保留", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(1, 3, 7, 30, 90).forEach { days ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    LocalTaskLogs.setRetentionDays(context, days)
                                    showRetentionDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = current == days, onClick = null)
                            Text("$days 天" + if (days == 3) "（默认）" else "", fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showRetentionDialog = false }) { Text("关闭", fontSize = 12.sp) }
            }
        )
    }

    if (showClearLogsConfirm) {
        AlertDialog(
            onDismissRequest = { showClearLogsConfirm = false },
            title = { Text("清空运行日志", fontSize = 15.sp) },
            text = { Text("确定删除全部任务运行日志？该操作不可恢复。", fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    LocalTaskLogs.clearAll(context)
                    showClearLogsConfirm = false
                    Toast.makeText(context, "运行日志已清空", Toast.LENGTH_SHORT).show()
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearLogsConfirm = false }) { Text("取消") }
            }
        )
    }
}

private data class LocalSettingSpec(
    val key: String,
    val icon: ImageVector,
    val tint: Color,
    val title: String,
    val subtitle: String,
    val value: String? = null,
    val valueTint: Color = tint,
    val isSwitch: Boolean = false,
    val checked: Boolean = false,
    val onClick: (() -> Unit)? = null,
    val onCheckedChange: ((Boolean) -> Unit)? = null
)

@Composable
private fun SettingGroup(
    title: String,
    collapsed: Boolean,
    onToggleCollapse: () -> Unit,
    items: List<LocalSettingSpec>,
    favoriteKeys: Set<String>,
    onToggleFavorite: (String) -> Unit,
    collapsible: Boolean = true
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (collapsible) Modifier.clickable { onToggleCollapse() } else Modifier)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            if (collapsible) {
                Icon(
                    if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                    contentDescription = if (collapsed) "展开" else "收起",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (!collapsed) {
            Spacer(Modifier.height(4.dp))
            SettingsGroupCard {
                items.forEachIndexed { index, item ->
                    if (index > 0) GroupDivider()
                    val favorite = item.key in favoriteKeys
                    val toggleFavorite = { onToggleFavorite(item.key) }
                    if (item.isSwitch) {
                        SettingsSwitchRow(
                            icon = item.icon,
                            iconTint = item.tint,
                            title = item.title,
                            subtitle = item.subtitle,
                            checked = item.checked,
                            onCheckedChange = { item.onCheckedChange?.invoke(it) },
                            favorite = favorite,
                            onToggleFavorite = toggleFavorite
                        )
                    } else {
                        SettingsRow(
                            icon = item.icon,
                            iconTint = item.tint,
                            title = item.title,
                            subtitle = item.subtitle,
                            value = item.value,
                            valueTint = item.valueTint,
                            onClick = item.onClick,
                            favorite = favorite,
                            onToggleFavorite = toggleFavorite
                        )
                    }
                }
            }
        }
    }
}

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
                .padding(horizontal = 12.dp, vertical = 4.dp),
            content = content
        )
    }
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
        modifier = Modifier.padding(start = 40.dp)
    )
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    value: String?,
    valueTint: Color = iconTint,
    onClick: (() -> Unit)?,
    favorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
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
        Row(verticalAlignment = Alignment.CenterVertically) {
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
            if (onToggleFavorite != null) {
                FavoriteButton(favorite = favorite, onClick = onToggleFavorite)
            }
            if (onClick != null) {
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

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    favorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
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
        if (onToggleFavorite != null) {
            FavoriteButton(favorite = favorite, onClick = onToggleFavorite)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun FavoriteButton(favorite: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(28.dp)) {
        Icon(
            if (favorite) Icons.Default.Star else Icons.Default.StarBorder,
            contentDescription = if (favorite) "取消收藏" else "收藏到常用",
            modifier = Modifier.size(16.dp),
            tint = if (favorite) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        )
    }
}

/** 导出工作区为 zip，保留相对路径 */
private fun exportWorkspace(context: Context, uri: Uri): Result<Int> = runCatching {
    val workspace = LocalScriptKit.workspace
    val files = workspace.listFiles()
    val out = context.contentResolver.openOutputStream(uri) ?: error("无法写入所选位置")
    out.use { raw ->
        ZipOutputStream(raw.buffered()).use { zip ->
            files.forEach { file ->
                val entry = File(workspace.baseDirPath(), file.relativePath)
                if (!entry.isFile) return@forEach
                zip.putNextEntry(ZipEntry(file.relativePath))
                entry.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
    files.size
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024f)
    else -> "%.1f MB".format(bytes / 1024f / 1024f)
}
