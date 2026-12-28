package com.panel.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.navigation.NavController
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.panel.app.data.logger.AppLogger
import com.panel.app.data.model.PanelType
import com.panel.app.script.LocalScriptFeature
import com.panel.app.ui.screens.*
import com.panel.app.ui.theme.PanelAppTheme
import com.panel.app.ui.viewmodel.MainUiState
import com.panel.app.ui.viewmodel.MainViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import javax.inject.Inject

/** 通知点击携带的路由参数，与 ScriptRunnerService 中的同名常量保持一致 */
private const val EXTRA_OPEN_ROUTE = "open_route"

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val pendingOpenRoute = mutableStateOf<String?>(null)

    @Inject
    lateinit var localScriptFeature: LocalScriptFeature

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingOpenRoute.value = intent?.getStringExtra(EXTRA_OPEN_ROUTE)
        setContent {
            val uiState by viewModel.uiState.collectAsState()
            PanelAppTheme(darkTheme = uiState.isDarkTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppNavHost(
                        viewModel = viewModel,
                        uiState = uiState,
                        localScriptFeature = localScriptFeature,
                        pendingOpenRoute = pendingOpenRoute
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingOpenRoute.value = intent.getStringExtra(EXTRA_OPEN_ROUTE)
    }
}

private var lastNavTimestamp = 0L

/** 导航路由 → 调试控制台里展示的页面名 */
private fun routeDisplayName(route: String): String = when {
    route == "main_flow" -> "主界面"
    route.startsWith("login_logs") -> "登录日志"
    route.startsWith("login") -> "登录"
    route.startsWith("guide") -> "引导"
    route.startsWith("panel_manager") -> "面板管理"
    route.startsWith("task_detail") -> "任务详情"
    route.startsWith("log_viewer") -> "执行日志"
    route.startsWith("execution_history") -> "执行历史"
    route.startsWith("standalone_editor") -> "脚本编辑器"
    route.startsWith("standalone_deps") -> "依赖管理"
    route.startsWith("create_script") -> "新建脚本"
    route.startsWith("local_mode") -> "本地模式"
    route.startsWith("local_task") -> "本地任务"
    route.startsWith("local_editor") -> "本地编辑器"
    route.startsWith("local_console") -> "本地运行日志"
    route == "dashboard" -> "仪表盘"
    route == "backup_restore" -> "备份恢复"
    route == "env_rules" -> "环境变量规则"
    route == "server_logs" -> "服务端日志"
    route == "login_logs" -> "登录日志"
    route == "developer_console" -> "调试控制台"
    route == "baihu_apps" -> "应用管理"
    route == "system_settings" -> "系统设置"
    route == "other_settings" -> "其他设置"
    route == "lan_receiver" -> "局域网接收"
    route == "app_permissions" -> "权限管理"
    route == "subscriptions" -> "订阅管理"
    else -> route
}

fun NavController.safeNavigate(route: String, builder: (NavOptionsBuilder.() -> Unit)? = null) {
    val now = android.os.SystemClock.uptimeMillis()
    if (now - lastNavTimestamp < 350L) return
    lastNavTimestamp = now
    try {
        if (builder != null) {
            navigate(route) {
                launchSingleTop = true
                builder()
            }
        } else {
            navigate(route) {
                launchSingleTop = true
            }
        }
    } catch (e: Exception) {
        // Safe guard against navigation race conditions
    }
}

@Composable
private fun AppNavHost(
    viewModel: MainViewModel,
    uiState: MainUiState,
    localScriptFeature: LocalScriptFeature,
    pendingOpenRoute: MutableState<String?>
) {
    val navController = rememberNavController()
    val appContext = LocalContext.current

    val hasLoggedInPanel = uiState.panels.any {
        !it.token.isNullOrEmpty() || (!it.username.isNullOrEmpty() && !it.password.isNullOrEmpty())
    }

    // 本地模式切回远程：已登录进主流程，未登录直接去登录页
    fun navigateToRemoteMode() {
        navController.navigate(if (hasLoggedInPanel) "main_flow" else "login") {
            popUpTo(0) { inclusive = true }
            launchSingleTop = true
        }
    }

    LaunchedEffect(uiState.isDatabaseReady, hasLoggedInPanel) {
        if (uiState.isDatabaseReady && !hasLoggedInPanel) {
            // 首次启动先走引导页，已看过（或重看后退出）直接进登录页
            val guideRoute = if (GuidePrefs.isCompleted(appContext)) "login" else "guide"
            navController.safeNavigate(guideRoute) { popUpTo(0) { inclusive = true } }
        }
    }

    // 定时脚本结果通知点击：等启动跳转完成后导航到对应运行控制台
    LaunchedEffect(pendingOpenRoute.value, uiState.isDatabaseReady) {
        if (!uiState.isDatabaseReady) return@LaunchedEffect
        val route = pendingOpenRoute.value ?: return@LaunchedEffect
        pendingOpenRoute.value = null
        delay(400)
        // 使用直接导航：safeNavigate 有 350ms 防连点节流，会把启动阶段的跳转静默吞掉
        runCatching {
            navController.navigate(route) { launchSingleTop = true }
        }
    }

    // 自动重登确认失败（密码错误等认证类原因，非网络）：回到该面板的登录页让用户重新认证
    LaunchedEffect(uiState.reloginPanelId) {
        val pid = uiState.reloginPanelId ?: return@LaunchedEffect
        viewModel.clearForceRelogin()
        navController.safeNavigate("login?panelId=$pid") { launchSingleTop = true }
    }

    fun safePopBack() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastNavTimestamp < 300L) return
        lastNavTimestamp = now
        try {
            if (navController.previousBackStackEntry != null && navController.currentDestination?.route != "main_flow") {
                navController.popBackStack()
            } else {
                navController.safeNavigate("main_flow") {
                    popUpTo("main_flow") { inclusive = false }
                    launchSingleTop = true
                }
            }
        } catch (e: Exception) {
            // Safe guard
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val isMainRoute = backStackEntry?.destination?.route == "main_flow"

    // 调试控制台：页面进入即创建「操作链路」，页面数据加载请求会归入该链路
    LaunchedEffect(backStackEntry?.id) {
        val route = backStackEntry?.destination?.route ?: return@LaunchedEffect
        AppLogger.onScreenChanged(routeDisplayName(route), route)
    }

    // 全局提示队列：相同文案去重合并（正在展示或已排队则忽略），由独立协程逐条展示，
    // 避免上一条 Snackbar 未结束时被新消息取消或连续弹多条重复提示。
    val queueLock = remember { Any() }
    val pendingMessages = remember { ArrayDeque<String>() }
    val wakeSignal = remember { Channel<Unit>(Channel.CONFLATED) }
    LaunchedEffect(uiState.toastMessage) {
        val message = uiState.toastMessage ?: return@LaunchedEffect
        val isDuplicate = synchronized(queueLock) {
            snackbarHostState.currentSnackbarData?.visuals?.message == message ||
                pendingMessages.contains(message)
        }
        if (!isDuplicate) {
            synchronized(queueLock) { pendingMessages.addLast(message) }
            wakeSignal.trySend(Unit)
        }
        viewModel.clearToast(message)
    }
    LaunchedEffect(Unit) {
        for (ignored in wakeSignal) {
            while (true) {
                val next = synchronized(queueLock) {
                    if (pendingMessages.isEmpty()) null else pendingMessages.removeFirst()
                } ?: break
                snackbarHostState.showSnackbar(
                    message = next,
                    withDismissAction = true,
                    duration = SnackbarDuration.Short
                )
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    NavHost(
        navController = navController,
        startDestination = "main_flow",
        enterTransition = {
            slideIntoContainer(
                towards = AnimatedContentTransitionScope.SlideDirection.Start,
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
            ) + fadeIn(animationSpec = tween(260))
        },
        exitTransition = {
            slideOutOfContainer(
                towards = AnimatedContentTransitionScope.SlideDirection.Start,
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
            ) + fadeOut(animationSpec = tween(180))
        },
        popEnterTransition = {
            slideIntoContainer(
                towards = AnimatedContentTransitionScope.SlideDirection.End,
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
            ) + fadeIn(animationSpec = tween(260))
        },
        popExitTransition = {
            slideOutOfContainer(
                towards = AnimatedContentTransitionScope.SlideDirection.End,
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
            ) + fadeOut(animationSpec = tween(180))
        }
    ) {
        composable(
            route = "guide?replay={replay}",
            arguments = listOf(
                navArgument("replay") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { backStackEntry ->
            val replay = backStackEntry.arguments?.getBoolean("replay") ?: false
            GuideScreen(
                replay = replay,
                localScriptEnabled = localScriptFeature.enabled,
                viewModel = viewModel,
                onFinish = {
                    if (replay) {
                        // 设置页重看：原路返回，不再改写启动跳转
                        navController.popBackStack()
                    } else {
                        navController.safeNavigate("login") { popUpTo(0) { inclusive = true } }
                    }
                },
                onBack = if (replay) ({ navController.popBackStack() }) else null
            )
        }

        composable(
            route = "login?panelId={panelId}",
            arguments = listOf(
                navArgument("panelId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val panelId = backStackEntry.arguments?.getString("panelId")
            val editingPanel = remember(panelId, uiState.panels) {
                if (panelId != null) uiState.panels.firstOrNull { it.id == panelId } else null
            }
            LoginScreen(
                viewModel = viewModel,
                editPanel = editingPanel,
                onBack = if (navController.previousBackStackEntry != null) {
                    { safePopBack() }
                } else null,
                onEnterLocalMode = localScriptFeature.localModeRoute?.let { route ->
                    { navController.safeNavigate(route) }
                },
                onLoginSuccess = {
                    navController.safeNavigate("main_flow") { popUpTo("login") { inclusive = true } }
                }
            )
        }

        composable("main_flow") {
            MainFlowScreen(
                viewModel = viewModel,
                onNavigateToLogin = { navController.safeNavigate("login") },
                onOpenPanelManager = { navController.safeNavigate("panel_manager") },
                onOpenTaskDetail = { taskId -> navController.safeNavigate("task_detail/$taskId") },
                onOpenLogScreen = { taskNameOrId ->
                    val encoded = Uri.encode(taskNameOrId)
                    navController.safeNavigate("log_viewer?title=$encoded&taskId=$encoded")
                },
                onOpenScriptEditorScreen = { scriptPath ->
                    val encoded = Uri.encode(scriptPath)
                    navController.safeNavigate("standalone_editor/$encoded")
                },
                onOpenDepsScreen = { navController.safeNavigate("standalone_deps") },
                onOpenLoginLogsScreen = { navController.safeNavigate("login_logs") },
                onOpenServerLogsScreen = { navController.safeNavigate("server_logs") },
                onOpenDashboardScreen = { navController.safeNavigate("dashboard") },
                onOpenBackupScreen = { navController.safeNavigate("backup_restore") },
                onOpenDevConsoleScreen = { navController.safeNavigate("developer_console") },
                onOpenLogHistoryScreen = { navController.safeNavigate("execution_history") },
                onOpenSystemSettingsScreen = { navController.safeNavigate("system_settings") },
                onOpenPermissionsScreen = { navController.safeNavigate("app_permissions") },
                onOpenSubscriptionsScreen = { navController.safeNavigate("subscriptions") },
                onOpenAppsScreen = { navController.safeNavigate("baihu_apps") },
                onOpenLocalScriptsScreen = {
                    // standard 变体未启用本地脚本，入口不响应
                    localScriptFeature.localModeRoute?.let { navController.safeNavigate(it) }
                },
                onOpenLanReceiverScreen = { navController.safeNavigate("lan_receiver") },
                onOpenOtherSettingsScreen = { navController.safeNavigate("other_settings") },
                onOpenEnvRules = { navController.safeNavigate("env_rules") },
                localScriptEnabled = localScriptFeature.enabled,
                onNavigateToCreateScript = { navController.safeNavigate("create_script") }
            )
        }

        composable("baihu_apps") {
            BaihuAppsScreen(
                viewModel = viewModel,
                onBack = { safePopBack() }
            )
        }

        composable("create_script") {
            val existingDirs = extractDirectories(uiState.scriptTree)
            CreateScriptScreen(
                viewModel = viewModel,
                existingDirs = existingDirs,
                onBack = { safePopBack() }
            )
        }

        composable(
            route = "log_viewer?title={title}&taskId={taskId}&path={path}&running={running}",
            arguments = listOf(
                navArgument("title") { type = NavType.StringType; defaultValue = "执行日志" },
                navArgument("taskId") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("path") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("running") { type = NavType.BoolType; defaultValue = false }
            )
        ) { backStackEntry ->
            val title = Uri.decode(backStackEntry.arguments?.getString("title") ?: "执行日志")
            val taskId = backStackEntry.arguments?.getString("taskId")?.let { Uri.decode(it) }
            val path = backStackEntry.arguments?.getString("path")?.let { Uri.decode(it) }
            val running = backStackEntry.arguments?.getBoolean("running") ?: false

            LogViewerScreen(
                title = title,
                taskId = taskId ?: "",
                logPath = path ?: "",
                taskRunning = running,
                viewModel = viewModel,
                onBack = { safePopBack() }
            )
        }

        composable("login_logs") {
            LoginLogsScreen(viewModel = viewModel, onBack = { safePopBack() })
        }

        composable("dashboard") {
            DashboardScreen(viewModel = viewModel, onBack = { safePopBack() })
        }

        composable("backup_restore") {
            BackupRestoreScreen(viewModel = viewModel, onBack = { safePopBack() })
        }

        // 分段规则页：轻量转场（水平滑入 1/3 屏 + 淡入，约 200ms）
        composable(
            route = "env_rules",
            enterTransition = {
                slideInHorizontally(initialOffsetX = { it / 3 }) + fadeIn(animationSpec = tween(200))
            }
        ) {
            EnvRulesScreen(
                envNames = uiState.envs.map { it.name }.distinct().filter { it.isNotBlank() },
                onBack = { safePopBack() }
            )
        }

        composable("server_logs") {
            ServerLogsScreen(
                viewModel = viewModel,
                onBack = { safePopBack() },
                onOpenLogViewer = { title, path ->
                    val encTitle = Uri.encode(title)
                    val encPath = Uri.encode(path)
                    navController.safeNavigate("log_viewer?title=$encTitle&path=$encPath")
                }
            )
        }

        composable("developer_console") {
            DeveloperConsoleScreen(viewModel = viewModel, onBack = { safePopBack() })
        }

        composable("panel_manager") {
            PanelManagerScreen(
                viewModel = viewModel,
                onBack = { safePopBack() },
                onNavigateToAddPanel = { navController.safeNavigate("login") },
                onNavigateToSwitchAccount = { panel ->
                    navController.safeNavigate("login?panelId=${panel.id}")
                },
                onAllPanelsDeleted = {
                    navController.safeNavigate("login") { popUpTo("panel_manager") { inclusive = true } }
                }
            )
        }

        composable(
            route = "execution_history?taskId={taskId}",
            arguments = listOf(
                navArgument("taskId") { type = NavType.StringType; nullable = true; defaultValue = null }
            )
        ) { backStackEntry ->
            val taskId = backStackEntry.arguments?.getString("taskId")?.takeIf { it.isNotBlank() && it != "null" }
            ExecutionHistoryScreen(
                taskId = taskId,
                viewModel = viewModel,
                onBack = { safePopBack() },
                onOpenLogViewer = { title, logPath, logTaskId, isRunning ->
                    val encTitle = Uri.encode(title)
                    val encPath = Uri.encode(logPath)
                    val encTaskId = Uri.encode(logTaskId)
                    navController.safeNavigate("log_viewer?title=$encTitle&path=$encPath&taskId=$encTaskId&running=$isRunning")
                }
            )
        }

        composable(
            route = "task_detail/{taskId}",
            arguments = listOf(navArgument("taskId") { type = NavType.StringType })
        ) { backStackEntry ->
            val taskId = backStackEntry.arguments?.getString("taskId") ?: ""
            CompactTaskDetailScreen(
                taskId = taskId,
                viewModel = viewModel,
                onBack = { safePopBack() },
                onOpenScriptEditor = { scriptPath ->
                    val encoded = Uri.encode(scriptPath)
                    navController.safeNavigate("standalone_editor/$encoded")
                },
                onOpenLog = { title, tId, isRunning ->
                    val encTitle = Uri.encode(title)
                    val encId = Uri.encode(tId)
                    navController.safeNavigate("log_viewer?title=$encTitle&taskId=$encId&running=$isRunning")
                },
                onOpenHistory = { tId ->
                    navController.safeNavigate("execution_history?taskId=$tId")
                }
            )
        }

        composable(
            route = "standalone_editor/{scriptName}",
            arguments = listOf(navArgument("scriptName") { type = NavType.StringType })
        ) { backStackEntry ->
            val rawArg = backStackEntry.arguments?.getString("scriptName") ?: ""
            val scriptName = Uri.decode(rawArg)
            val uiStateValue = viewModel.uiState.collectAsState()
            var scriptContent by remember(scriptName) {
                mutableStateOf(uiStateValue.value.scriptViewerCache[scriptName] ?: "")
            }
            val loadError = uiStateValue.value.scriptViewerError
                ?.takeIf { uiStateValue.value.scriptViewerErrorPath == scriptName }
            LaunchedEffect(scriptName) {
                if (uiStateValue.value.scriptViewerCache[scriptName].isNullOrBlank()) {
                    viewModel.readScript(scriptName) { content -> scriptContent = content }
                } else {
                    scriptContent = uiStateValue.value.scriptViewerCache[scriptName] ?: ""
                }
            }
            StandaloneScriptEditorScreen(
                scriptName = scriptName,
                initialContent = scriptContent,
                loadError = loadError,
                isLoading = uiStateValue.value.scriptViewerLoadingPath == scriptName,
                isSaving = uiStateValue.value.savingScriptPath == scriptName,
                onRetry = {
                    viewModel.readScript(scriptName) { content -> scriptContent = content }
                },
                viewModel = viewModel,
                onSave = { updatedContent, done ->
                    viewModel.saveScript(scriptName, updatedContent, done)
                },
                onAddToTask = { name, command, schedule -> viewModel.createTask(name, command, schedule) },
                onBack = { safePopBack() }
            )
        }

        composable("standalone_deps") {
            StandaloneDepsScreen(viewModel = viewModel, onBack = { safePopBack() })
        }

        // 本地脚本路由由变体 feature 注册（full：完整路由；standard：空实现）
        localScriptFeature.installRoutes(
            nav = this,
            openRoute = { route -> navController.safeNavigate(route) },
            popBack = { safePopBack() },
            switchToRemote = { navigateToRemoteMode() },
            onToggleTheme = { viewModel.toggleTheme() },
            onOpenBackup = { navController.safeNavigate("backup_restore") },
            onOpenOtherSettings = { navController.safeNavigate("other_settings") },
            onOpenDevConsole = {
                viewModel.ensureDevModeEnabled()
                navController.safeNavigate("developer_console")
            },
            onOpenPermissions = { navController.safeNavigate("app_permissions") }
        )

        composable("system_settings") {
            val currentPanel = uiState.panels.getOrNull(uiState.selectedPanelIndex)
            SystemSettingsScreen(
                viewModel = viewModel,
                panelType = currentPanel?.type ?: PanelType.BAIHU,
                dashboard = viewModel.getCachedDashboard(),
                onBack = { safePopBack() }
            )
        }

        composable("other_settings") {
            OtherSettingsScreen(
                viewModel = viewModel,
                onBack = { safePopBack() },
                onOpenPermissions = { navController.safeNavigate("app_permissions") },
                onOpenDevLog = { navController.safeNavigate("developer_console") },
                onReplayGuide = { navController.safeNavigate("guide?replay=true") }
            )
        }

        composable("lan_receiver") {
            LanReceiverScreen(
                viewModel = viewModel,
                localScriptFeature = localScriptFeature,
                onBack = { safePopBack() }
            )
        }

        composable("app_permissions") {
            AppPermissionsScreen(onBack = { safePopBack() })
        }

        composable("subscriptions") {
            SubscriptionsScreen(viewModel = viewModel, onBack = { safePopBack() })
        }
    }

    SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .navigationBarsPadding()
            .padding(bottom = if (isMainRoute) 84.dp else 8.dp)
    ) { snackbarData ->
        // Material3 默认 Snackbar 在深色模式下使用 inverseSurface（浅白底），显式适配深色高对比样式；
        // 同时支持上下滑动手势快速关闭提示条
        val isDark = uiState.isDarkTheme
        val density = LocalDensity.current
        val dismissThresholdPx = with(density) { 36.dp.toPx() }
        var dragOffsetY by remember(snackbarData) { mutableFloatStateOf(0f) }
        var isDragging by remember(snackbarData) { mutableStateOf(false) }
        val animatedOffsetY by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (isDragging) dragOffsetY else 0f,
            label = "snackbar_drag_y"
        )
        val effectiveY = if (isDragging) dragOffsetY else animatedOffsetY
        val dragAlpha = (1f - (abs(effectiveY) / (dismissThresholdPx * 1.6f))).coerceIn(0.25f, 1f)

        Snackbar(
            snackbarData = snackbarData,
            shape = RoundedCornerShape(10.dp),
            containerColor = if (isDark) MaterialTheme.colorScheme.surfaceContainerHighest else Color(0xFF2A302D),
            contentColor = if (isDark) MaterialTheme.colorScheme.onSurface else Color(0xFFF2F5F1),
            actionColor = MaterialTheme.colorScheme.primary,
            actionContentColor = MaterialTheme.colorScheme.primary,
            dismissActionContentColor = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFFB8C4BE),
            modifier = Modifier
                .offset { IntOffset(0, effectiveY.roundToInt()) }
                .graphicsLayer { alpha = dragAlpha }
                .pointerInput(snackbarData) {
                    detectVerticalDragGestures(
                        onDragStart = { isDragging = true },
                        onDragEnd = {
                            isDragging = false
                            if (abs(dragOffsetY) >= dismissThresholdPx) {
                                snackbarData.dismiss()
                            } else {
                                dragOffsetY = 0f
                            }
                        },
                        onDragCancel = {
                            isDragging = false
                            dragOffsetY = 0f
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            dragOffsetY += dragAmount
                        }
                    )
                }
                .then(
                    if (isDark) {
                        Modifier.border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            shape = RoundedCornerShape(10.dp)
                        )
                    } else Modifier
                )
        )
    }
    }
}
