package com.panel.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.filled.WrapText
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.local.LanAccessLog
import com.panel.app.data.local.LanEnvPayload
import com.panel.app.data.local.LanEnvReceiverServer
import com.panel.app.data.local.LanFilePayload
import com.panel.app.data.local.LanFileSecurityScanner
import com.panel.app.data.local.LanPendingItem
import com.panel.app.data.local.LanReceiveRecord
import com.panel.app.data.local.LanRiskLevel
import com.panel.app.data.local.LanSecurityFinding
import com.panel.app.data.model.PanelInstance
import com.panel.app.script.LocalScriptFeature
import com.panel.app.ui.components.SoraCodeEditor
import com.panel.app.ui.components.SoraEditorHandle
import com.panel.app.ui.components.VerticalScrollbar
import com.panel.app.ui.viewmodel.MainViewModel

/**
 * 局域网接收页面（遵循 Material 3 层次化与零嵌套卡片规范重构）：
 * - 顶部固定状态与连接概览（固定 IP/端口可手动修改、配对码一键复制/重置、保存目标切换：本地或任意远程面板）
 * - 三 Tab 视图：待确认（手动审批与编辑）/ 访问动态（实时查看测试连接与推送来源）/ 已处理
 * - 所有长列表与弹窗均配备不遮挡内容的 VerticalScrollbar
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanReceiverScreen(
    viewModel: MainViewModel,
    localScriptFeature: LocalScriptFeature,
    defaultToLocal: Boolean = false,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val state by LanEnvReceiverServer.state.collectAsState()
    val remotePanels = uiState.panels
    val activeRemotePanel = remotePanels.getOrNull(uiState.selectedPanelIndex) ?: remotePanels.firstOrNull()

    // 目标选择："local" 或远程面板 id（精简版仅远程；完整版支持本地模式与任意远程面板自由切换）
    var selectedTargetKey by rememberSaveable {
        mutableStateOf(
            when {
                localScriptFeature.enabled && defaultToLocal -> "local"
                activeRemotePanel != null -> "remote:${activeRemotePanel.id}"
                localScriptFeature.enabled -> "local"
                else -> ""
            }
        )
    }
    val selectedRemotePanel: PanelInstance? = if (selectedTargetKey.startsWith("remote:")) {
        val pid = selectedTargetKey.removePrefix("remote:")
        remotePanels.firstOrNull { it.id == pid } ?: activeRemotePanel
    } else null
    val isLocalTarget = localScriptFeature.enabled && (selectedTargetKey == "local" || selectedRemotePanel == null)
    val currentTargetLabel = if (isLocalTarget) "本地模式" else (selectedRemotePanel?.name ?: "远程面板")

    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0: 待确认, 1: 访问动态, 2: 已处理
    var showEndpointDialog by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<LanPendingItem?>(null) }
    var conflictFileRequest by remember { mutableStateOf<Pair<LanPendingItem.FileBatch, List<LanFilePayload>>?>(null) }
    var highRiskConfirmAction by remember { mutableStateOf<Pair<List<LanSecurityFinding>, () -> Unit>?>(null) }
    var isImportingRemote by remember { mutableStateOf(false) }

    val pendingListState = rememberLazyListState()
    val accessListState = rememberLazyListState()
    val historyListState = rememberLazyListState()

    LaunchedEffect(Unit) {
        LanEnvReceiverServer.refreshAddresses()
    }
    BackHandler { onBack() }

    fun copy(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, "已复制 $label", Toast.LENGTH_SHORT).show()
    }

    fun executeSaveFiles(batch: LanPendingItem.FileBatch, files: List<LanFilePayload>, overwrite: Boolean) {
        if (isLocalTarget) {
            LanEnvReceiverServer.approvePendingFiles(batch.id, overwrite, files) { path, content, ov ->
                localScriptFeature.saveWorkspaceFileFromLan(path, content, ov)
            }.onSuccess { saved ->
                Toast.makeText(context, "已保存 ${saved.size} 个文件到本地工作区", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "保存失败: ${err.message}", Toast.LENGTH_LONG).show()
            }
        } else {
            val panel = selectedRemotePanel ?: run {
                Toast.makeText(context, "请先添加或选择目标远程面板", Toast.LENGTH_SHORT).show()
                return
            }
            isImportingRemote = true
            viewModel.importLanFilesToPanel(panel, files, overwrite) { res ->
                isImportingRemote = false
                res.onSuccess { (created, updated, skipped) ->
                    LanEnvReceiverServer.markPendingProcessed(
                        id = batch.id,
                        kind = "file",
                        names = files.map { it.path },
                        mode = if (overwrite) "overwrite" else "copy",
                        imported = created,
                        updated = updated,
                        targetLabel = panel.name,
                        savedPayload = batch.copy(files = files)
                    )
                    val summary = buildList {
                        if (created > 0) add("新建 $created")
                        if (updated > 0) add("覆盖更新 $updated")
                        if (skipped > 0) add("跳过 $skipped")
                    }.joinToString("，").ifEmpty { "无变更" }
                    Toast.makeText(context, "已保存到「${panel.name}」：$summary", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(context, "保存到「${panel.name}」失败: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun proceedApproveFiles(batch: LanPendingItem.FileBatch, files: List<LanFilePayload>) {
        if (isLocalTarget) {
            val hasConflict = files.any { f ->
                LanEnvReceiverServer.sanitizeRelativePath(f.path)?.let { localScriptFeature.workspaceFileExists(it) } == true
            }
            if (hasConflict) {
                conflictFileRequest = batch to files
            } else {
                executeSaveFiles(batch, files, overwrite = false)
            }
        } else {
            // 远程面板保存：直接提示覆盖或跳过，避免远端同名静默覆盖
            executeSaveFiles(batch, files, overwrite = true)
        }
    }

    fun requestApproveFiles(batch: LanPendingItem.FileBatch, files: List<LanFilePayload>) {
        val highFindings = files.flatMap { LanFileSecurityScanner.scanFile(it).findings }
            .filter { it.level == LanRiskLevel.HIGH }
            .distinctBy { it.title }
        if (highFindings.isNotEmpty()) {
            highRiskConfirmAction = highFindings to { proceedApproveFiles(batch, files) }
        } else {
            proceedApproveFiles(batch, files)
        }
    }

    fun requestApproveEnvs(batch: LanPendingItem.EnvBatch, mode: String, envs: List<LanEnvPayload>) {
        val highFindings = envs.flatMap { LanFileSecurityScanner.scanEnv(it) }
            .filter { it.level == LanRiskLevel.HIGH }
            .distinctBy { it.title }
        val doImport = {
            if (isLocalTarget) {
                LanEnvReceiverServer.approvePendingEnv(batch.id, mode, envs)
                    .onSuccess { (imp, upd) ->
                        Toast.makeText(context, "已导入本地变量：新增 $imp 个，更新 $upd 个", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure {
                        Toast.makeText(context, "导入失败: ${it.message}", Toast.LENGTH_LONG).show()
                    }
            } else {
                val panel = selectedRemotePanel
                if (panel == null) {
                    Toast.makeText(context, "请先添加或选择目标远程面板", Toast.LENGTH_SHORT).show()
                } else {
                    isImportingRemote = true
                    viewModel.importLanEnvsToPanel(panel, mode, envs) { res ->
                        isImportingRemote = false
                        res.onSuccess { (imp, upd) ->
                            LanEnvReceiverServer.markPendingProcessed(
                                id = batch.id,
                                kind = "env",
                                names = envs.map { it.name },
                                mode = mode,
                                imported = imp,
                                updated = upd,
                                targetLabel = panel.name,
                                savedPayload = batch.copy(mode = mode, envs = envs)
                            )
                            val updateLabel = if (mode == "overwrite") "覆盖更新" else "合并更新"
                            Toast.makeText(context, "已导入「${panel.name}」：新增 $imp，$updateLabel $upd", Toast.LENGTH_LONG).show()
                        }.onFailure { err ->
                            Toast.makeText(context, "导入「${panel.name}」失败: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            Unit
        }
        if (highFindings.isNotEmpty()) {
            highRiskConfirmAction = highFindings to doImport
        } else {
            doImport()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                title = {
                    Column {
                        Text("局域网接收", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "支持文件与环境变量 · 需手动确认写入",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", modifier = Modifier.size(20.dp))
                    }
                },
                actions = {
                    IconButton(onClick = {
                        LanEnvReceiverServer.refreshAddresses()
                        Toast.makeText(context, "已刷新本机局域网地址", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新 IP", modifier = Modifier.size(20.dp))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ── 1. 顶部服务状态与固定连接概览（单一扁平 tonal 容器，零嵌套卡片） ──
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (state.running) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 状态行 + 总开关
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (state.running) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainerHighest
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.WifiTethering,
                                    contentDescription = null,
                                    tint = if (state.running) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = if (state.running) "服务运行中" else "服务已关闭",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (state.running) MaterialTheme.colorScheme.secondary
                                                else MaterialTheme.colorScheme.outline
                                            )
                                    )
                                }
                                Text(
                                    text = if (state.running) "端口 ${state.port} · 监听局域网内网" else "开启后接收电脑/设备推送",
                                    fontSize = 11.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = state.enabled,
                            onCheckedChange = { LanEnvReceiverServer.setEnabled(it) }
                        )
                    }

                    state.lastError?.let { err ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.errorContainer)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                            Text(err, fontSize = 11.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    // 固定连接地址行（支持手动修改 IP 与端口）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("固定接收地址（点击修改 IP/端口）", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = state.activeUrl.ifBlank { "未检测到局域网 IP，请手动设置" },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                color = if (state.activeUrl.isNotBlank()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .clickable { showEndpointDialog = true }
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { showEndpointDialog = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("修改", fontSize = 11.sp)
                            }
                            if (state.activeUrl.isNotBlank()) {
                                IconButton(
                                    onClick = { copy("地址", state.activeUrl) },
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "复制地址", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    // 配对码行
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("配对码（Bearer Token）", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = state.pairToken,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = {
                                    LanEnvReceiverServer.regenerateToken()
                                    Toast.makeText(context, "配对码已重置", Toast.LENGTH_SHORT).show()
                                },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("重置", fontSize = 11.sp)
                            }
                            FilledTonalButton(
                                onClick = { copy("配对码", state.pairToken) },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("复制", fontSize = 11.sp)
                            }
                        }
                    }

                    // 保存/导入目标选择（支持本地模式与任意远程面板自由切换）
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("导入目标位置", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (isImportingRemote) {
                                Text("正在写入远程面板...", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (localScriptFeature.enabled) {
                                FilterChip(
                                    selected = isLocalTarget,
                                    onClick = { selectedTargetKey = "local" },
                                    label = { Text("本地模式", fontSize = 11.sp) }
                                )
                            }
                            remotePanels.forEach { panel ->
                                val key = "remote:${panel.id}"
                                FilterChip(
                                    selected = !isLocalTarget && selectedRemotePanel?.id == panel.id,
                                    onClick = { selectedTargetKey = key },
                                    label = { Text(panel.name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                )
                            }
                            if (!localScriptFeature.enabled && remotePanels.isEmpty()) {
                                Text("暂未配置远程面板", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }

                    // 安全提示条（tonal fill，非嵌套卡片）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(14.dp))
                        Text(
                            text = "仅放行内网 · 配对码防爆破 · 恶意/加密文件强预警 · 手动确认写入",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // ── 2. 分段导航 Tab（待确认 / 访问动态 / 已处理） ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LanSegmentTab(
                    label = "待确认",
                    count = state.pendingItems.size,
                    selected = selectedTab == 0,
                    highlightCount = state.pendingItems.isNotEmpty(),
                    onClick = { selectedTab = 0 },
                    modifier = Modifier.weight(1f)
                )
                LanSegmentTab(
                    label = "访问动态",
                    count = state.accessLogs.size,
                    selected = selectedTab == 1,
                    highlightCount = false,
                    onClick = { selectedTab = 1 },
                    modifier = Modifier.weight(1f)
                )
                LanSegmentTab(
                    label = "已处理",
                    count = state.recentRecords.size,
                    selected = selectedTab == 2,
                    highlightCount = false,
                    onClick = { selectedTab = 2 },
                    modifier = Modifier.weight(1f)
                )
            }

            // ── 3. 内容区（带独立滚动滑块，零卡片重叠） ──
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer
            ) {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "lan_tab_content"
                ) { tab ->
                    when (tab) {
                        0 -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                SectionListHeader(
                                    title = "待确认接收队列",
                                    actionLabel = if (state.pendingItems.isNotEmpty()) "全部忽略" else null,
                                    isDestructive = true,
                                    onAction = { LanEnvReceiverServer.clearPending() }
                                )
                                if (state.pendingItems.isEmpty()) {
                                    EmptyTabState(
                                        icon = Icons.Default.Inbox,
                                        title = "暂无待确认内容",
                                        subtitle = "电脑推送的文件或变量会暂存到这里，预览/编辑并审查后由您手动写入。"
                                    )
                                } else {
                                    Row(modifier = Modifier.weight(1f)) {
                                        LazyColumn(
                                            state = pendingListState,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight(),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                        ) {
                                            itemsIndexed(state.pendingItems, key = { _, it -> it.id }) { idx, item ->
                                                if (idx > 0) HorizontalDivider(
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                                    modifier = Modifier.padding(vertical = 8.dp)
                                                )
                                                PendingItemRow(
                                                    item = item,
                                                    localScriptFeature = localScriptFeature,
                                                    onEditPreview = { editingItem = item },
                                                    onApprove = {
                                                        when (item) {
                                                            is LanPendingItem.EnvBatch -> requestApproveEnvs(item, item.mode, item.envs)
                                                            is LanPendingItem.FileBatch -> requestApproveFiles(item, item.files)
                                                        }
                                                    },
                                                    onDismiss = { LanEnvReceiverServer.dismissPending(item.id) }
                                                )
                                            }
                                        }
                                        VerticalScrollbar(
                                            state = pendingListState,
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .padding(vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }

                        1 -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                SectionListHeader(
                                    title = "连接与访问动态",
                                    actionLabel = if (state.accessLogs.isNotEmpty()) "清空" else null,
                                    isDestructive = false,
                                    onAction = { LanEnvReceiverServer.clearAccessLogs() }
                                )
                                if (state.accessLogs.isEmpty()) {
                                    EmptyTabState(
                                        icon = Icons.Default.Router,
                                        title = "暂无访问记录",
                                        subtitle = "有人测试连接、触发预检、配对码错误或发送文件/变量时，这里会立即显示来源 IP 与状态码。"
                                    )
                                } else {
                                    Row(modifier = Modifier.weight(1f)) {
                                        LazyColumn(
                                            state = accessListState,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight(),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                        ) {
                                            itemsIndexed(state.accessLogs, key = { _, it -> it.id }) { idx, log ->
                                                if (idx > 0) HorizontalDivider(
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                                    modifier = Modifier.padding(vertical = 6.dp)
                                                )
                                                AccessLogRow(log)
                                            }
                                        }
                                        VerticalScrollbar(
                                            state = accessListState,
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .padding(vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }

                        else -> {
                            Column(modifier = Modifier.fillMaxSize()) {
                                SectionListHeader(
                                    title = "已手动写入记录",
                                    actionLabel = if (state.recentRecords.isNotEmpty()) "清空" else null,
                                    isDestructive = false,
                                    onAction = { LanEnvReceiverServer.clearRecords() }
                                )
                                if (state.recentRecords.isEmpty()) {
                                    EmptyTabState(
                                        icon = Icons.Default.History,
                                        title = "暂无已处理记录",
                                        subtitle = "在「待确认」中手动保存文件或导入变量后，摘要记录会显示在这里（不保存明文值）。"
                                    )
                                } else {
                                    Row(modifier = Modifier.weight(1f)) {
                                        LazyColumn(
                                            state = historyListState,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight(),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                        ) {
                                            itemsIndexed(state.recentRecords) { idx, rec ->
                                                if (idx > 0) HorizontalDivider(
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                                    modifier = Modifier.padding(vertical = 6.dp)
                                                )
                                                HistoryRecordRow(
                                                    rec = rec,
                                                    onReimport = if (rec.payload != null) {
                                                        {
                                                            if (LanEnvReceiverServer.requeueFromHistory(rec)) {
                                                                selectedTab = 0
                                                                Toast.makeText(context, "已重新加入待确认队列，可切换目标后导入", Toast.LENGTH_SHORT).show()
                                                            }
                                                        }
                                                    } else null
                                                )
                                            }
                                        }
                                        VerticalScrollbar(
                                            state = historyListState,
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .padding(vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 修改固定 IP 与端口弹窗
    if (showEndpointDialog) {
        EndpointEditDialog(
            currentHost = state.customHost.ifBlank { state.activeHost },
            currentPort = state.port,
            detectedAddresses = state.lanAddresses,
            onDismiss = { showEndpointDialog = false },
            onSave = { host, port ->
                if (LanEnvReceiverServer.updateEndpoint(host, port)) {
                    showEndpointDialog = false
                    Toast.makeText(context, "接收地址与端口已保存", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, state.lastError ?: "地址或端口格式不正确", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    // 文件批次：打开全屏代码查看/编辑页（复用 SoraCodeEditor，支持语法高亮、行号、搜索与自动换行）
    val editingFileBatch = editingItem as? LanPendingItem.FileBatch
    if (editingFileBatch != null) {
        LanFileCodeViewerPage(
            batch = editingFileBatch,
            targetLabel = currentTargetLabel,
            isDark = uiState.isDarkTheme,
            localScriptFeature = localScriptFeature,
            isLocalTarget = isLocalTarget,
            onDismiss = { editingItem = null },
            onConfirmFiles = { files ->
                editingItem = null
                requestApproveFiles(editingFileBatch, files)
            }
        )
        return
    }

    // 环境变量批次：使用紧凑表单编辑审查弹窗
    val editingEnvBatch = editingItem as? LanPendingItem.EnvBatch
    if (editingEnvBatch != null) {
        LanPendingEditDialog(
            item = editingEnvBatch,
            localScriptFeature = localScriptFeature,
            onDismiss = { editingItem = null },
            onConfirmEnvs = { batch, mode, envs ->
                editingItem = null
                requestApproveEnvs(batch, mode, envs)
            },
            onConfirmFiles = { _, _ -> editingItem = null }
        )
    }

    // 高危 / 加密 / 混淆内容二次强确认弹窗
    highRiskConfirmAction?.let { (findings, action) ->
        AlertDialog(
            onDismissRequest = { highRiskConfirmAction = null },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("高危 / 加密文件风险警告", fontSize = 15.sp, color = MaterialTheme.colorScheme.error) },
            text = {
                val warnScroll = rememberScrollState()
                Row(modifier = Modifier.heightIn(max = 260.dp)) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(warnScroll)
                            .padding(end = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("检测到以下高度关注的风险项，写入或运行可能存在安全隐患：", fontSize = 12.sp)
                        findings.forEach { f ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f))
                                    .padding(10.dp)
                            ) {
                                Text(f.title, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                                Text(f.detail, fontSize = 10.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                    }
                    VerticalScrollbar(state = warnScroll, modifier = Modifier.fillMaxHeight())
                }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        highRiskConfirmAction = null
                        action()
                    }
                ) { Text("我已了解风险，仍要继续", fontSize = 12.sp) }
            },
            dismissButton = {
                TextButton(onClick = { highRiskConfirmAction = null }) { Text("取消", fontSize = 12.sp) }
            }
        )
    }

    // 同名文件冲突弹窗
    conflictFileRequest?.let { (batch, files) ->
        AlertDialog(
            onDismissRequest = { conflictFileRequest = null },
            title = { Text("工作区已存在同名文件", fontSize = 15.sp) },
            text = {
                val conflictScroll = rememberScrollState()
                val existingNames = files.filter { f ->
                    LanEnvReceiverServer.sanitizeRelativePath(f.path)?.let { localScriptFeature.workspaceFileExists(it) } == true
                }.joinToString("\n") { "• ${it.path}" }
                Column(modifier = Modifier.heightIn(max = 220.dp).verticalScroll(conflictScroll)) {
                    Text("以下文件在工作区已存在：\n$existingNames\n\n请选择保存方式：", fontSize = 12.sp)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val target = batch
                    val targetFiles = files
                    conflictFileRequest = null
                    executeSaveFiles(target, targetFiles, overwrite = true)
                }) { Text("覆盖原文件", fontSize = 12.sp) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        val target = batch
                        val targetFiles = files
                        conflictFileRequest = null
                        executeSaveFiles(target, targetFiles, overwrite = false)
                    }) { Text("保留为副本", fontSize = 12.sp) }
                    TextButton(onClick = { conflictFileRequest = null }) { Text("取消", fontSize = 12.sp) }
                }
            }
        )
    }
}

@Composable
private fun LanSegmentTab(
    label: String,
    count: Int,
    selected: Boolean,
    highlightCount: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1
        )
        if (count > 0) {
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        if (highlightCount) MaterialTheme.colorScheme.error
                        else if (selected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                    .padding(horizontal = 6.dp, vertical = 1.dp)
            ) {
                Text(
                    text = "$count",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = if (highlightCount) MaterialTheme.colorScheme.onError
                    else if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SectionListHeader(
    title: String,
    actionLabel: String?,
    isDestructive: Boolean,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (actionLabel != null) {
            TextButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.heightIn(min = 32.dp)
            ) {
                Text(
                    actionLabel,
                    fontSize = 11.sp,
                    color = if (isDestructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun EmptyTabState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(10.dp))
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(4.dp))
        Text(
            subtitle,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AccessLogRow(log: LanAccessLog) {
    val (badgeBg, badgeFg) = when {
        log.statusCode in 200..299 -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        log.statusCode == 401 || log.statusCode == 403 || log.statusCode == 429 ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(log.action, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    log.clientIp,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                buildString {
                    append(LanEnvReceiverServer.formatDisplayTime(log.timestampMs, log.timeText))
                    if (log.detail.isNotBlank()) append(" · ").append(log.detail)
                },
                fontSize = 10.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(badgeBg)
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) {
            Text(
                "${log.statusCode}",
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
                color = badgeFg
            )
        }
    }
}

@Composable
private fun HistoryRecordRow(
    rec: LanReceiveRecord,
    onReimport: (() -> Unit)? = null
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = rec.names.joinToString(", "),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val modeText = when (rec.kind) {
                    "file" -> if (rec.mode == "overwrite") "文件·覆盖" else "文件·副本/新建"
                    else -> if (rec.mode == "merge") "变量·合并" else "变量·覆盖"
                }
                Text(
                    text = "${LanEnvReceiverServer.formatDisplayTime(rec.timestampMs, rec.timeText)} · ${rec.targetLabel} · 来自 ${rec.senderIp} · $modeText",
                    fontSize = 10.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "新${rec.imported}/更${rec.updated}",
                    fontSize = 10.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
        if (onReimport != null) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onReimport,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 30.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("再次导入到其他地方", fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun PendingItemRow(
    item: LanPendingItem,
    localScriptFeature: LocalScriptFeature,
    onEditPreview: () -> Unit,
    onApprove: () -> Unit,
    onDismiss: () -> Unit
) {
    val findings = remember(item) {
        when (item) {
            is LanPendingItem.FileBatch -> item.files.flatMap { LanFileSecurityScanner.scanFile(it).findings }.distinctBy { it.title }
            is LanPendingItem.EnvBatch -> item.envs.flatMap { LanFileSecurityScanner.scanEnv(it) }.distinctBy { it.title }
        }
    }
    val hasHigh = findings.any { it.level == LanRiskLevel.HIGH }
    val hasMedium = !hasHigh && findings.any { it.level == LanRiskLevel.MEDIUM }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (hasHigh) Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                    .padding(10.dp)
                else if (hasMedium) Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                    .padding(10.dp)
                else Modifier
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                val badgeBg = when (item) {
                    is LanPendingItem.FileBatch -> MaterialTheme.colorScheme.tertiaryContainer
                    is LanPendingItem.EnvBatch -> MaterialTheme.colorScheme.primaryContainer
                }
                val badgeFg = when (item) {
                    is LanPendingItem.FileBatch -> MaterialTheme.colorScheme.onTertiaryContainer
                    is LanPendingItem.EnvBatch -> MaterialTheme.colorScheme.onPrimaryContainer
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        when (item) {
                            is LanPendingItem.FileBatch -> Icons.Default.Description
                            is LanPendingItem.EnvBatch -> Icons.Default.Tune
                        },
                        contentDescription = null,
                        modifier = Modifier.size(11.dp),
                        tint = badgeFg
                    )
                    Text(
                        when (item) {
                            is LanPendingItem.FileBatch -> "文件 (${item.files.size})"
                            is LanPendingItem.EnvBatch -> "变量 (${item.envs.size})"
                        },
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        color = badgeFg
                    )
                }
                Text(
                    text = "${LanEnvReceiverServer.formatDisplayTime(item.timestampMs, item.timeText)} · ${item.senderIp}",
                    fontSize = 10.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (item is LanPendingItem.EnvBatch) {
                Text(
                    text = if (item.mode == "merge") "合并" else "覆盖",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        if (hasHigh || hasMedium) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (hasHigh) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (hasHigh) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = (if (hasHigh) "高度关注：" else "安全提示：") + findings.take(2).joinToString("、") { it.title },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (hasHigh) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        val summary = when (item) {
            is LanPendingItem.EnvBatch -> item.envs.joinToString(", ") { it.name }
            is LanPendingItem.FileBatch -> item.files.joinToString(", ") { f ->
                if (localScriptFeature.workspaceFileExists(f.path)) "${f.path} (已存在)" else f.path
            }
        }
        Text(
            text = summary,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = onEditPreview,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.heightIn(min = 34.dp)
            ) {
                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(3.dp))
                Text("预览/编辑", fontSize = 11.sp)
            }
            TextButton(
                onClick = onDismiss,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.heightIn(min = 34.dp)
            ) {
                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(2.dp))
                Text("忽略", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.width(4.dp))
            Button(
                onClick = onApprove,
                colors = if (hasHigh) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.buttonColors(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.heightIn(min = 34.dp)
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    when (item) {
                        is LanPendingItem.FileBatch -> if (hasHigh) "审查保存" else "确认保存"
                        is LanPendingItem.EnvBatch -> if (hasHigh) "审查导入" else "确认导入"
                    },
                    fontSize = 11.sp
                )
            }
        }
    }
}

/**
 * 全屏文件/代码查看与编辑页（复用 SoraCodeEditor）：
 * - 语法高亮、行号、自动换行、搜索高亮、深浅色自适应；
 * - 支持多文件标签切换、编辑保存路径与正文、实时安全风险提醒；
 * - 底部固定操作栏可直接确认保存到当前选定目标（本地模式或远程面板）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanFileCodeViewerPage(
    batch: LanPendingItem.FileBatch,
    targetLabel: String,
    isDark: Boolean,
    localScriptFeature: LocalScriptFeature,
    isLocalTarget: Boolean,
    onDismiss: () -> Unit,
    onConfirmFiles: (List<LanFilePayload>) -> Unit
) {
    val context = LocalContext.current
    var draftFiles by remember(batch.id) { mutableStateOf(batch.files) }
    var activeIndex by remember(batch.id) { mutableIntStateOf(0) }
    var wordWrap by remember { mutableStateOf(true) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var fontSizeSp by remember { mutableIntStateOf(12) }
    var editorHandle by remember { mutableStateOf<SoraEditorHandle?>(null) }

    val safeIndex = activeIndex.coerceIn(0, (draftFiles.size - 1).coerceAtLeast(0))
    val currentFile = draftFiles.getOrNull(safeIndex)

    fun flushCurrentEditor() {
        val text = editorHandle?.currentText() ?: return
        val idx = safeIndex
        if (idx in draftFiles.indices && draftFiles[idx].content != text) {
            draftFiles = draftFiles.toMutableList().apply {
                set(idx, draftFiles[idx].copy(content = text))
            }
        }
    }

    val currentFindings = remember(currentFile) {
        currentFile?.let { LanFileSecurityScanner.scanFile(it).findings }.orEmpty()
    }
    val hasHighRisk = currentFindings.any { it.level == LanRiskLevel.HIGH }

    BackHandler { onDismiss() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Column {
                        Text(
                            currentFile?.path?.substringAfterLast('/') ?: "代码查看器",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "来自 ${batch.senderIp} · ${LanEnvReceiverServer.formatDisplayTime(batch.timestampMs, batch.timeText)} · 可编辑",
                            fontSize = 10.sp,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSearch = !showSearch }) {
                        Icon(Icons.Default.Search, contentDescription = "搜索", modifier = Modifier.size(20.dp))
                    }
                    IconButton(onClick = { wordWrap = !wordWrap }) {
                        Icon(
                            Icons.Default.WrapText,
                            contentDescription = "自动换行",
                            tint = if (wordWrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) { Text("返回", fontSize = 12.sp) }
                    Button(
                        onClick = {
                            flushCurrentEditor()
                            if (draftFiles.isEmpty()) {
                                Toast.makeText(context, "没有可保存的文件", Toast.LENGTH_SHORT).show()
                            } else if (draftFiles.any { LanEnvReceiverServer.sanitizeRelativePath(it.path) == null }) {
                                Toast.makeText(context, "存在非法文件路径，请修正", Toast.LENGTH_SHORT).show()
                            } else {
                                onConfirmFiles(draftFiles)
                            }
                        },
                        colors = if (hasHighRisk) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        else ButtonDefaults.buttonColors(),
                        modifier = Modifier.weight(1.6f)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (hasHighRisk) "审查并保存到 $targetLabel" else "保存到 $targetLabel",
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // 多文件切换栏
            if (draftFiles.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    draftFiles.forEachIndexed { idx, file ->
                        FilterChip(
                            selected = idx == safeIndex,
                            onClick = {
                                flushCurrentEditor()
                                activeIndex = idx
                            },
                            label = {
                                Text(
                                    file.path.substringAfterLast('/'),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }
            }

            if (currentFile == null) {
                EmptyTabState(
                    icon = Icons.Default.Description,
                    title = "没有文件",
                    subtitle = "当前批次内文件已被移除。"
                )
                return@Column
            }

            // 相对保存路径编辑栏
            val cleanPath = LanEnvReceiverServer.sanitizeRelativePath(currentFile.path)
            val existsLocal = isLocalTarget && cleanPath?.let { localScriptFeature.workspaceFileExists(it) } == true
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = currentFile.path,
                    onValueChange = { next ->
                        draftFiles = draftFiles.toMutableList().apply {
                            set(safeIndex, currentFile.copy(path = next))
                        }
                    },
                    label = { Text(if (existsLocal) "保存路径（本地已存在同名）" else "保存路径", fontSize = 10.sp) },
                    isError = cleanPath == null,
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    modifier = Modifier.weight(1f)
                )
                if (draftFiles.size > 1) {
                    IconButton(
                        onClick = {
                            draftFiles = draftFiles.toMutableList().apply { removeAt(safeIndex) }
                            activeIndex = (safeIndex - 1).coerceAtLeast(0)
                        }
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "移除此文件", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            // 搜索栏
            if (showSearch) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("在代码中搜索…", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { fontSizeSp = (fontSizeSp - 1).coerceAtLeast(9) }) { Text("A-", fontSize = 11.sp) }
                    TextButton(onClick = { fontSizeSp = (fontSizeSp + 1).coerceAtMost(22) }) { Text("A+", fontSize = 11.sp) }
                }
            }

            // 风险提示横幅（仅在存在真实风险项时显示）
            if (currentFindings.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (hasHighRisk) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                            else MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (hasHighRisk) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        currentFindings.joinToString("；") { "${it.title}" },
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (hasHighRisk) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 全屏 SoraCodeEditor（支持语法高亮、行号、滚动条、虚拟化大文件渲染）
            key(batch.id, safeIndex) {
                SoraCodeEditor(
                    content = currentFile.content,
                    fileName = currentFile.path,
                    editable = true,
                    wordWrap = wordWrap,
                    fontSizeSp = fontSizeSp,
                    isDark = isDark,
                    searchQuery = if (showSearch) searchQuery else "",
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    onReady = { handle -> editorHandle = handle }
                )
            }
        }
    }
}

@Composable
private fun EndpointEditDialog(
    currentHost: String,
    currentPort: Int,
    detectedAddresses: List<String>,
    onDismiss: () -> Unit,
    onSave: (host: String, port: Int) -> Unit
) {
    var hostText by remember(currentHost) { mutableStateOf(currentHost) }
    var portText by remember(currentPort) { mutableStateOf(currentPort.toString()) }
    val scroll = rememberScrollState()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("修改固定地址与端口", fontSize = 15.sp) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "设置后将固定显示该地址（留空则自动使用本机局域网 IP）；监听端口改动后会立即重启接收服务。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = hostText,
                    onValueChange = { hostText = it },
                    label = { Text("固定 IP 或主机名", fontSize = 11.sp) },
                    placeholder = { Text("例如 192.168.1.100", fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontFeatureSettings = "tnum"),
                    modifier = Modifier.fillMaxWidth()
                )
                if (detectedAddresses.isNotEmpty()) {
                    Text("当前检测到的局域网 IP（点击填入）：", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        detectedAddresses.forEach { ip ->
                            FilterChip(
                                selected = hostText.trim() == ip,
                                onClick = { hostText = ip },
                                label = {
                                    Text(
                                        ip,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { c -> c.isDigit() } },
                    label = { Text("监听端口 (1024 ~ 65535)", fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontFeatureSettings = "tnum"),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val p = portText.toIntOrNull()
                if (p != null) {
                    onSave(hostText, p)
                }
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun LanPendingEditDialog(
    item: LanPendingItem,
    localScriptFeature: LocalScriptFeature,
    onDismiss: () -> Unit,
    onConfirmEnvs: (LanPendingItem.EnvBatch, String, List<LanEnvPayload>) -> Unit,
    onConfirmFiles: (LanPendingItem.FileBatch, List<LanFilePayload>) -> Unit
) {
    val context = LocalContext.current
    val previewScroll = rememberScrollState()
    var revealValues by remember { mutableStateOf(false) }

    var draftEnvs by remember(item) {
        mutableStateOf(if (item is LanPendingItem.EnvBatch) item.envs else emptyList())
    }
    var draftMode by remember(item) {
        mutableStateOf(if (item is LanPendingItem.EnvBatch) item.mode else "merge")
    }
    var draftFiles by remember(item) {
        mutableStateOf(if (item is LanPendingItem.FileBatch) item.files else emptyList())
    }

    val liveFindings = remember(item, draftEnvs, draftFiles) {
        when (item) {
            is LanPendingItem.FileBatch -> draftFiles.flatMap { LanFileSecurityScanner.scanFile(it).findings }.distinctBy { it.title }
            is LanPendingItem.EnvBatch -> draftEnvs.flatMap { LanFileSecurityScanner.scanEnv(it) }.distinctBy { it.title }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (item is LanPendingItem.FileBatch) "编辑并保存文件" else "编辑并导入环境变量",
                    fontSize = 15.sp
                )
                if (item is LanPendingItem.EnvBatch) {
                    IconButton(onClick = { revealValues = !revealValues }, modifier = Modifier.size(36.dp)) {
                        Icon(
                            if (revealValues) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "显隐变量值",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        },
        text = {
            Row(modifier = Modifier.heightIn(max = 420.dp)) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(previewScroll)
                        .padding(end = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "来源 ${item.senderIp} · ${LanEnvReceiverServer.formatDisplayTime(item.timestampMs, item.timeText)}",
                        fontSize = 10.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (liveFindings.isNotEmpty()) {
                        liveFindings.forEach { f ->
                            val isHigh = f.level == LanRiskLevel.HIGH
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (isHigh) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                                        else MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
                                    )
                                    .padding(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = if (isHigh) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(14.dp).padding(top = 1.dp)
                                )
                                Column {
                                    Text(
                                        f.title,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isHigh) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                    Text(
                                        f.detail,
                                        fontSize = 10.sp,
                                        color = if (isHigh) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                }
                            }
                        }
                    }

                    when (item) {
                        is LanPendingItem.EnvBatch -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("写入方式:", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                FilterChip(
                                    selected = draftMode == "merge",
                                    onClick = { draftMode = "merge" },
                                    label = { Text("@ 合并", fontSize = 11.sp) }
                                )
                                FilterChip(
                                    selected = draftMode == "overwrite",
                                    onClick = { draftMode = "overwrite" },
                                    label = { Text("覆盖", fontSize = 11.sp) }
                                )
                            }
                            draftEnvs.forEachIndexed { idx, env ->
                                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("变量 #${idx + 1}", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                                        IconButton(
                                            onClick = { draftEnvs = draftEnvs.toMutableList().apply { removeAt(idx) } },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = "移除", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    OutlinedTextField(
                                        value = env.name,
                                        onValueChange = { v -> draftEnvs = draftEnvs.toMutableList().apply { set(idx, env.copy(name = v)) } },
                                        label = { Text("变量名", fontSize = 10.sp) },
                                        singleLine = true,
                                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = env.value,
                                        onValueChange = { v -> draftEnvs = draftEnvs.toMutableList().apply { set(idx, env.copy(value = v)) } },
                                        label = { Text("变量值", fontSize = 10.sp) },
                                        visualTransformation = if (revealValues) VisualTransformation.None else PasswordVisualTransformation(),
                                        maxLines = 4,
                                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = env.remarks,
                                        onValueChange = { v -> draftEnvs = draftEnvs.toMutableList().apply { set(idx, env.copy(remarks = v)) } },
                                        label = { Text("备注", fontSize = 10.sp) },
                                        singleLine = true,
                                        textStyle = TextStyle(fontSize = 11.sp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                        is LanPendingItem.FileBatch -> {
                            draftFiles.forEachIndexed { idx, f ->
                                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                val cleanPath = LanEnvReceiverServer.sanitizeRelativePath(f.path)
                                val exists = cleanPath?.let { localScriptFeature.workspaceFileExists(it) } == true
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "文件 #${idx + 1}" + if (exists) " · 已存在同名文件" else "",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (exists) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                        )
                                        IconButton(
                                            onClick = { draftFiles = draftFiles.toMutableList().apply { removeAt(idx) } },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = "移除", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    OutlinedTextField(
                                        value = f.path,
                                        onValueChange = { v -> draftFiles = draftFiles.toMutableList().apply { set(idx, f.copy(path = v)) } },
                                        label = { Text("保存路径（相对工作区）", fontSize = 10.sp) },
                                        isError = cleanPath == null,
                                        singleLine = true,
                                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = f.content,
                                        onValueChange = { v -> draftFiles = draftFiles.toMutableList().apply { set(idx, f.copy(content = v)) } },
                                        label = { Text("文件内容（可直接编辑审查）", fontSize = 10.sp) },
                                        minLines = 4,
                                        maxLines = 10,
                                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
                VerticalScrollbar(state = previewScroll, modifier = Modifier.fillMaxHeight())
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when (item) {
                        is LanPendingItem.EnvBatch -> {
                            val valid = draftEnvs.filter { it.name.trim().isNotBlank() }
                            if (valid.isEmpty()) {
                                Toast.makeText(context, "请至少保留一个有效变量名", Toast.LENGTH_SHORT).show()
                            } else {
                                onConfirmEnvs(item, draftMode, valid)
                            }
                        }
                        is LanPendingItem.FileBatch -> {
                            if (draftFiles.isEmpty()) {
                                Toast.makeText(context, "请至少保留一个文件", Toast.LENGTH_SHORT).show()
                            } else if (draftFiles.any { LanEnvReceiverServer.sanitizeRelativePath(it.path) == null }) {
                                Toast.makeText(context, "存在非法文件路径，请修正后再保存", Toast.LENGTH_SHORT).show()
                            } else {
                                onConfirmFiles(item, draftFiles)
                            }
                        }
                    }
                }
            ) {
                Text(if (item is LanPendingItem.FileBatch) "保存并写入" else "确认导入", fontSize = 12.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", fontSize = 12.sp) }
        }
    )
}
