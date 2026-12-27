package com.panel.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.model.UnifiedEnv
import com.panel.app.data.parser.UniversalEnvParser
import com.google.gson.Gson

import com.panel.app.ui.components.SearchPillField
import com.panel.app.ui.components.StatusBadge
import com.panel.app.ui.components.StatusTone
import com.panel.app.ui.shared.EnvListItem
import com.panel.app.ui.shared.EnvListPage
import okhttp3.OkHttpClient
import com.panel.app.ui.viewmodel.MainViewModel
import java.util.concurrent.TimeUnit
import okhttp3.Request

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnvsScreen(
    viewModel: MainViewModel,
    showCreateDialog: Boolean = false,
    onDismissCreateDialog: () -> Unit = {},
    showImportDialog: Boolean = false,
    onDismissImportDialog: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val uiState by viewModel.uiState.collectAsState()
    val envList = uiState.envs

    var editingEnv by remember { mutableStateOf<UnifiedEnv?>(null) }
    var subItemEditingEnv by remember { mutableStateOf<UnifiedEnv?>(null) }
    var deletingEnv by remember { mutableStateOf<UnifiedEnv?>(null) }
    var exportingEnvIds by remember { mutableStateOf<List<String>?>(null) }

    val fetchScope = rememberCoroutineScope()

    LaunchedEffect(showCreateDialog) {
        if (showCreateDialog) {
            editingEnv = UnifiedEnv("new_" + System.currentTimeMillis(), "", "", "")
            onDismissCreateDialog()
        }
    }

    val sharedEnvItems = remember(envList) {
        envList.map { env ->
            EnvListItem(
                id = env.id,
                name = env.name,
                value = env.value,
                remarks = env.remarks.orEmpty(),
                enabled = env.enabled,
                secret = false,
                pinned = env.isPinned,
                selected = env.selected
            )
        }
    }
    val selectedEnvIds = remember(envList) { envList.filter { it.selected }.map { it.id }.toSet() }

    EnvListPage(
        items = sharedEnvItems,
        batchMode = uiState.isEnvBatchMode,
        selectedIds = selectedEnvIds,
        onSelect = { viewModel.toggleEnvSelection(it) },
        onSelectAll = { viewModel.selectAllEnvs(it) },
        onToggleEnabled = { id, enabled -> viewModel.toggleEnv(id, enabled) },
        onCopy = { env ->
            clipboardManager.setText(AnnotatedString(env.value))
            Toast.makeText(context, "全量明文变量已复制到剪贴板！", Toast.LENGTH_SHORT).show()
        },
        onEdit = { env -> editingEnv = envList.find { it.id == env.id } },
        onSubEdit = { env -> subItemEditingEnv = envList.find { it.id == env.id } },
        onPin = { env -> envList.find { it.id == env.id }?.let { viewModel.pinEnv(it.id, !it.isPinned) } },
        onDelete = { env -> deletingEnv = envList.find { it.id == env.id } },
        onMove = { id, from, to -> viewModel.moveEnvToServer(id, from, to) },
        isRefreshing = uiState.isLoading,
        onRefresh = { viewModel.refreshEnvs() },
        emptyText = "暂无环境变量，可点击上方新建或智能导入",
        onBatchEnable = { ids -> viewModel.batchToggleEnvs(ids, true) },
        onBatchDisable = { ids -> viewModel.batchToggleEnvs(ids, false) },
        onBatchDelete = { ids -> viewModel.batchDeleteEnvs(ids) },
        onBatchExport = { ids -> exportingEnvIds = ids },
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
    )

    // 1. 编辑环境变量 Modal
    editingEnv?.let { targetEnv ->
        EditEnvDialog(
            env = targetEnv,
            onDismiss = { editingEnv = null },
            onSave = { updated ->
                viewModel.saveEnv(updated)
                editingEnv = null
            },
            onOpenSubItemEditor = {
                subItemEditingEnv = targetEnv
                editingEnv = null
            }
        )
    }

    // 2. 变量分段/子项拆解修改器 (修复单字段安全保存)
    subItemEditingEnv?.let { targetEnv ->
        SubItemEditorDialog(
            envName = targetEnv.name,
            value = targetEnv.value,
            onDismiss = { subItemEditingEnv = null },
            onSave = { assembledVal ->
                val updated = targetEnv.copy(value = assembledVal)
                viewModel.saveEnv(updated)
                subItemEditingEnv = null
            }
        )
    }

    // 3. 删除确认 Modal
    deletingEnv?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingEnv = null },
            title = { Text("删除环境变量", fontSize = 15.sp) },
            text = { Text("确定要删除环境变量 [${target.name}] 吗？", fontSize = 12.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteEnv(target.id)
                        deletingEnv = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("确定删除", fontSize = 12.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingEnv = null }) { Text("取消", fontSize = 12.sp) }
            }
        )
    }

    // 4. 智能多格式导入 Modal
    if (showImportDialog) {
        SmartEnvImportDialog(
            onDismiss = onDismissImportDialog,
            onImport = { rawText, splitAt ->
                val parsed = UniversalEnvParser.parseText(rawText, splitAt)
                if (parsed.isNotEmpty()) {
                    viewModel.addEnvs(parsed)
                    onDismissImportDialog()
                } else {
                    Toast.makeText(context, "未识别到有效的 KEY=VALUE 文本！", Toast.LENGTH_SHORT).show()
                }
            },
            onFetchRules = { url ->
                fetchScope.launch {
                    runCatching {
                        val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
                        val request = Request.Builder().url(url).get().build()
                        client.newCall(request).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val body = resp.body?.string() ?: ""
                                val rules = Gson().fromJson(body, Array<UniversalEnvParser.Rule>::class.java).toList()
                                UniversalEnvParser.loadCustomRules(rules)
                                Toast.makeText(context, "解析规则已更新：${rules.size} 条", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "加载规则失败：HTTP ${resp.code}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }.onFailure { e ->
                        Toast.makeText(context, "加载规则异常：${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    // 5. 导出 JSON Modal
    exportingEnvIds?.let { ids ->
        val envs = uiState.envs.filter { it.id in ids }
        val json = envs.joinToString(",\n") { e ->
            """  {"name": "${e.name.replace("\"", "\\\"")}",
               "value": "${e.value.replace("\"", "\\\"")}",
               "remarks": "${(e.remarks ?: "").replace("\"", "\\\"")}",
               "enabled": ${e.enabled}}"""
        }
        AlertDialog(
            onDismissRequest = { exportingEnvIds = null },
            title = { Text("导出环境变量 JSON", fontSize = 15.sp) },
            text = {
                Column {
                    Text("共 ${envs.size} 个变量，已导出为 JSON 格式：", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                            .verticalScroll(rememberScrollState()),
                        contentAlignment = Alignment.TopStart
                    ) {
                        Text(
                            text = "[\n$json\n]",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            clipboardManager.setText(AnnotatedString("[\n$json\n]"))
                            Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                            exportingEnvIds = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制 JSON", fontSize = 12.sp)
                    }
                    TextButton(onClick = { exportingEnvIds = null }) { Text("关闭", fontSize = 12.sp) }
                }
            }
        )
    }
}

@Composable
fun EnvCard(
    env: UnifiedEnv,
    modifier: Modifier = Modifier,
    dragModifier: Modifier = Modifier,
    isBatchMode: Boolean = false,
    onSelect: () -> Unit = {},
    onToggleEnable: (Boolean) -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onSubEdit: () -> Unit,
    onPin: () -> Unit = {},
    onDelete: () -> Unit,
    isDragging: Boolean = false
) {
    Surface(
        modifier = modifier
            .border(
                width = if (isDragging) 2.dp else 0.8.dp,
                color = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(8.dp)
            ),
        shape = RoundedCornerShape(8.dp),
        color = if (isDragging) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f) else MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 左缘状态色条：启用=绿 / 禁用=灰，与任务卡同一套视觉语言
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
            // 拖拽把手：小号低对比「⋮⋮」样式，长按拖动排序（批量模式置灰）
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .then(dragModifier),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.DragHandle,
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
                // 第一行：变量名（13sp 加粗）、状态微型徽标、备注标签、开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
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
                        if (!env.remarks.isNullOrBlank()) {
                            Text(
                                text = "(${env.remarks})",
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

                // 第二行：值（12sp 等宽代码字体、点击复制）+ 紧凑行内操作按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier
                            .weight(1f)
                    ) {
                        Text(
                            text = env.value.trimStart('=').ifEmpty { "(空值)" },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(Modifier.width(6.dp))

                    // 常驻主价值动作「分段」+「更多」溢出菜单（复制/编辑/置顶/删除），行内不再铺 5 个按钮
                    var showEnvMoreMenu by remember { mutableStateOf(false) }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EnvsActionButton(icon = Icons.Default.Tune, label = "分段", tint = MaterialTheme.colorScheme.primary, onClick = onSubEdit)
                        Box {
                            EnvsActionButton(
                                icon = Icons.Default.MoreVert,
                                label = "更多",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                onClick = { showEnvMoreMenu = true }
                            )
                            DropdownMenu(
                                expanded = showEnvMoreMenu,
                                onDismissRequest = { showEnvMoreMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("复制值", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    },
                                    onClick = {
                                        showEnvMoreMenu = false
                                        onCopy()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("编辑", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    },
                                    onClick = {
                                        showEnvMoreMenu = false
                                        onEdit()
                                    }
                                )
                                if (!isBatchMode) {
                                    DropdownMenuItem(
                                        text = { Text(if (env.isPinned) "取消置顶" else "置顶", fontSize = 12.sp) },
                                        leadingIcon = {
                                            Icon(
                                                if (env.isPinned) Icons.Default.Pin else Icons.Default.PushPin,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        },
                                        onClick = {
                                            showEnvMoreMenu = false
                                            onPin()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = {
                                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                                    },
                                    onClick = {
                                        showEnvMoreMenu = false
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
fun EditEnvDialog(
    env: UnifiedEnv,
    onDismiss: () -> Unit,
    onSave: (UnifiedEnv) -> Unit,
    onOpenSubItemEditor: () -> Unit
) {
    val isCreate = env.id.isEmpty() || env.id.startsWith("new_")
    var name by remember { mutableStateOf(env.name) }
    var value by remember { mutableStateOf(env.value) }
    var remarks by remember { mutableStateOf(env.remarks ?: "") }
    var enabled by remember { mutableStateOf(env.enabled) }

    val nameError = remember(name) {
        if (name.isNotBlank() && name.first().isDigit()) {
            "提示：以数字开头的变量名在部分 Linux Shell 中可能无法被脚本 export，但面板支持存储"
        } else null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isCreate) "新建环境变量" else "编辑环境变量", fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("变量名称 (Name)", fontSize = 11.sp) },
                    supportingText = if (nameError != null) {
                        { Text(nameError, fontSize = 9.sp, color = MaterialTheme.colorScheme.tertiary) }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("变量完整值 (全明文)", fontSize = 11.sp)
                    if (!isCreate) {
                        TextButton(onClick = onOpenSubItemEditor) {
                            Text("分段拆解修改", fontSize = 11.sp)
                        }
                    }
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("变量值 (Value)", fontSize = 11.sp) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState()),
                    maxLines = 8
                )
                OutlinedTextField(
                    value = remarks,
                    onValueChange = { remarks = it },
                    label = { Text("备注 (Remarks)", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isNotBlank()) {
                        onSave(env.copy(name = name.trim(), value = value, remarks = remarks, enabled = enabled))
                    }
                },
                enabled = name.isNotBlank()
            ) {
                Text(if (isCreate) "创建" else "保存", fontSize = 12.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", fontSize = 12.sp) }
        }
    )
}


// ---- 分段编辑器：按绑定规则拆分（无绑定自动识别），段数固定只改值 ----
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubItemEditorDialog(
    envName: String,
    value: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    val context = LocalContext.current
    // 读取绑定规则（首次读取顺带完成旧配置迁移）；无绑定走自动识别
    val rule = remember(envName) { SegRuleStore.ruleFor(context, envName) }
    // 账号层分隔：空串 = 不拆账号
    val acctSep = when {
        rule == null -> if (value.contains("\n")) "\n" else ""
        rule.acct == ACCT_NONE -> ""
        rule.acct == ACCT_CUSTOM -> rule.acctCustom.trim()
        else -> rule.acct
    }
    // 字段分隔：null = 自动识别字段
    val fieldSep = when {
        rule == null || rule.field == FIELD_AUTO -> null
        rule.field == FIELD_CUSTOM -> rule.fieldCustom.trim().takeIf { it.isNotEmpty() }
        else -> rule.field
    }

    // 段数按规则固定：打开时拆一次，后续只改名称/值
    val split = remember(envName, value, rule) {
        val normalized = value.replace("\r\n", "\n")
        val acctTexts = if (acctSep.isEmpty()) listOf(normalized) else normalized.split(acctSep)
        // 每账号的段列表用快照状态承载：追加/改值才能触发重组（普通 List 变更不可观察）
        val fieldsList = acctTexts.map { raw ->
            when {
                fieldSep == null -> UniversalEnvParser.parseSubItems(envName, raw)
                else -> UniversalEnvParser.parseSubItemsWithSeparator(raw, fieldSep)
            }.toMutableStateList()
        }
        acctTexts to fieldsList
    }
    // 各账号原始文本：字段「自动」合分时无损还原格式
    val origAcctTexts = remember(split) { split.first }
    val accounts = remember(split) {
        mutableStateListOf<SnapshotStateList<Pair<String, String>>>().apply {
            addAll(split.second)
            if (isEmpty()) add(mutableStateListOf<Pair<String, String>>())
        }
    }
    // 字段总数为 0 时禁用保存，防止把变量值写成空字符串
    val totalFields = accounts.sumOf { it.size }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑分段", fontSize = 15.sp) },
        text = {
            // 用可滚动 Column 替代 LazyColumn：文本选择手柄与长按"全选"菜单在滚动容器内工作更稳定
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 顶部只读摘要：有绑定按规则，无绑定自动识别
                Text(
                    text = if (rule != null) {
                        "按规则「${rule.name}」· 账号 ${acctSepLabel(rule.acct, rule.acctCustom)} · 字段 ${fieldSepLabel(rule.field, rule.fieldCustom)}"
                    } else "自动识别拆分",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                accounts.forEachIndexed { ai, fields ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (accounts.size > 1) {
                                Text("账号 ${ai + 1}", fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            }
                            fields.forEachIndexed { fi, (k, v) ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedTextField(
                                        value = k,
                                        onValueChange = { if (fi < fields.size) fields[fi] = Pair(it, v) },
                                        label = { Text("名称", fontSize = 10.sp) },
                                        modifier = Modifier.weight(0.4f),
                                        singleLine = true,
                                        textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                                    )
                                    OutlinedTextField(
                                        value = v,
                                        onValueChange = { if (fi < fields.size) fields[fi] = Pair(k, it) },
                                        label = { Text("值", fontSize = 10.sp) },
                                        modifier = Modifier.weight(1f),
                                        maxLines = 6,
                                        textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 快速添加：向当前段列表末尾追加空段（多账号时归入最后一组），不引入删除
                TextButton(
                    onClick = { accounts.last().add("" to "") },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text("＋ 快速添加一段", fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // 字段全空时禁用保存（结构固定后属兜底防护）
                if (totalFields == 0) {
                    Text("无内容，已禁用保存", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                }
                Button(
                    enabled = totalFields > 0,
                    onClick = {
                        val acctTexts = accounts.mapIndexed { i, fields ->
                            if (fieldSep == null) {
                                UniversalEnvParser.assembleSubItems(envName, fields, origAcctTexts.getOrElse(i) { "" })
                            } else {
                                UniversalEnvParser.assembleSubItemsWithSeparator(fields, fieldSep, origAcctTexts.getOrElse(i) { "" })
                            }
                        }
                        val assembled = if (acctSep.isEmpty()) acctTexts.firstOrNull() ?: ""
                        else acctTexts.joinToString(acctSep)
                        onSave(assembled)
                    }
                ) {
                    Text("保存", fontSize = 12.sp)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", fontSize = 12.sp) }
        }
    )
}

@Composable
fun SmartEnvImportDialog(
    onDismiss: () -> Unit,
    onImport: (String, Boolean) -> Unit,
    onFetchRules: (String) -> Unit = {}
) {
    var rawText by remember { mutableStateOf("") }
    var splitAt by remember { mutableStateOf(true) }
    var showRulesInput by remember { mutableStateOf(false) }
    var rulesUrl by remember { mutableStateOf("") }
    var rulesLoading by remember { mutableStateOf(false) }
    var rulesError by remember { mutableStateOf<String?>(null) }

    fun handleFetchRules() {
        if (rulesUrl.isBlank()) return
        rulesLoading = true
        rulesError = null
        onFetchRules(rulesUrl)
        rulesLoading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("智能多格式环境变量导入", fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("支持 export、多行、@ 多账号、&# 实体、URL Query 与自定义解析规则：", fontSize = 11.sp)
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    placeholder = { Text("粘贴例如：\nexport JD_COOKIE=\"pt_key=AA...;pt_pin=u1;\"\nJD_COOKIE=cookie1@cookie2\napp=mdwz&dataEncStr=MzA4MUEy", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("包含 @ 符号时拆解为多个账号", fontSize = 11.sp)
                    Switch(
                        checked = splitAt,
                        onCheckedChange = { splitAt = it },
                        modifier = Modifier.scale(0.75f)
                    )
                }
                HorizontalDivider(Modifier, thickness = 0.5.dp, color = DividerDefaults.color)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { showRulesInput = !showRulesInput }, enabled = !rulesLoading) {
                        Text(if (showRulesInput) "收起规则加载" else "从网络加载解析规则", fontSize = 11.sp)
                    }
                    if (rulesLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    }
                    if (rulesError != null) {
                        Text(rulesError!!, fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (showRulesInput) {
                    OutlinedTextField(
                        value = rulesUrl,
                        onValueChange = { rulesUrl = it },
                        placeholder = { Text("输入 JSON 规则 URL，格式：[{\"keyRegex\":\".*\",\"splitChar\":\"&\"}]") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        isError = rulesError != null
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(
                    onClick = {
                        if (rulesUrl.isNotBlank() && rawText.isBlank()) {
                            handleFetchRules()
                        } else {
                            onImport(rawText, splitAt)
                        }
                    },
                    enabled = !rulesLoading
                ) {
                    Text(if (rulesLoading) "加载中..." else if (rulesUrl.isNotBlank() && rawText.isBlank()) "加载规则" else "智能解析并导入", fontSize = 12.sp)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", fontSize = 12.sp) }
        }
    )
}

@Composable
private fun EnvsActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 1.dp)) {
        // 图标+文字紧凑化：按钮列是变量卡的最高元素，决定整卡高度
        IconButton(onClick = onClick, modifier = Modifier.size(20.dp)) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(12.dp))
        }
        Text(label, fontSize = 7.sp, color = tint)
    }
}
