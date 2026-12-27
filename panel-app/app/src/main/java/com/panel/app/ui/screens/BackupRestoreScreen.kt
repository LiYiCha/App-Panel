package com.panel.app.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.data.backup.BackupConfigFile
import com.panel.app.data.backup.BackupEnv
import com.panel.app.data.backup.BackupLocalEnv
import com.panel.app.data.backup.BackupLocalFile
import com.panel.app.data.backup.BackupLocalRunLog
import com.panel.app.data.backup.BackupLocalTask
import com.panel.app.data.backup.BackupPanelInstance
import com.panel.app.data.backup.BackupScript
import com.panel.app.data.backup.BackupTask
import com.panel.app.data.backup.PreviewRestoreData
import com.panel.app.data.backup.RestoreReport
import com.panel.app.data.security.BackupCipher
import com.panel.app.script.LocalRestoreMode
import com.panel.app.ui.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 备份与恢复（二级页面）。
 *
 * - 备份内容：任务 / 环境变量 / 脚本 / 配置文件，可任意勾选
 * - 输出：统一 JSON 文件，通过系统文档接口保存（无需存储权限）
 * - 恢复：解析后先展示清单供用户选择性勾选，再执行恢复
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupRestoreScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val scope = rememberCoroutineScope()

    var includeTasks by remember { mutableStateOf(true) }
    var includeEnvs by remember { mutableStateOf(true) }
    var includeEnvSegRules by remember { mutableStateOf(false) }
    var includeScripts by remember { mutableStateOf(false) }
    var includeConfigs by remember { mutableStateOf(false) }
    var includeLocalFiles by remember { mutableStateOf(true) }
    var includeLocalTasks by remember { mutableStateOf(true) }
    var includeLocalEnvs by remember { mutableStateOf(true) }
    // 运行日志体积大，默认不备份
    var includeLocalRunLogs by remember { mutableStateOf(false) }
    var includePanels by remember { mutableStateOf(false) }
    var isWorking by remember { mutableStateOf(false) }
    var reports by remember { mutableStateOf<List<RestoreReport>>(emptyList()) }
    var showExportPasswordDialog by remember { mutableStateOf(false) }
    var exportPassword by remember { mutableStateOf<String?>(null) }
    var showImportPasswordDialog by remember { mutableStateOf(false) }
    var pendingImportJson by remember { mutableStateOf<String?>(null) }
    var importPasswordError by remember { mutableStateOf<String?>(null) }

    // 新本地模式：工作区 / 任务 / 变量
    val localCounts = remember { viewModel.localBackupCounts() }
    // 本地运行日志数（standard 为 null，隐藏该类别）
    val localRunLogCount = remember { viewModel.localRunLogBackupCount() }
    // 环境变量分段规则条目数
    val envSegCount = remember { viewModel.envSegBackupCount() }

    // 导入预览状态
    var previewData by remember { mutableStateOf<PreviewRestoreData?>(null) }
    var selectedTasks by remember { mutableStateOf<List<BackupTask>>(emptyList()) }
    var selectedEnvs by remember { mutableStateOf<List<BackupEnv>>(emptyList()) }
    var selectedSegRules by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var selectedScripts by remember { mutableStateOf<List<BackupScript>>(emptyList()) }
    var selectedConfigs by remember { mutableStateOf<List<BackupConfigFile>>(emptyList()) }
    var selectedLocalFiles by remember { mutableStateOf<List<BackupLocalFile>>(emptyList()) }
    var selectedLocalTasks by remember { mutableStateOf<List<BackupLocalTask>>(emptyList()) }
    var selectedLocalEnvs by remember { mutableStateOf<List<BackupLocalEnv>>(emptyList()) }
    var selectedLocalRunLogs by remember { mutableStateOf<List<BackupLocalRunLog>>(emptyList()) }
    var localRestoreMode by remember { mutableStateOf(LocalRestoreMode.SKIP) }
    var selectedPanels by remember { mutableStateOf<List<BackupPanelInstance>>(emptyList()) }

    /** PBKDF2 + AES-GCM 加密与文件写入都比较重，统一下放到 IO 线程，避免卡住主线程 */
    fun writeToUri(uri: Uri, text: String, encrypted: Boolean) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                        ?: error("无法写入文件")
                }
            }
            result.onSuccess {
                Toast.makeText(
                    context,
                    if (encrypted) "加密备份已保存" else "备份文件已保存",
                    Toast.LENGTH_SHORT
                ).show()
            }.onFailure { e ->
                Toast.makeText(context, "保存失败: ${e.message}", Toast.LENGTH_LONG).show()
            }
            isWorking = false
        }
    }

    suspend fun readFromUri(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
    }

    fun handleImportSuccess(data: PreviewRestoreData?) {
        isWorking = false
        previewData = data
        if (data == null) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(context, "读取备份文件失败", Toast.LENGTH_LONG).show()
            }
        } else {
            // 初始化选中状态为全选
            selectedTasks = data.tasks
            selectedEnvs = data.envs
            selectedSegRules = data.envSegRules.entries.map { it.key to it.value }
            selectedScripts = data.scripts
            selectedConfigs = data.configFiles
            selectedLocalFiles = data.localFiles
            selectedLocalTasks = data.localTasks
            selectedLocalEnvs = data.localEnvs
            selectedLocalRunLogs = data.localRunLogs
            selectedPanels = data.panels
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null && !isWorking) {
            isWorking = true
            val password = exportPassword
            viewModel.buildBackup(
                includeTasks, includeEnvs, includeScripts, includeConfigs,
                includePanels, includeEnvSegRules,
                includeLocalFiles, includeLocalTasks, includeLocalEnvs,
                includeLocalRunLogs
            ) { json ->
                if (json == null) {
                    isWorking = false
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        Toast.makeText(context, "备份内容收集失败，请检查面板连接", Toast.LENGTH_SHORT).show()
                    }
                    return@buildBackup
                }
                scope.launch {
                    val encrypted = !password.isNullOrEmpty()
                    val payload = withContext(Dispatchers.IO) {
                        runCatching {
                            if (encrypted) BackupCipher.encrypt(json, password.orEmpty()) else json
                        }
                    }.getOrElse { e ->
                        isWorking = false
                        Toast.makeText(context, "加密失败: ${e.message}", Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    writeToUri(uri, payload, encrypted)
                    exportPassword = null
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            isWorking = true
            previewData = null
            scope.launch {
                val json = readFromUri(uri)
                if (json == null) {
                    isWorking = false
                    Toast.makeText(context, "读取备份文件失败", Toast.LENGTH_LONG).show()
                    return@launch
                }
                if (BackupCipher.isEncrypted(json)) {
                    pendingImportJson = json
                    importPasswordError = null
                    showImportPasswordDialog = true
                    isWorking = false
                    return@launch
                }
                // 备份可能包含大量脚本，JSON 解析同样放 IO 线程
                val parsed = withContext(Dispatchers.IO) { viewModel.previewRestore(json) }
                handleImportSuccess(parsed)
            }
        }
    }

    val scriptCount = uiState.scriptTree.sumOf { node -> countFiles(node) }
    val configCount = uiState.configFiles.size

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("备份与恢复", fontSize = 15.sp, style = MaterialTheme.typography.titleMedium)
                        Text("可跨手机迁移，支持密码加密", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ========== 未导入时显示备份选项 ==========
            if (previewData == null) {
                item {
                    Text(
                        "选择要备份的内容（恢复时也会按同样范围导入）：",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                item {
                    ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            BackupCategoryRow(
                                checked = includeTasks,
                                onCheckedChange = { includeTasks = it },
                                icon = Icons.Default.Task,
                                title = "定时任务",
                                subtitle = "名称 / 命令 / 定时规则 / 标签 / 启停状态",
                                count = uiState.tasks.size
                            )
                            HorizontalDivider()
                            BackupCategoryRow(
                                checked = includeEnvs,
                                onCheckedChange = { includeEnvs = it },
                                icon = Icons.Default.Tune,
                                title = "环境变量",
                                subtitle = "名称 / 值 / 备注 / 启用状态",
                                count = uiState.envs.size
                            )
                            HorizontalDivider()
                            BackupCategoryRow(
                                checked = includeEnvSegRules,
                                onCheckedChange = { includeEnvSegRules = it },
                                icon = Icons.Default.CallSplit,
                                title = "分段规则",
                                subtitle = "分隔符配置（本机生效，不经面板）",
                                count = envSegCount
                            )
                            HorizontalDivider()
                            BackupCategoryRow(
                                checked = includeScripts,
                                onCheckedChange = { includeScripts = it },
                                icon = Icons.Default.Code,
                                title = "脚本文件",
                                subtitle = "脚本内容与目录结构",
                                count = scriptCount
                            )
                            if (localCounts != null) {
                                HorizontalDivider()
                                BackupCategoryRow(
                                    checked = includeLocalFiles,
                                    onCheckedChange = { includeLocalFiles = it },
                                    icon = Icons.Default.FolderOpen,
                                    title = "本地工作区文件",
                                    subtitle = "项目 / 目录 / 文本文件（本机运行）",
                                    count = localCounts.first
                                )
                                HorizontalDivider()
                                BackupCategoryRow(
                                    checked = includeLocalTasks,
                                    onCheckedChange = { includeLocalTasks = it },
                                    icon = Icons.Default.Task,
                                    title = "本地任务",
                                    subtitle = "定时 / 参数 / 通知配置",
                                    count = localCounts.second
                                )
                                HorizontalDivider()
                                BackupCategoryRow(
                                    checked = includeLocalEnvs,
                                    onCheckedChange = { includeLocalEnvs = it },
                                    icon = Icons.Default.Tune,
                                    title = "本地变量",
                                    subtitle = "运行时注入的变量与密钥",
                                    count = localCounts.third
                                )
                                if (localRunLogCount != null) {
                                    HorizontalDivider()
                                    BackupCategoryRow(
                                        checked = includeLocalRunLogs,
                                        onCheckedChange = { includeLocalRunLogs = it },
                                        icon = Icons.Default.Description,
                                        title = "本地运行日志",
                                        subtitle = "任务历史运行输出（默认不备份，文件可能较大）",
                                        count = localRunLogCount
                                    )
                                }
                            }
                            HorizontalDivider()
                            BackupCategoryRow(
                                checked = includeConfigs,
                                onCheckedChange = { includeConfigs = it },
                                icon = Icons.Default.Settings,
                                title = "面板配置文件",
                                subtitle = "config.sh 等（仅同类型面板可恢复）",
                                count = configCount
                            )
                            HorizontalDivider()
                            BackupCategoryRow(
                                checked = includePanels,
                                onCheckedChange = { includePanels = it },
                                icon = Icons.Default.Dns,
                                title = "面板实例",
                                subtitle = "名称 / 地址 / 类型 / 凭据（建议开启加密备份）",
                                count = uiState.panels.size
                            )
                        }
                    }
                }

                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val anyChecked = includeTasks || includeEnvs || includeScripts || includeConfigs ||
                                    includePanels || includeEnvSegRules ||
                                    includeLocalFiles || includeLocalTasks || includeLocalEnvs ||
                                    includeLocalRunLogs
                                if (!anyChecked) {
                                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                                        Toast.makeText(context, "请至少勾选一项备份内容", Toast.LENGTH_SHORT).show()
                                    }
                                    return@Button
                                }
                                showExportPasswordDialog = true
                            },
                            enabled = !isWorking,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("立即备份")
                        }
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) },
                            enabled = !isWorking,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("从文件恢复")
                        }
                    }
                }
            }

            // ========== 已导入时显示选择界面 ==========
            if (previewData != null) {
                item {
                    Column {
                        Text(
                            "已读取备份文件，请选择要恢复的内容：",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (previewData?.sourcePanelName != null) {
                            Text(
                                "来源: ${previewData?.sourcePanelName}",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // 本地数据冲突策略（仅对本地工作区/任务/变量生效）
                previewData?.takeIf {
                    it.localFiles.isNotEmpty() || it.localTasks.isNotEmpty() || it.localEnvs.isNotEmpty()
                }?.let {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "本地数据遇到同名项时：",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    LocalRestoreMode.OVERWRITE to "覆盖本地",
                                    LocalRestoreMode.COPY to "另存副本",
                                    LocalRestoreMode.SKIP to "不恢复"
                                ).forEach { (mode, label) ->
                                    FilterChip(
                                        selected = localRestoreMode == mode,
                                        onClick = { localRestoreMode = mode },
                                        label = { Text(label, fontSize = 11.sp) }
                                    )
                                }
                            }
                            Text(
                                "也可以在下方逐项取消勾选，完全跳过某个文件。",
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }

                // 定时任务选择
                previewData?.takeIf { it.tasks.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.tasks,
                            selectedItems = selectedTasks,
                            onSelectAll = { selectedTasks = pd.tasks },
                            onDeselectAll = { selectedTasks = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedTasks = if (checked) selectedTasks + item
                                else selectedTasks - item
                            },
                            itemCount = pd.tasks.size,
                            selectedItemCount = selectedTasks.size
                        ) { task ->
                            TaskItemRow(task)
                        }
                    }
                }

                // 环境变量选择
                previewData?.takeIf { it.envs.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.envs,
                            selectedItems = selectedEnvs,
                            onSelectAll = { selectedEnvs = pd.envs },
                            onDeselectAll = { selectedEnvs = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedEnvs = if (checked) selectedEnvs + item
                                else selectedEnvs - item
                            },
                            itemCount = pd.envs.size,
                            selectedItemCount = selectedEnvs.size
                        ) { env ->
                            EnvItemRow(env)
                        }
                    }
                }

                // 环境变量分段规则选择
                previewData?.takeIf { it.envSegRules.isNotEmpty() }?.let { pd ->
                    val segItems = pd.envSegRules.entries.map { it.key to it.value }
                    item {
                        SelectableItemList(
                            items = segItems,
                            selectedItems = selectedSegRules,
                            onSelectAll = { selectedSegRules = segItems },
                            onDeselectAll = { selectedSegRules = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedSegRules = if (checked) selectedSegRules + item
                                else selectedSegRules - item
                            },
                            itemCount = segItems.size,
                            selectedItemCount = selectedSegRules.size
                        ) { (key, value) ->
                            SegRuleItemRow(key, value)
                        }
                    }
                }

                // 脚本选择
                previewData?.takeIf { it.scripts.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.scripts,
                            selectedItems = selectedScripts,
                            onSelectAll = { selectedScripts = pd.scripts },
                            onDeselectAll = { selectedScripts = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedScripts = if (checked) selectedScripts + item
                                else selectedScripts - item
                            },
                            itemCount = pd.scripts.size,
                            selectedItemCount = selectedScripts.size
                        ) { script ->
                            ScriptItemRow(script)
                        }
                    }
                }

                // 配置文件选择
                previewData?.takeIf { it.configFiles.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.configFiles,
                            selectedItems = selectedConfigs,
                            onSelectAll = { selectedConfigs = pd.configFiles },
                            onDeselectAll = { selectedConfigs = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedConfigs = if (checked) selectedConfigs + item
                                else selectedConfigs - item
                            },
                            itemCount = pd.configFiles.size,
                            selectedItemCount = selectedConfigs.size
                        ) { config ->
                            ConfigItemRow(config)
                        }
                    }
                }


                // 本地工作区文件选择
                previewData?.takeIf { it.localFiles.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.localFiles,
                            selectedItems = selectedLocalFiles,
                            onSelectAll = { selectedLocalFiles = pd.localFiles },
                            onDeselectAll = { selectedLocalFiles = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedLocalFiles = if (checked) selectedLocalFiles + item
                                else selectedLocalFiles - item
                            },
                            itemCount = pd.localFiles.size,
                            selectedItemCount = selectedLocalFiles.size
                        ) { file ->
                            LocalFileItemRow(file)
                        }
                    }
                }

                // 本地任务选择
                previewData?.takeIf { it.localTasks.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.localTasks,
                            selectedItems = selectedLocalTasks,
                            onSelectAll = { selectedLocalTasks = pd.localTasks },
                            onDeselectAll = { selectedLocalTasks = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedLocalTasks = if (checked) selectedLocalTasks + item
                                else selectedLocalTasks - item
                            },
                            itemCount = pd.localTasks.size,
                            selectedItemCount = selectedLocalTasks.size
                        ) { task ->
                            LocalTaskItemRow(task)
                        }
                    }
                }

                // 本地变量选择
                previewData?.takeIf { it.localEnvs.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.localEnvs,
                            selectedItems = selectedLocalEnvs,
                            onSelectAll = { selectedLocalEnvs = pd.localEnvs },
                            onDeselectAll = { selectedLocalEnvs = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedLocalEnvs = if (checked) selectedLocalEnvs + item
                                else selectedLocalEnvs - item
                            },
                            itemCount = pd.localEnvs.size,
                            selectedItemCount = selectedLocalEnvs.size
                        ) { env ->
                            LocalEnvItemRow(env)
                        }
                    }
                }

                // 本地运行日志选择
                previewData?.takeIf { it.localRunLogs.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.localRunLogs,
                            selectedItems = selectedLocalRunLogs,
                            onSelectAll = { selectedLocalRunLogs = pd.localRunLogs },
                            onDeselectAll = { selectedLocalRunLogs = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedLocalRunLogs = if (checked) selectedLocalRunLogs + item
                                else selectedLocalRunLogs - item
                            },
                            itemCount = pd.localRunLogs.size,
                            selectedItemCount = selectedLocalRunLogs.size
                        ) { entry ->
                            LocalRunLogItemRow(entry)
                        }
                    }
                }

                // 面板实例选择
                previewData?.takeIf { it.panels.isNotEmpty() }?.let { pd ->
                    item {
                        SelectableItemList(
                            items = pd.panels,
                            selectedItems = selectedPanels,
                            onSelectAll = { selectedPanels = pd.panels },
                            onDeselectAll = { selectedPanels = emptyList() },
                            onToggleItem = { item, checked ->
                                selectedPanels = if (checked) selectedPanels + item
                                else selectedPanels - item
                            },
                            itemCount = pd.panels.size,
                            selectedItemCount = selectedPanels.size
                        ) { panel ->
                            PanelInstanceItemRow(panel)
                        }
                    }
                }

                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                previewData = null
                            },
                            enabled = !isWorking,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("取消")
                        }
                        Button(
                            onClick = {
                                val hasSelection = selectedTasks.isNotEmpty() || selectedEnvs.isNotEmpty() ||
                                    selectedScripts.isNotEmpty() || selectedConfigs.isNotEmpty() ||
                                    selectedPanels.isNotEmpty() ||
                                    selectedSegRules.isNotEmpty() || selectedLocalFiles.isNotEmpty() ||
                                    selectedLocalTasks.isNotEmpty() || selectedLocalEnvs.isNotEmpty() ||
                                    selectedLocalRunLogs.isNotEmpty()
                                if (!hasSelection) {
                                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                                        Toast.makeText(context, "请至少选择一项要恢复的内容", Toast.LENGTH_SHORT).show()
                                    }
                                    return@Button
                                }
                                val pd = previewData
                                if (pd == null) return@Button
                                isWorking = true
                                viewModel.restorePreview(
                                    data = pd,
                                    selectedTasks = selectedTasks,
                                    selectedEnvs = selectedEnvs,
                                    selectedScripts = selectedScripts,
                                    selectedConfigs = selectedConfigs,
                                    selectedPanels = selectedPanels,
                                    selectedEnvSegRules = selectedSegRules.toMap(),
                                    selectedLocalFiles = selectedLocalFiles,
                                    selectedLocalTasks = selectedLocalTasks,
                                    selectedLocalEnvs = selectedLocalEnvs,
                                    selectedLocalRunLogs = selectedLocalRunLogs,
                                    localRestoreMode = localRestoreMode,
                                    onResult = { result, error ->
                                        isWorking = false
                                        if (error != null) {
                                            reports = emptyList()
                                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                                Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                                            }
                                        } else {
                                            reports = result
                                        }
                                    }
                                )
                            },
                            enabled = !isWorking,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("确认恢复")
                        }
                    }
                }
            }

            if (isWorking) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("正在处理...", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (reports.isNotEmpty()) {
                item {
                    Text("恢复结果", fontSize = 12.sp, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                items(reports, key = { it.category }) { report ->
                    RestoreReportCard(report)
                }
            }
        }
    }

    if (showExportPasswordDialog) {
        BackupExportPasswordDialog(
            onDismiss = { showExportPasswordDialog = false },
            onConfirm = { password ->
                exportPassword = password
                showExportPasswordDialog = false
                exportLauncher.launch("panel-backup-${System.currentTimeMillis()}.json")
            }
        )
    }

    if (showImportPasswordDialog) {
        BackupImportPasswordDialog(
            error = importPasswordError,
            onDismiss = {
                showImportPasswordDialog = false
                pendingImportJson = null
                importPasswordError = null
            },
            onConfirm = { password ->
                val envelope = pendingImportJson
                if (envelope != null) {
                    scope.launch {
                        // PBKDF2 迭代次数较高，解密与解析都放 IO 线程
                        withContext(Dispatchers.IO) { BackupCipher.decrypt(envelope, password) }
                            .onSuccess { plain ->
                                showImportPasswordDialog = false
                                pendingImportJson = null
                                importPasswordError = null
                                isWorking = true
                                val parsed = withContext(Dispatchers.IO) { viewModel.previewRestore(plain) }
                                handleImportSuccess(parsed)
                            }
                            .onFailure {
                                importPasswordError = "密码错误或备份文件已损坏"
                            }
                    }
                }
            }
        )
    }
}

private fun countFiles(node: com.panel.app.data.model.ScriptNode): Int =
    if (node.isDir) (node.children?.sumOf { countFiles(it) } ?: 0) else 1

@Composable
private fun BackupExportPasswordDialog(
    onDismiss: () -> Unit,
    onConfirm: (String?) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("备份加密", fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "设置备份密码；留空则导出未加密 JSON。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; error = null },
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it; error = null },
                    label = { Text("确认密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let {
                    Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (password.isNotEmpty() && password != confirmPassword) {
                    error = "两次输入的密码不一致"
                } else {
                    onConfirm(password.ifEmpty { null })
                }
            }) {
                Text("开始备份")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun BackupImportPasswordDialog(
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var password by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("加密备份", fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "该备份已加密，请输入导出时设置的密码。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (error != null) {
                    Text(error, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = password.isNotEmpty(),
                onClick = { onConfirm(password) }
            ) {
                Text("解密并预览")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/** 可逐项勾选的列表卡片 */
@Composable
private fun <T> SelectableItemList(
    items: List<T>,
    selectedItems: List<T>,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onToggleItem: (T, Boolean) -> Unit,
    itemCount: Int,
    selectedItemCount: Int,
    itemContent: @Composable (T) -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            // 标题栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "选择 $itemCount 项中已选 $selectedItemCount",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onSelectAll, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("全选", fontSize = 11.sp)
                    }
                    TextButton(onClick = onDeselectAll, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("清空", fontSize = 11.sp)
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            // 预览页整体在 verticalScroll 内滚动，此处不能用 LazyColumn（无限高度约束会崩溃），
            // 条目数量有限，直接全量渲染由外层统一滚动
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items.forEach { item ->
                    SelectableItemRow(
                        selected = selectedItems.contains(item),
                        onSelectedChange = { checked -> onToggleItem(item, checked) }
                    ) {
                        itemContent(item)
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectableItemRow(
    selected: Boolean,
    onSelectedChange: (Boolean) -> Unit,
    content: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = selected,
            onCheckedChange = onSelectedChange,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        content()
    }
}

@Composable
private fun TaskItemRow(task: BackupTask) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            task.name.ifEmpty { "未命名任务" },
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            task.schedule.takeIf { it.isNotBlank() }?.let { "定时: $it" }
                ?: task.command.takeIf { it.isNotBlank() }?.let { "命令: ${it.take(40)}${if (it.length > 40) "..." else ""}" }
                ?: "无命令",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EnvItemRow(env: BackupEnv) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(env.name, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(
            env.value.takeIf { it.isNotBlank() }?.let { "值: ${it.take(50)}${if (it.length > 50) "..." else ""}" }
                ?: "空值",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SegRuleItemRow(key: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(key.removePrefix("seg_"), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(
            value.takeIf { it.isNotBlank() }?.let { "规则: ${it.take(60)}${if (it.length > 60) "..." else ""}" }
                ?: "空规则",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ScriptItemRow(script: BackupScript) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            script.path.substringAfterLast("/"),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            "${script.content.length} 字符",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ConfigItemRow(config: BackupConfigFile) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(config.path, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(
            "${config.content.length} 字符",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LocalFileItemRow(file: BackupLocalFile) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(file.path, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(
            "${file.content.length} 字符",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LocalTaskItemRow(task: BackupLocalTask) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(task.name, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(
            buildString {
                append(task.scriptPath)
                if (task.cron.isNotBlank()) append(" · ").append(task.cron)
                if (task.enabled) append(" · 已启用")
            },
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LocalEnvItemRow(env: BackupLocalEnv) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(env.name, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(
            buildString {
                append(if (env.secret) "密钥" else "变量")
                append(" · ").append(if (env.enabled) "启用" else "停用")
                if (env.remarks.isNotBlank()) append(" · ").append(env.remarks)
            },
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LocalRunLogItemRow(entry: BackupLocalRunLog) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(entry.runId, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(
            "${entry.log.length} 字符 · 运行日志" +
                if (entry.meta.isBlank()) "（无元数据）" else "（含元数据）",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PanelInstanceItemRow(panel: BackupPanelInstance) {
    val typeLabel = when {
        panel.type.uppercase().startsWith("QINGLONG") -> "青龙"
        panel.type.uppercase() == "BAIHU" -> "白虎"
        else -> panel.type
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            "${panel.name}（$typeLabel）",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            buildString {
                append(panel.baseUrl)
                val hasCred = !panel.username.isNullOrBlank() || !panel.token.isNullOrBlank()
                if (hasCred) append(" · 含登录凭据")
            },
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BackupCategoryRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    count: Int
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("$count 项", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RestoreReportCard(report: RestoreReport) {
    val hasError = report.failed > 0 || report.errors.isNotEmpty()
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (hasError) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.surface
        )
    ) {
        // SelectionContainer：报告文本可长按选择复制（便于反馈报错内容）
        SelectionContainer {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        report.category,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "成功 ${report.success} / 跳过 ${report.skipped} / 失败 ${report.failed}",
                        fontSize = 11.sp,
                        color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (report.skipped > 0) {
                    Text(
                        "跳过 ${report.skipped} 项（内容不完整或来源面板类型不匹配）",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                report.errors.take(3).forEach { err ->
                    Text(
                        "• $err",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (report.errors.size > 3) {
                    Text("…另有 ${report.errors.size - 3} 条错误", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
