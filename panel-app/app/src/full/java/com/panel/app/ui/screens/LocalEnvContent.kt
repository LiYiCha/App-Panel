package com.panel.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.panel.app.data.local.LanEnvReceiverServer
import com.panel.app.data.local.LocalEnvEntry
import com.panel.app.ui.components.SearchPillField
import com.panel.app.ui.components.StatusBadge
import com.panel.app.ui.shared.EnvListItem
import com.panel.app.ui.shared.EnvListPage
import com.panel.app.ui.components.StatusTone
import com.panel.app.util.LocalScriptKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 环境变量顺序写盘使用独立 IO 作用域：离开页面时不会被取消 */
private val envWriteScope = kotlinx.coroutines.CoroutineScope(
    kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
)

/**
 * 环境变量页：与远程面板的「环境变量」页一致，只承载变量本身。
 * 依赖管理是独立入口（设置 → 依赖管理），不再与变量混在同一页。
 */
@Composable
fun LocalEnvContent(
    refreshKey: Int,
    onChanged: () -> Unit,
    createRequest: Int = 0,
    onRequestConsumed: () -> Unit = {},
    importRequest: Int = 0,
    batchMode: Boolean = false,
    onBatchModeChange: (Boolean) -> Unit = {}
) {
    LocalEnvVariables(
        refreshKey = refreshKey,
        onChanged = onChanged,
        createRequest = createRequest,
        onRequestConsumed = onRequestConsumed,
        importRequest = importRequest,
        batchMode = batchMode,
        onBatchModeChange = onBatchModeChange
    )
}

@Composable
private fun LocalEnvVariables(
    refreshKey: Int,
    onChanged: () -> Unit,
    createRequest: Int,
    onRequestConsumed: () -> Unit,
    importRequest: Int,
    batchMode: Boolean,
    onBatchModeChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<LocalEnvEntry>>(emptyList()) }
    var editing by remember { mutableStateOf<LocalEnvEntry?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<LocalEnvEntry?>(null) }
    var revealed by remember { mutableStateOf(setOf<String>()) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var exportingIds by remember { mutableStateOf<Set<String>?>(null) }
    var exportJson by remember { mutableStateOf("") }
    var showImport by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var pendingBatchDelete by remember { mutableStateOf<List<LocalEnvEntry>?>(null) }
    var subEditing by remember { mutableStateOf<LocalEnvEntry?>(null) }

    // 顶栏退出批量模式时清空勾选
    LaunchedEffect(batchMode) {
        if (!batchMode) selectedIds = emptySet()
    }

    // 顶栏「导入」请求
    LaunchedEffect(importRequest) {
        if (importRequest > 0) showImport = true
    }

    val lanState by LanEnvReceiverServer.state.collectAsState()

    LaunchedEffect(refreshKey, lanState.recentRecords) {
        // 置顶变量固定排在最前（稳定排序，组内保持原有顺序）
        entries = withContext(Dispatchers.IO) { LocalScriptKit.envs.list() }
            .sortedByDescending { it.pinned }
    }

    // 顶栏「新建」：请求计数变化时打开编辑弹窗，处理完立即消费避免再次进入时重复弹窗
    LaunchedEffect(createRequest) {
        if (createRequest > 0) {
            editing = null
            showEditor = true
            onRequestConsumed()
        }
    }

    val sharedEnvItems = remember(entries, selectedIds) {
        entries.map { entry ->
            EnvListItem(
                id = entry.id,
                name = entry.name,
                value = entry.value,
                remarks = entry.remarks,
                enabled = entry.enabled,
                secret = entry.secret,
                pinned = entry.pinned,
                selected = entry.id in selectedIds
            )
        }
    }

    EnvListPage(
        items = sharedEnvItems,
        batchMode = batchMode,
        selectedIds = selectedIds,
        onSelect = { id ->
            selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
        },
        onSelectAll = { checked ->
            selectedIds = if (checked) entries.map { it.id }.toSet() else emptySet()
        },
        onToggleEnabled = { id, enabled ->
            entries.find { it.id == id }?.let { entry ->
                scope.launch(Dispatchers.IO) {
                    LocalScriptKit.envs.save(entry.copy(enabled = enabled))
                    withContext(Dispatchers.Main) { onChanged() }
                }
            }
        },
        onCopy = { env ->
            entries.find { it.id == env.id }?.let { copyEnvValue(context, it) }
        },
        onEdit = { env ->
            entries.find { it.id == env.id }?.let {
                editing = it
                showEditor = true
            }
        },
        onSubEdit = { env -> subEditing = entries.find { it.id == env.id } },
        onPin = { env ->
            entries.find { it.id == env.id }?.let { entry ->
                scope.launch(Dispatchers.IO) {
                    LocalScriptKit.envs.save(entry.copy(pinned = !entry.pinned))
                    withContext(Dispatchers.Main) { onChanged() }
                }
            }
        },
        onDelete = { env -> deleting = entries.find { it.id == env.id } },
        onMove = { _, from, to ->
            if (from in entries.indices && to in entries.indices) {
                val mutable = entries.toMutableList()
                val moved = mutable.removeAt(from)
                mutable.add(to, moved)
                entries = mutable
                envWriteScope.launch { LocalScriptKit.envs.replaceAll(mutable) }
            }
        },
        isRefreshing = false,
        onRefresh = { onChanged() },
        emptyText = "还没有本地变量",
        searchPlaceholder = "搜索变量名称、备注或值",
        revealedIds = revealed,
        onToggleReveal = { id ->
            revealed = if (id in revealed) revealed - id else revealed + id
        },
        showPinAction = true,
        onBatchEnable = { ids ->
            scope.launch(Dispatchers.IO) {
                entries.filter { it.id in ids }.forEach {
                    LocalScriptKit.envs.save(it.copy(enabled = true))
                }
                withContext(Dispatchers.Main) { onChanged() }
            }
        },
        onBatchDisable = { ids ->
            scope.launch(Dispatchers.IO) {
                entries.filter { it.id in ids }.forEach {
                    LocalScriptKit.envs.save(it.copy(enabled = false))
                }
                withContext(Dispatchers.Main) { onChanged() }
            }
        },
        onBatchDelete = { ids ->
            pendingBatchDelete = entries.filter { it.id in ids }
        },
        onBatchExport = { ids ->
            val targets = entries.filter { it.id in ids }
            val arr = org.json.JSONArray()
            targets.forEach { entry ->
                arr.put(
                    org.json.JSONObject()
                        .put("name", entry.name)
                        .put("value", entry.value)
                        .put("remarks", entry.remarks)
                        .put("enabled", entry.enabled)
                )
            }
            exportJson = arr.toString(2)
            exportingIds = ids.toSet()
        },
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
    )

    if (showEditor) {
        LocalEnvEditorDialog(
            initial = editing,
            onDismiss = { showEditor = false },
            onSave = { entry ->
                scope.launch(Dispatchers.IO) {
                    LocalScriptKit.envs.save(entry)
                    withContext(Dispatchers.Main) {
                        showEditor = false
                        onChanged()
                    }
                }
            }
        )
    }

    subEditing?.let { target ->
        SubItemEditorDialog(
            envName = target.name,
            value = target.value,
            onDismiss = { subEditing = null },
            onSave = { assembled ->
                scope.launch(Dispatchers.IO) {
                    LocalScriptKit.envs.save(target.copy(value = assembled))
                    withContext(Dispatchers.Main) {
                        subEditing = null
                        onChanged()
                    }
                }
            }
        )
    }

    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除变量", fontSize = 15.sp) },
            text = { Text("确定删除 ${entry.name}？", fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        LocalScriptKit.envs.delete(entry.id)
                        withContext(Dispatchers.Main) {
                            deleting = null
                            onChanged()
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("取消") }
            }
        )
    }

    pendingBatchDelete?.let { batchEntries ->
        AlertDialog(
            onDismissRequest = { pendingBatchDelete = null },
            title = { Text("批量删除变量", fontSize = 15.sp) },
            text = { Text("确定删除选中的 ${batchEntries.size} 个变量？", fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    pendingBatchDelete = null
                    scope.launch(Dispatchers.IO) {
                        batchEntries.forEach { LocalScriptKit.envs.delete(it.id) }
                        withContext(Dispatchers.Main) {
                            onBatchModeChange(false)
                            selectedIds = emptySet()
                            Toast.makeText(context, "已删除 ${batchEntries.size} 个变量", Toast.LENGTH_SHORT).show()
                            onChanged()
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingBatchDelete = null }) { Text("取消") }
            }
        )
    }

    if (showImport) {
        AlertDialog(
            onDismissRequest = { showImport = false },
            title = { Text("导入变量", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it },
                        label = { Text("粘贴 KEY=VALUE 或 JSON", fontSize = 11.sp) },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "支持每行 KEY=VALUE、export 前缀、JSON 对象或数组（name/value/remarks/enabled）；同名变量会覆盖值",
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = importText.isNotBlank(),
                    onClick = {
                        val parsed = parseLocalEnvText(importText)
                        if (parsed.isEmpty()) {
                            Toast.makeText(context, "没有解析到有效变量", Toast.LENGTH_SHORT).show()
                        } else {
                            scope.launch(Dispatchers.IO) {
                                val current = LocalScriptKit.envs.list().toMutableList()
                                parsed.forEach { incoming ->
                                    val index = current.indexOfFirst { it.name == incoming.name }
                                    if (index >= 0) {
                                        current[index] = current[index].copy(
                                            value = incoming.value,
                                            remarks = incoming.remarks.ifBlank { current[index].remarks }
                                        )
                                    } else {
                                        // 空 id 会在落盘后被读取逻辑忽略，这里补一个稳定 id
                                        current += incoming.copy(id = java.util.UUID.randomUUID().toString())
                                    }
                                }
                                LocalScriptKit.envs.replaceAll(current)
                                withContext(Dispatchers.Main) {
                                    showImport = false
                                    importText = ""
                                    Toast.makeText(context, "已导入 ${parsed.size} 个变量", Toast.LENGTH_SHORT).show()
                                    onChanged()
                                }
                            }
                        }
                    }
                ) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showImport = false }) { Text("取消") }
            }
        )
    }

    if (exportingIds != null) {
        AlertDialog(
            onDismissRequest = { exportingIds = null },
            title = { Text("导出变量 JSON", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("已选 ${exportingIds?.size ?: 0} 个变量", fontSize = 11.sp)
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ) {
                        Text(
                            exportJson,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(8.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    copyText(context, exportJson)
                    Toast.makeText(context, "已复制 JSON", Toast.LENGTH_SHORT).show()
                }) { Text("复制 JSON") }
            },
            dismissButton = {
                TextButton(onClick = { exportingIds = null }) { Text("关闭") }
            }
        )
    }
}

/** 复制变量的真实值（不受隐藏状态影响） */
private fun copyEnvValue(context: android.content.Context, entry: LocalEnvEntry) {
    copyText(context, entry.value)
    Toast.makeText(context, "已复制 ${entry.name}", Toast.LENGTH_SHORT).show()
}

private fun copyText(context: android.content.Context, text: String) {
    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as android.content.ClipboardManager
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("local-env", text))
}

/**
 * 解析导入文本：优先 JSON 对象/数组，否则按行 KEY=VALUE（支持 export 前缀与引号）。
 * 非法变量名会被忽略。
 */
private fun parseLocalEnvText(raw: String): List<LocalEnvEntry> {
    val text = raw.trim()
    if (text.isEmpty()) return emptyList()
    val result = mutableListOf<LocalEnvEntry>()
    val nameRegex = Regex("[A-Za-z_][A-Za-z0-9_]*")

    fun add(name: String, value: String, remarks: String = "", enabled: Boolean = true) {
        val n = name.trim()
        // 变量值不允许为空：导入时直接跳过空值条目
        if (!n.matches(nameRegex) || value.isBlank()) return
        result += LocalEnvEntry(id = "", name = n, value = value, remarks = remarks, enabled = enabled)
    }

    val parsedJson = runCatching {
        when {
            text.startsWith("{") -> {
                val obj = org.json.JSONObject(text)
                obj.keys().forEach { key -> add(key, obj.optString(key)) }
                true
            }
            text.startsWith("[") -> {
                val arr = org.json.JSONArray(text)
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    add(
                        item.optString("name"),
                        item.optString("value"),
                        item.optString("remarks"),
                        item.optBoolean("enabled", true)
                    )
                }
                true
            }
            else -> false
        }
    }.getOrDefault(false)
    if (parsedJson) return result

    text.lines().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEach
        val body = line.removePrefix("export ").trim()
        val index = body.indexOf('=')
        if (index <= 0) return@forEach
        val name = body.substring(0, index).trim()
        var value = body.substring(index + 1).trim()
        if (
            value.length >= 2 &&
            ((value.startsWith("\"") && value.endsWith("\"")) ||
                (value.startsWith("'") && value.endsWith("'")))
        ) {
            value = value.substring(1, value.length - 1)
        }
        add(name, value)
    }
    return result
}

@Composable
private fun LocalEnvEditorDialog(
    initial: LocalEnvEntry?,
    onDismiss: () -> Unit,
    onSave: (LocalEnvEntry) -> Unit
) {
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var value by remember(initial) { mutableStateOf(initial?.value ?: "") }
    var remarks by remember(initial) { mutableStateOf(initial?.remarks ?: "") }
    var enabled by remember(initial) { mutableStateOf(initial?.enabled ?: true) }
    var secret by remember(initial) { mutableStateOf(initial?.secret ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新建变量" else "编辑变量", fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("变量名", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("值", fontSize = 11.sp) },
                    singleLine = true,
                    isError = value.isBlank(),
                    supportingText = if (value.isBlank()) {
                        { Text("值不能为空", fontSize = 9.sp, color = MaterialTheme.colorScheme.error) }
                    } else null,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = remarks,
                    onValueChange = { remarks = it },
                    label = { Text("备注", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("启用", fontSize = 12.sp)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("密钥", fontSize = 12.sp)
                        Text(
                            "值使用系统密钥库加密保存，默认掩码显示",
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = secret, onCheckedChange = { secret = it })
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && value.isNotBlank(),
                onClick = {
                    val entry = initial?.copy(
                        name = name.trim(),
                        value = value,
                        remarks = remarks.trim(),
                        enabled = enabled,
                        secret = secret
                    ) ?: LocalEnvEntry(
                        id = "",
                        name = name.trim(),
                        value = value,
                        remarks = remarks.trim(),
                        enabled = enabled,
                        secret = secret
                    )
                    onSave(entry)
                }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
