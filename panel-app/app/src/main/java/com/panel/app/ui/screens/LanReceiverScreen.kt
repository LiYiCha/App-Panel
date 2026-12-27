package com.panel.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.local.LanEnvPayload
import com.panel.app.data.local.LanEnvReceiverServer
import com.panel.app.data.local.LanFilePayload
import com.panel.app.data.local.LanFileSecurityScanner
import com.panel.app.data.local.LanPendingItem
import com.panel.app.data.local.LanRiskLevel
import com.panel.app.data.local.LanSecurityFinding
import com.panel.app.script.LocalScriptFeature
import com.panel.app.ui.components.VerticalScrollbar

/**
 * 独立二级页面：局域网接收（支持环境变量与工作区文件，全部需手动编辑/确认后写入，内置恶意与加密文件高危提醒）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanReceiverScreen(
    localScriptFeature: LocalScriptFeature,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val state by LanEnvReceiverServer.state.collectAsState()
    val scrollState = rememberScrollState()
    var showPortDialog by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<LanPendingItem?>(null) }
    var conflictFileRequest by remember { mutableStateOf<Pair<LanPendingItem.FileBatch, List<LanFilePayload>>?>(null) }
    var highRiskConfirmAction by remember { mutableStateOf<Pair<List<LanSecurityFinding>, () -> Unit>?>(null) }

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
        LanEnvReceiverServer.approvePendingFiles(batch.id, overwrite, files) { path, content, ov ->
            localScriptFeature.saveWorkspaceFileFromLan(path, content, ov)
        }.onSuccess { saved ->
            Toast.makeText(context, "已保存 ${saved.size} 个文件到工作区", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(context, "保存失败: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun proceedApproveFiles(batch: LanPendingItem.FileBatch, files: List<LanFilePayload>) {
        val hasConflict = files.any { f ->
            LanEnvReceiverServer.sanitizeRelativePath(f.path)?.let { localScriptFeature.workspaceFileExists(it) } == true
        }
        if (hasConflict) {
            conflictFileRequest = batch to files
        } else {
            executeSaveFiles(batch, files, overwrite = false)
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
            LanEnvReceiverServer.approvePendingEnv(batch.id, mode, envs)
                .onSuccess { (imp, upd) ->
                    Toast.makeText(context, "已导入变量：新增 $imp 个，更新 $upd 个", Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(context, "导入失败: ${it.message}", Toast.LENGTH_LONG).show()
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
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                title = {
                    Column {
                        Text("局域网接收", fontSize = 15.sp, style = MaterialTheme.typography.titleMedium)
                        Text("文件与环境变量 · 编辑审查后手动写入", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", modifier = Modifier.size(18.dp))
                    }
                },
                actions = {
                    IconButton(onClick = { LanEnvReceiverServer.refreshAddresses() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新 IP", modifier = Modifier.size(18.dp))
                    }
                }
            )
        }
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(scrollState)
                    .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. 开关与运行状态卡
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                Surface(
                                    color = if (state.running) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Default.WifiTethering,
                                            contentDescription = null,
                                            tint = if (state.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Column {
                                    Text(
                                        text = if (state.running) "接收服务运行中" else "接收服务已关闭",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (state.running) "监听端口 ${state.port} · 仅内网 + 防爆破 + 手动确认" else "开启后可接收局域网推送的文件与变量",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = state.enabled,
                                onCheckedChange = { LanEnvReceiverServer.setEnabled(it) }
                            )
                        }

                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(14.dp))
                                Text(
                                    text = "安全检测已启用：自动识别恶意命令、加密/混淆载荷与危险扩展名，高危内容需二次确认。",
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        state.lastError?.let { err ->
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = err,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                // 2. 待确认接收队列（支持编辑后保存/导入 + 安全风险醒目预警）
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "待确认接收 (${state.pendingItems.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (state.pendingItems.isNotEmpty()) {
                                TextButton(
                                    onClick = { LanEnvReceiverServer.clearPending() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text("全部忽略", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }

                        if (state.pendingItems.isEmpty()) {
                            Text(
                                "暂无待确认内容。其他设备推送的文件或变量会先暂存到这里，支持预览、编辑与安全审查后手动确认写入。",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            state.pendingItems.forEachIndexed { idx, item ->
                                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                PendingItemCard(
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
                    }
                }

                // 3. 连接地址与配对码
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("连接信息", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            TextButton(onClick = { showPortDialog = true }) {
                                Text("端口: ${state.port}", fontSize = 11.sp)
                            }
                        }

                        if (state.lanAddresses.isEmpty()) {
                            Text(
                                text = "未检测到局域网 IPv4，请确认设备已连接 Wi-Fi 或开启热点",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            state.lanAddresses.forEach { ip ->
                                val url = "http://$ip:${state.port}"
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(url, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                                        IconButton(onClick = { copy("地址", url) }, modifier = Modifier.size(34.dp)) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "复制地址", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("配对码（Bearer Token）", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = state.pairToken,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 2.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(
                                    onClick = { LanEnvReceiverServer.regenerateToken() },
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Text("重置", fontSize = 11.sp)
                                }
                                Button(
                                    onClick = { copy("配对码", state.pairToken) },
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Text("复制", fontSize = 11.sp)
                                }
                            }
                        }

                        Text(
                            text = "支持接口：POST /api/envs/import（环境变量）与 POST /api/files/import（工作区文件），均需携带 Authorization: Bearer <配对码>。",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // 4. 已确认历史记录
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "已处理记录 (${state.recentRecords.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (state.recentRecords.isNotEmpty()) {
                                IconButton(
                                    onClick = { LanEnvReceiverServer.clearRecords() },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = "清空", modifier = Modifier.size(16.dp))
                                }
                            }
                        }

                        if (state.recentRecords.isEmpty()) {
                            Text("暂无已确认写入的记录。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            state.recentRecords.forEachIndexed { idx, rec ->
                                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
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
                                            text = "${rec.timeText} · 来自 ${rec.senderIp} · $modeText",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = if (rec.kind == "file") "写${rec.imported}" else "增${rec.imported}/更${rec.updated}",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            VerticalScrollbar(
                state = scrollState,
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(vertical = 4.dp)
            )
        }
    }

    // 编辑审查弹窗（支持直接修改路径/内容/变量名/值/备注/合并方式 + 实时风险提示 + 滚动滑块）
    editingItem?.let { item ->
        LanPendingEditDialog(
            item = item,
            localScriptFeature = localScriptFeature,
            onDismiss = { editingItem = null },
            onConfirmEnvs = { batch, mode, envs ->
                editingItem = null
                requestApproveEnvs(batch, mode, envs)
            },
            onConfirmFiles = { batch, files ->
                editingItem = null
                requestApproveFiles(batch, files)
            }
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
                            .padding(end = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "检测到以下高度关注的风险项，写入或运行可能存在安全隐患或无法审查其真实行为：",
                            fontSize = 12.sp
                        )
                        findings.forEach { f ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Text(f.title, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                                    Text(f.detail, fontSize = 10.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                                }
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

    // 同名文件冲突弹窗（由用户明确选择覆盖还是保留副本）
    conflictFileRequest?.let { (batch, files) ->
        AlertDialog(
            onDismissRequest = { conflictFileRequest = null },
            title = { Text("工作区已存在同名文件", fontSize = 15.sp) },
            text = {
                val existingNames = files.filter { f ->
                    LanEnvReceiverServer.sanitizeRelativePath(f.path)?.let { localScriptFeature.workspaceFileExists(it) } == true
                }.joinToString("\n") { "• ${it.path}" }
                Text("以下文件在工作区已存在：\n$existingNames\n\n请选择保存方式：", fontSize = 12.sp)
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

    if (showPortDialog) {
        var portText by remember(state.port) { mutableStateOf(state.port.toString()) }
        AlertDialog(
            onDismissRequest = { showPortDialog = false },
            title = { Text("修改监听端口", fontSize = 15.sp) },
            text = {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { c -> c.isDigit() } },
                    label = { Text("范围 1024 ~ 65535") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val p = portText.toIntOrNull()
                    if (p != null && LanEnvReceiverServer.updatePort(p)) {
                        showPortDialog = false
                    } else {
                        Toast.makeText(context, "请输入 1024~65535 的端口", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showPortDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun PendingItemCard(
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
    val borderColor = when {
        hasHigh -> MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
        hasMedium -> Color(0xFFF59E0B).copy(alpha = 0.65f)
        else -> Color.Transparent
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (hasHigh || hasMedium) Modifier
                    .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                    .padding(10.dp)
                else Modifier.padding(vertical = 4.dp)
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
                Surface(
                    color = when (item) {
                        is LanPendingItem.FileBatch -> MaterialTheme.colorScheme.tertiaryContainer
                        is LanPendingItem.EnvBatch -> MaterialTheme.colorScheme.primaryContainer
                    },
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val badgeFg = when (item) {
                            is LanPendingItem.FileBatch -> MaterialTheme.colorScheme.onTertiaryContainer
                            is LanPendingItem.EnvBatch -> MaterialTheme.colorScheme.onPrimaryContainer
                        }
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
                            color = badgeFg
                        )
                    }
                }
                Text(
                    text = "${item.timeText} · ${item.senderIp}",
                    fontSize = 10.sp,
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
            Surface(
                color = if (hasHigh) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f) else Color(0xFFFEF3C7),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (hasHigh) MaterialTheme.colorScheme.error else Color(0xFFD97706),
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = (if (hasHigh) "高度关注：" else "安全提示：") + findings.take(2).joinToString("、") { it.title },
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (hasHigh) MaterialTheme.colorScheme.error else Color(0xFF92400E),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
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
                modifier = Modifier.height(30.dp)
            ) {
                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(3.dp))
                Text("预览/编辑", fontSize = 11.sp)
            }
            TextButton(
                onClick = onDismiss,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(30.dp)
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
                modifier = Modifier.height(30.dp)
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
                    IconButton(onClick = { revealValues = !revealValues }, modifier = Modifier.size(28.dp)) {
                        Icon(
                            if (revealValues) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "显隐变量值",
                            modifier = Modifier.size(16.dp)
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
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "来源 ${item.senderIp} · ${item.timeText}（可修改或删除单项后再确认）",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (liveFindings.isNotEmpty()) {
                        liveFindings.forEach { f ->
                            val isHigh = f.level == LanRiskLevel.HIGH
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isHigh) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f) else Color(0xFFFEF3C7),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = if (isHigh) MaterialTheme.colorScheme.error else Color(0xFFD97706),
                                        modifier = Modifier.size(14.dp).padding(top = 1.dp)
                                    )
                                    Column {
                                        Text(
                                            f.title,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isHigh) MaterialTheme.colorScheme.error else Color(0xFF92400E)
                                        )
                                        Text(
                                            f.detail,
                                            fontSize = 10.sp,
                                            color = if (isHigh) MaterialTheme.colorScheme.onErrorContainer else Color(0xFF78350F)
                                        )
                                    }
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
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("变量 #${idx + 1}", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                                            IconButton(
                                                onClick = { draftEnvs = draftEnvs.toMutableList().apply { removeAt(idx) } },
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = "移除", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                                            }
                                        }
                                        OutlinedTextField(
                                            value = env.name,
                                            onValueChange = { v ->
                                                draftEnvs = draftEnvs.toMutableList().apply { set(idx, env.copy(name = v)) }
                                            },
                                            label = { Text("变量名", fontSize = 10.sp) },
                                            singleLine = true,
                                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        OutlinedTextField(
                                            value = env.value,
                                            onValueChange = { v ->
                                                draftEnvs = draftEnvs.toMutableList().apply { set(idx, env.copy(value = v)) }
                                            },
                                            label = { Text("变量值", fontSize = 10.sp) },
                                            visualTransformation = if (revealValues) VisualTransformation.None else PasswordVisualTransformation(),
                                            maxLines = 4,
                                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        OutlinedTextField(
                                            value = env.remarks,
                                            onValueChange = { v ->
                                                draftEnvs = draftEnvs.toMutableList().apply { set(idx, env.copy(remarks = v)) }
                                            },
                                            label = { Text("备注", fontSize = 10.sp) },
                                            singleLine = true,
                                            textStyle = TextStyle(fontSize = 11.sp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                        is LanPendingItem.FileBatch -> {
                            draftFiles.forEachIndexed { idx, f ->
                                val cleanPath = LanEnvReceiverServer.sanitizeRelativePath(f.path)
                                val exists = cleanPath?.let { localScriptFeature.workspaceFileExists(it) } == true
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "文件 #${idx + 1}" + if (exists) " · 已存在同名文件" else "",
                                                fontSize = 10.sp,
                                                color = if (exists) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                            )
                                            IconButton(
                                                onClick = { draftFiles = draftFiles.toMutableList().apply { removeAt(idx) } },
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = "移除", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                                            }
                                        }
                                        OutlinedTextField(
                                            value = f.path,
                                            onValueChange = { v ->
                                                draftFiles = draftFiles.toMutableList().apply { set(idx, f.copy(path = v)) }
                                            },
                                            label = { Text("保存路径（相对工作区）", fontSize = 10.sp) },
                                            isError = cleanPath == null,
                                            singleLine = true,
                                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        OutlinedTextField(
                                            value = f.content,
                                            onValueChange = { v ->
                                                draftFiles = draftFiles.toMutableList().apply { set(idx, f.copy(content = v)) }
                                            },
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
