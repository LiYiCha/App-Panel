package com.panel.app.ui.viewmodel

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.panel.app.data.adapter.BaihuPanelAdapter
import com.panel.app.data.adapter.QinglongApiHelpers
import com.panel.app.data.adapter.QinglongV10Adapter
import com.panel.app.data.adapter.QinglongV15Adapter
import com.panel.app.data.io.ImportedTextFile
import com.panel.app.data.io.TextFileImporter
import com.panel.app.data.remote.api.BaihuOpenApp
import com.panel.app.data.remote.api.QinglongV15Api
import com.panel.app.data.backup.*
import com.panel.app.data.cache.ScriptDiskCache
import com.panel.app.data.model.*
import com.panel.app.ui.components.ImportDuplicateStrategy
import com.panel.app.ui.components.ImportProgress
import com.panel.app.ui.components.ImportReport
import com.panel.app.data.model.RunningTaskInfo
import com.panel.app.data.remote.OtpRequiredException
import com.panel.app.data.remote.TwoFactorRequiredException
import com.panel.app.data.repository.PanelRepository
import com.panel.app.data.security.CredentialCipher
import com.panel.app.ui.screens.BottomNavScreen
import com.panel.app.ui.screens.SegRuleStore
import com.panel.app.script.LocalRestoreMode
import com.panel.app.script.LocalScriptFeature
import com.panel.app.util.PanelUrl
import com.panel.app.util.runSafely
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import javax.inject.Inject

/**
 * 刷新范围。
 *
 * 一次全量刷新会并发 7 个接口 + 串行读配置，青龙侧还会因脚本树逐目录补拉产生 N+1，
 * 实测一次可达 8+N 次请求。而绝大多数写操作（如保存一个环境变量、置顶一个任务）
 * 只影响其中一类数据，没必要把任务/订阅/变量/依赖/脚本树/配置/监控全部重打一遍。
 *
 * 因此写操作按需声明自己真正影响的类别，未声明的类别沿用内存中的既有数据。
 */
enum class RefreshScope { TASKS, SUBS, ENVS, DEPS, SCRIPTS, CONFIG, METRICS }

enum class RunningAnimStyle(val label: String) {
    BORDER_AND_SHIMMER("边框呼吸 + 底部流光"),
    SHIMMER_ONLY("仅底部流光条"),
    BORDER_ONLY("仅呼吸微光边框")
}

enum class RunningAnimSpeed(val label: String, val borderDurationMs: Int, val shimmerDurationMs: Int) {
    SLOW("舒缓", 1800, 2200),
    NORMAL("适中", 1200, 1500),
    FAST("明快", 800, 1000)
}

data class RunningCardAnimConfig(
    val enabled: Boolean = true,
    val style: RunningAnimStyle = RunningAnimStyle.BORDER_AND_SHIMMER,
    val speed: RunningAnimSpeed = RunningAnimSpeed.NORMAL,
    val intensity: Float = 0.78f
)

data class MainUiState(
    val isDarkTheme: Boolean = false,
    val selectedPanelIndex: Int = 0,
    val currentTab: BottomNavScreen = BottomNavScreen.Tasks,
    val panels: List<PanelInstance> = emptyList(),
    val tasks: List<UnifiedTask> = emptyList(),
    val subscriptions: List<UnifiedSubscription> = emptyList(),
    val envs: List<UnifiedEnv> = emptyList(),
    val scriptTree: List<ScriptNode> = emptyList(),
    val configFiles: List<String> = listOf("config.sh"),
    val selectedConfigFile: String = "config.sh",
    val configContent: String = "",
    val deps: List<UnifiedDep> = emptyList(),
    val activeLogContent: String = "",
    val activeTaskInstances: List<TaskInstanceRecord> = emptyList(),
    val isLoading: Boolean = false,
    val isAuthenticating: Boolean = false,
    val isDevMode: Boolean = false,
    val runningCardAnim: RunningCardAnimConfig = RunningCardAnimConfig(),
    val isTaskBatchMode: Boolean = false,
    val isEnvBatchMode: Boolean = false,
    val isDepBatchMode: Boolean = false,
    val isDatabaseReady: Boolean = false,
    val expandedScriptFolders: Set<String> = emptySet(),
    /** 正在懒加载子目录的目录路径集合（展开时空目录的目录项会临时显示为空） */
    val loadingScriptDirs: Set<String> = emptySet(),
    val expandedHistoryScripts: Set<String> = emptySet(),
    val toastMessage: String? = null,
    /** 最近一次数据刷新失败信息及所属范围，供顶部错误条与重试按钮使用 */
    val lastRefreshError: String? = null,
    val lastRefreshErrorScope: RefreshScope? = null,
    /** 正在保存的脚本路径，用于禁用保存按钮并显示“保存中” */
    val savingScriptPath: String? = null,
    /** 配置文件保存中，用于禁用保存按钮 */
    val isSavingConfig: Boolean = false,
    /** 是否信任自签名证书（默认开启，兼容局域网 HTTPS 面板） */
    val allowInsecureTls: Boolean = false,
    /** 非空表示该面板开启了两步验证，等待用户输入动态验证码 */
    val otpPendingPanel: PanelInstance? = null,
    /** 非空表示自动重登已确认失败（密码错误等认证类原因，非网络），UI 应回到该面板的登录页 */
    val reloginPanelId: String? = null,
    /** 脚本内容缓存：路径 -> 内容 */
    val scriptViewerCache: Map<String, String> = emptyMap(),
    val scriptViewerLoadingPath: String? = null,
    val scriptViewerErrorPath: String? = null,
    val scriptViewerError: String? = null,
    val depsLoadError: String? = null,
    /** 任务/服务器日志缓存：key -> 日志文本 */
    val taskLogCache: Map<String, String> = emptyMap(),
    /** 任务执行耗时缓存：logKey/id/taskId -> 格式化耗时 */
    val taskDurationCache: Map<String, String> = emptyMap()
)

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: PanelRepository,
    private val localScriptFeature: LocalScriptFeature
) : ViewModel() {

    private val prefs: SharedPreferences = context.getSharedPreferences("panel_hub_prefs", Context.MODE_PRIVATE)
    private val gson = com.google.gson.Gson()

    // 标记是否已发起过网络请求获取数据
    private var hasNetworkDataLoaded = false

    /** 仪表盘上次成功拉取时间 panelId -> 时间戳，配合 TTL 复用缓存 */
    private val dashboardFetchedAt = mutableMapOf<String, Long>()
    private val dashboardTtlMs = 60_000L

    /** 配置文件失效记忆 panelId -> 确认读不到的文件名（列表有名字、磁盘没有），持久化到 prefs 跨重启生效 */
    private fun brokenConfigSet(panelId: String): MutableSet<String> =
        (prefs.getStringSet("broken_cfg_$panelId", emptySet()) ?: emptySet()).toMutableSet()

    private fun saveBrokenConfigSet(panelId: String, set: Set<String>) {
        prefs.edit { putStringSet("broken_cfg_$panelId", set) }
    }

    /** 本会话已做过请求级自愈重登的面板（每面板最多一次，防止 401→重登→失败的循环） */
    private val sessionHealedPanels = mutableSetOf<String>()

    /** 面板 host 是否已知开启了两步验证（持久化；登录页据此直接带出验证码框） */
    fun isTwoFactorKnown(host: String): Boolean =
        host.isNotEmpty() && prefs.getBoolean("2fa_$host", false)

    private fun hostOf(url: String): String = try {
        java.net.URI(url).host ?: ""
    } catch (e: Exception) {
        ""
    }

    fun markTwoFactorKnown(host: String) {
        if (host.isNotEmpty()) prefs.edit { putBoolean("2fa_$host", true) }
    }

    // ==================== 白虎应用市场（open2api，Bearer OpenAPI Token） ====================

    private fun openApiTokenKey(panelId: String) = "openapi_token_$panelId"

    /** OpenAPI Token：无则现场生成并持久化（生成接口走 JWT，无需用户操作） */
    private suspend fun baihuOpenApiToken(panel: PanelInstance): Result<String> {
        val adapter = repository.getAdapter(panel)
        if (adapter !is BaihuPanelAdapter) return Result.failure(Exception("仅白虎面板支持应用市场"))
        val existing = prefs.getString(openApiTokenKey(panel.id), null)
        val res = adapter.ensureOpenApiToken(existing)
        res.onSuccess { prefs.edit { putString(openApiTokenKey(panel.id), it) } }
        return res
    }

    private fun baihuAppsCall(onResult: (Result<List<BaihuOpenApp>>) -> Unit, call: suspend (BaihuPanelAdapter, String) -> Result<List<BaihuOpenApp>>) {
        viewModelScope.launch {
            val panel = getActivePanel()
            baihuOpenApiToken(panel)
                .onSuccess { token ->
                    val adapter = repository.getAdapter(panel)
                    if (adapter is BaihuPanelAdapter) onResult(call(adapter, token)) else onResult(Result.failure(Exception("仅白虎面板支持")))
                }
                .onFailure { onResult(Result.failure(it)) }
        }
    }

    fun loadBaihuInstalledApps(onResult: (Result<List<BaihuOpenApp>>) -> Unit) =
        baihuAppsCall(onResult) { a, t -> a.listInstalledApps(t) }

    fun loadBaihuStoreApps(onResult: (Result<List<BaihuOpenApp>>) -> Unit) =
        baihuAppsCall(onResult) { a, t -> a.listStoreApps(t) }

    fun updateBaihuApp(appId: String, onResult: (Result<Boolean>) -> Unit) =
        baihuAppAction(appId, onResult) { a, t, id -> a.updateApp(t, id) }

    fun rollbackBaihuApp(appId: String, onResult: (Result<Boolean>) -> Unit) =
        baihuAppAction(appId, onResult) { a, t, id -> a.rollbackApp(t, id) }

    fun toggleBaihuAutoUpdate(appId: String, enabled: Boolean, onResult: (Result<Boolean>) -> Unit) =
        baihuAppAction(appId, onResult) { a, t, id -> a.setAppAutoUpdate(t, id, enabled) }

    fun applyBaihuApp(pathOrUrl: String, onResult: (Result<Boolean>) -> Unit) {
        viewModelScope.launch {
            val panel = getActivePanel()
            baihuOpenApiToken(panel)
                .onSuccess { token ->
                    val adapter = repository.getAdapter(panel)
                    if (adapter is BaihuPanelAdapter) onResult(adapter.applyApp(token, pathOrUrl))
                    else onResult(Result.failure(Exception("仅白虎面板支持")))
                }
                .onFailure { onResult(Result.failure(it)) }
        }
    }

    private fun baihuAppAction(
        appId: String,
        onResult: (Result<Boolean>) -> Unit,
        action: suspend (BaihuPanelAdapter, String, String) -> Result<Boolean>
    ) {
        viewModelScope.launch {
            val panel = getActivePanel()
            baihuOpenApiToken(panel)
                .onSuccess { token ->
                    val adapter = repository.getAdapter(panel)
                    if (adapter is BaihuPanelAdapter) onResult(action(adapter, token, appId))
                    else onResult(Result.failure(Exception("仅白虎面板支持")))
                }
                .onFailure { onResult(Result.failure(it)) }
        }
    }

    private fun readDiskCacheDirect(panelId: String): CachedPanelData? {
        try {
            val file = java.io.File(context.filesDir, "cache/panel_cache_${panelId}.json")
            if (!file.exists() || file.length() == 0L) return null
            val json = file.readText()
            if (json.isBlank()) return null
            return try {
                gson.fromJson(json, CachedPanelData::class.java)
            } catch (_: Exception) {
                val root = JsonParser.parseString(json).asJsonObject
                fun <T> readList(name: String, type: java.lang.reflect.Type): List<T> =
                    root.get(name)?.takeIf { !it.isJsonNull }?.let {
                        runCatching { gson.fromJson<List<T>>(it, type) }.getOrNull()
                    }.orEmpty()
                CachedPanelData(
                    tasks = readList("tasks", object : TypeToken<List<UnifiedTask>>() {}.type),
                    envs = readList("envs", object : TypeToken<List<UnifiedEnv>>() {}.type),
                    subscriptions = readList("subscriptions", object : TypeToken<List<UnifiedSubscription>>() {}.type),
                    deps = readList("deps", object : TypeToken<List<UnifiedDep>>() {}.type),
                    scriptTree = readList("scriptTree", object : TypeToken<List<ScriptNode>>() {}.type),
                    configFiles = readList("configFiles", object : TypeToken<List<String>>() {}.type),
                    selectedConfigFile = root.get("selectedConfigFile")?.takeIf { !it.isJsonNull }?.asString ?: "config.sh",
                    configContent = root.get("configContent")?.takeIf { !it.isJsonNull }?.asString ?: "",
                    activeTaskInstances = readList("activeTaskInstances", object : TypeToken<List<TaskInstanceRecord>>() {}.type)
                )
            }
        } catch (e: Exception) {
            com.panel.app.data.logger.AppLogger.log(
                com.panel.app.data.logger.LogLevel.WARN,
                "Cache",
                "读取本地缓存失败 [$panelId]: ${e.message}"
            )
            return null
        }
    }

    private fun loadDiskCache(panelId: String) {
        val data = readDiskCacheDirect(panelId) ?: return
        val currentActive = getActivePanel()
        if (currentActive.id == panelId) {
            _uiState.update { current ->
                current.copy(
                    tasks = if (current.tasks.isEmpty()) data.tasks else current.tasks,
                    envs = if (current.envs.isEmpty()) data.envs else current.envs,
                    subscriptions = if (current.subscriptions.isEmpty()) data.subscriptions else current.subscriptions,
                    deps = if (current.deps.isEmpty()) data.deps else current.deps,
                    scriptTree = if (current.scriptTree.isEmpty()) data.scriptTree else current.scriptTree,
                    configFiles = if (current.configFiles.isEmpty()) data.configFiles else current.configFiles,
                    selectedConfigFile = if (current.selectedConfigFile.isBlank() || current.selectedConfigFile == "config.sh") data.selectedConfigFile else current.selectedConfigFile,
                    configContent = if (current.configContent.isEmpty()) data.configContent else current.configContent,
                    activeTaskInstances = if (current.activeTaskInstances.isEmpty()) data.activeTaskInstances else current.activeTaskInstances
                )
            }
        }
    }

    /** 串行化快照写入，避免刷新与防抖两条路径同时写同一个临时文件 */
    private val cacheWriteMutex = Mutex()

    private fun saveDiskCache(
        panelId: String,
        tasks: List<UnifiedTask>,
        envs: List<UnifiedEnv>,
        subs: List<UnifiedSubscription>,
        deps: List<UnifiedDep>,
        scriptTree: List<ScriptNode>,
        configFiles: List<String>,
        selectedConfigFile: String,
        configContent: String,
        activeTaskInstances: List<TaskInstanceRecord> = _uiState.value.activeTaskInstances
    ) {
        val data = CachedPanelData(
            tasks = tasks,
            envs = envs,
            subscriptions = subs,
            deps = deps,
            scriptTree = scriptTree,
            configFiles = configFiles,
            selectedConfigFile = selectedConfigFile,
            configContent = configContent,
            activeTaskInstances = activeTaskInstances
        )
        // 序列化与落盘全部在 IO 线程，调用方（含 Result.fold 非挂起回调）只做一次轻量派发
        viewModelScope.launch(Dispatchers.IO) {
            cacheWriteMutex.withLock { writeCacheFile(panelId, data) }
        }
    }

    /** 纯 IO：序列化并原子替换缓存文件 */
    private fun writeCacheFile(panelId: String, data: CachedPanelData) {
        try {
            val cacheFolder = java.io.File(context.filesDir, "cache")
            if (!cacheFolder.exists()) cacheFolder.mkdirs()
            val file = java.io.File(cacheFolder, "panel_cache_${panelId}.json")
            val tempFile = java.io.File(cacheFolder, "panel_cache_${panelId}.tmp")
            tempFile.writeText(gson.toJson(data))
            if (tempFile.exists()) {
                if (file.exists()) file.delete()
                tempFile.renameTo(file)
            }
        } catch (e: Exception) {
            com.panel.app.data.logger.AppLogger.log(
                com.panel.app.data.logger.LogLevel.WARN,
                "Cache",
                "写入面板 [$panelId] 本地缓存失败: ${e.message}"
            )
        }
    }

    private var persistJob: Job? = null

    /** 保存当前所有内存状态到当前面板的磁盘快照（250ms 防抖，合并连续操作） */
    fun persistCurrentStateToDiskCache() {
        val active = getActivePanel()
        val s = _uiState.value
        val data = CachedPanelData(
            tasks = s.tasks,
            envs = s.envs,
            subscriptions = s.subscriptions,
            deps = s.deps,
            scriptTree = s.scriptTree,
            configFiles = s.configFiles,
            selectedConfigFile = s.selectedConfigFile,
            configContent = s.configContent,
            activeTaskInstances = s.activeTaskInstances
        )
        persistJob?.cancel()
        persistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(250)
            cacheWriteMutex.withLock { writeCacheFile(active.id, data) }
        }
    }

    /** 面板快照写入 prefs 前先加密敏感字段，与 Room 使用同一套密文格式 */
    private fun panelsSnapshotJson(panels: List<PanelInstance>): String =
        gson.toJson(panels.map {
            it.copy(
                password = CredentialCipher.encrypt(it.password),
                token = CredentialCipher.encrypt(it.token)
            )
        })

    private fun buildInitialUiState(): MainUiState {
        val isDark = prefs.getBoolean("is_dark_theme", false)
        val isDev = prefs.getBoolean("is_dev_mode", false)
        val savedActiveId = prefs.getString("active_panel_id", null)
        val animEnabled = prefs.getBoolean("running_anim_enabled", true)
        val animStyle = runCatching {
            RunningAnimStyle.valueOf(prefs.getString("running_anim_style", RunningAnimStyle.BORDER_AND_SHIMMER.name)!!)
        }.getOrDefault(RunningAnimStyle.BORDER_AND_SHIMMER)
        val animSpeed = runCatching {
            RunningAnimSpeed.valueOf(prefs.getString("running_anim_speed", RunningAnimSpeed.NORMAL.name)!!)
        }.getOrDefault(RunningAnimSpeed.NORMAL)
        val animIntensity = prefs.getFloat("running_anim_intensity", 0.78f).coerceIn(0.35f, 1.0f)
        val runningCardAnim = RunningCardAnimConfig(
            enabled = animEnabled,
            style = animStyle,
            speed = animSpeed,
            intensity = animIntensity
        )

        // 1. 从 SharedPreferences 快速读取缓存的面板列表（敏感字段为密文，读后立即解密）
        val cachedPanelsJson = prefs.getString("cached_panels_list", null)
        val cachedPanels: List<PanelInstance> = if (!cachedPanelsJson.isNullOrBlank()) {
            runCatching {
                val listType = object : TypeToken<List<PanelInstance>>() {}.type
                gson.fromJson<List<PanelInstance>>(cachedPanelsJson, listType)
            }.getOrNull().orEmpty().map {
                it.copy(
                    password = CredentialCipher.decryptOrNull(it.password),
                    token = CredentialCipher.decryptOrNull(it.token)
                )
            }
        } else emptyList()

        val activeIndex = if (cachedPanels.isNotEmpty() && savedActiveId != null) {
            cachedPanels.indexOfFirst { it.id == savedActiveId }.takeIf { it >= 0 } ?: 0
        } else 0
        val activePanelId = if (cachedPanels.isNotEmpty()) cachedPanels[activeIndex].id else savedActiveId

        // 2. 从本地磁盘同步加载当前面板的离线快照，冷启动第一帧即刻呈现已有数据。
        //    超过 512KB 的缓存不在这里同步解析（脚本树很大时会拖慢首帧），交给 initData 的 IO 兜底。
        val diskData = if (!activePanelId.isNullOrBlank()) {
            runCatching {
                val cacheFile = java.io.File(context.filesDir, "cache/panel_cache_$activePanelId.json")
                if (cacheFile.exists() && cacheFile.length() <= 512 * 1024) {
                    readDiskCacheDirect(activePanelId)
                } else null
            }.getOrNull()
        } else null

        return MainUiState(
            isDarkTheme = isDark,
            isDevMode = isDev,
            allowInsecureTls = prefs.getBoolean("allow_insecure_tls", false),
            runningCardAnim = runningCardAnim,
            isDatabaseReady = cachedPanels.isNotEmpty(),
            panels = cachedPanels,
            selectedPanelIndex = activeIndex,
            tasks = diskData?.tasks.orEmpty(),
            envs = diskData?.envs.orEmpty(),
            subscriptions = diskData?.subscriptions.orEmpty(),
            deps = diskData?.deps.orEmpty(),
            scriptTree = diskData?.scriptTree.orEmpty(),
            configFiles = diskData?.configFiles.orEmpty(),
            selectedConfigFile = diskData?.selectedConfigFile ?: "config.sh",
            configContent = diskData?.configContent.orEmpty(),
            activeTaskInstances = diskData?.activeTaskInstances.orEmpty(),
            expandedHistoryScripts = prefs.getStringSet("history_expanded", emptySet())?.toSet().orEmpty(),
            isLoading = false
        )
    }

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        com.panel.app.data.logger.AppLogger.isDevModeEnabled = _uiState.value.isDevMode
        initData()
    }

    fun getActivePanel(): PanelInstance {
        val list = _uiState.value.panels
        val savedActiveId = prefs.getString("active_panel_id", null)
        if (savedActiveId != null) {
            val matched = list.firstOrNull { it.id == savedActiveId }
            if (matched != null) return matched
        }
        val idx = _uiState.value.selectedPanelIndex.coerceIn(0, maxOf(list.size - 1, 0))
        return list.getOrNull(idx) ?: PanelInstance(
            "baihu-local", "白虎面板", PanelType.BAIHU, "http://127.0.0.1:5700", isLocalServer = true
        )
    }

    private fun initData() {
        // 历史明文凭据一次性加密迁移（幂等，prefs 标记保证只跑一次）
        viewModelScope.launch(Dispatchers.IO) { repository.migrateCredentialsOnce() }
        viewModelScope.launch {
            repository.panelsFlow.collect { panelList ->
                // 彻底清理无账号密码且无 token 的虚假/历史残留面板
                val validPanels = panelList.filter {
                    CredentialCipher.isEncrypted(it.token) || CredentialCipher.isEncrypted(it.password) ||
                        !it.token.isNullOrEmpty() || (!it.username.isNullOrEmpty() && !it.password.isNullOrEmpty())
                }
                if (validPanels.size != panelList.size) {
                    panelList.filter {
                        !CredentialCipher.isEncrypted(it.token) && !CredentialCipher.isEncrypted(it.password) &&
                            it.token.isNullOrEmpty() && it.username.isNullOrEmpty() && it.password.isNullOrEmpty()
                    }
                        .forEach { repository.deletePanel(it.id) }
                }

                if (validPanels.isNotEmpty()) {
                    val savedActiveId = prefs.getString("active_panel_id", null)
                    val targetIdx = if (savedActiveId != null) {
                        validPanels.indexOfFirst { it.id == savedActiveId }.takeIf { it >= 0 } ?: 0
                    } else {
                        _uiState.value.selectedPanelIndex.coerceIn(0, validPanels.size - 1)
                    }
                    val activePanel = validPanels[targetIdx]
                    val previousActiveId = _uiState.value.panels.getOrNull(_uiState.value.selectedPanelIndex)?.id
                    val isPanelChanged = previousActiveId != null && previousActiveId != activePanel.id

                    // 写入 SharedPreferences 面板列表快照
                    prefs.edit { putString("cached_panels_list", panelsSnapshotJson(validPanels)) }

                    val currentTasks = _uiState.value.tasks
                    val needLoadDiskCache = isPanelChanged || currentTasks.isEmpty()

                    _uiState.value = _uiState.value.copy(
                        isDatabaseReady = true,
                        panels = validPanels,
                        selectedPanelIndex = targetIdx,
                        tasks = if (isPanelChanged) emptyList() else currentTasks,
                        subscriptions = if (isPanelChanged) emptyList() else _uiState.value.subscriptions,
                        envs = if (isPanelChanged) emptyList() else _uiState.value.envs,
                        deps = if (isPanelChanged) emptyList() else _uiState.value.deps,
                        scriptTree = if (isPanelChanged) emptyList() else _uiState.value.scriptTree,
                        configFiles = if (isPanelChanged) emptyList() else _uiState.value.configFiles,
                        selectedConfigFile = if (isPanelChanged) "" else _uiState.value.selectedConfigFile,
                        activeTaskInstances = if (isPanelChanged) emptyList() else _uiState.value.activeTaskInstances
                    )

                    // 1. 如果面板发生改变或尚未加载到数据，恢复磁盘缓存
                    if (needLoadDiskCache) {
                        viewModelScope.launch(Dispatchers.IO) {
                            loadDiskCache(activePanel.id)
                        }
                    }
                    // 2. 在后台异步发起网络同步（不阻塞 UI）
                    if (!hasNetworkDataLoaded) {
                        refreshPanelRemoteData(activePanel)
                    }
                } else {
                    prefs.edit { remove("cached_panels_list") }
                    _uiState.value = _uiState.value.copy(
                        isDatabaseReady = true,
                        panels = emptyList(),
                        selectedPanelIndex = 0,
                        tasks = emptyList(),
                        subscriptions = emptyList(),
                        envs = emptyList(),
                        deps = emptyList(),
                        scriptTree = emptyList(),
                        activeTaskInstances = emptyList()
                    )
                }
            }
        }
    }

    fun selectTab(tab: BottomNavScreen) {
        // 重复点击当前 Tab 不做任何事，避免整页无意义重组
        if (_uiState.value.currentTab == tab) return
        _uiState.value = _uiState.value.copy(currentTab = tab)
    }

    fun toggleTheme() {
        val newTheme = !_uiState.value.isDarkTheme
        prefs.edit { putBoolean("is_dark_theme", newTheme) }
        _uiState.value = _uiState.value.copy(isDarkTheme = newTheme)
    }

    fun switchPanel(index: Int) {
        val panels = _uiState.value.panels
        if (index in panels.indices) {
            val targetPanel = panels[index]
            com.panel.app.data.logger.AppLogger.beginTrace(
                "切换面板",
                mapOf("目标面板" to targetPanel.name)
            )
            setActivePanelId(targetPanel.id)
            val cached = readDiskCacheDirect(targetPanel.id)
            _uiState.value = _uiState.value.copy(
                selectedPanelIndex = index,
                tasks = cached?.tasks.orEmpty(),
                subscriptions = cached?.subscriptions.orEmpty(),
                envs = cached?.envs.orEmpty(),
                deps = cached?.deps.orEmpty(),
                scriptTree = cached?.scriptTree.orEmpty(),
                configFiles = cached?.configFiles.orEmpty(),
                selectedConfigFile = cached?.selectedConfigFile ?: "config.sh",
                configContent = cached?.configContent.orEmpty(),
                activeTaskInstances = cached?.activeTaskInstances.orEmpty()
            )
            hasNetworkDataLoaded = false
            viewModelScope.launch(Dispatchers.IO) {
                if (cached == null) {
                    loadDiskCache(targetPanel.id)
                }
                if (!hasNetworkDataLoaded) {
                    refreshPanelRemoteData(targetPanel)
                }
            }
        }
    }

    /**
     * 调用一个面板接口，把"抛异常"和"返回失败 Result"统一成同一个失败 [Result]。
     *
     * 适配器方法声明上都是"不抛异常的"，但两处例外会让它违约：
     * Gson 把 null 塞进 Kotlin 非空字段后读取时的 NPE、构造 Retrofit 时的
     * IllegalArgumentException 等。异常一旦冒出 `await()`，
     * 而 `viewModelScope.launch` 没有异常处理器，就会走到 Thread 的
     * UncaughtExceptionHandler —— 直接闪退。
     */
    private suspend fun <T> safeCall(block: suspend () -> Result<T>): Result<T> =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    /** [safeCall] 的并发版，用于一次并发拉起全部核心接口 */
    private fun <T> CoroutineScope.safeAsync(block: suspend () -> Result<T>): Deferred<Result<T>> =
        async { safeCall(block) }

    /** 判断接口返回的异常是否为 Token 过期或未授权等可自动刷新凭据恢复的错误 */
    private fun isAuthException(e: Throwable?): Boolean {
        val msg = e?.message?.lowercase() ?: return false
        return msg.contains("401") ||
                msg.contains("鉴权") ||
                msg.contains("未登录") ||
                msg.contains("登录失效") ||
                msg.contains("登录已过期") ||
                msg.contains("jwt") ||
                msg.contains("unauthorized") ||
                msg.contains("token") ||
                msg.contains("凭据已失效")
    }

    /** 判断异常是否为网络类失败（连不上/超时/DNS）——这类失败不该归咎凭据，也不跳登录页 */
    private fun isNetworkFailure(e: Throwable?): Boolean {
        val msg = (e?.message ?: "").lowercase()
        return msg.contains("连接失败") ||
                msg.contains("网络异常") ||
                msg.contains("网络") ||
                msg.contains("无法连接") ||
                msg.contains("timeout") ||
                msg.contains("timed out") ||
                msg.contains("unable to resolve") ||
                msg.contains("failed to connect") ||
                msg.contains("econnrefused") ||
                msg.contains("econnreset")
    }

    /**
     * 自动重登确认失败（密码错误/凭据失效等认证类原因，非网络）：
     * 停止静默重试风暴，置位 reloginPanelId 让 UI 导航到登录页，并把原因透传给用户。
     */
    private fun requestReloginAtLogin(panel: PanelInstance, reason: String) {
        _uiState.value = _uiState.value.copy(
            reloginPanelId = panel.id,
            isLoading = false,
            toastMessage = "「${panel.name}」$reason，请重新登录"
        )
    }

    /** 登录页导航完成后清除信号（一次性） */
    fun clearForceRelogin() {
        if (_uiState.value.reloginPanelId != null) {
            _uiState.value = _uiState.value.copy(reloginPanelId = null)
        }
    }

    /**
     * 写入"当前工作面板" id。
     * 必须用 `commit = true` 同步落盘：`SharedPreferences.edit {}` 默认是 `apply()`（异步），
     * 写盘完成前 Room 的 panelsFlow 可能已经推送新一轮面板列表，
     * 此时 `initData` 读到的仍是旧 id，会拿着**上一个面板**去刷新
     * （现象就是：刚登录青龙，控制台却在报"失败去连接 118.x.x.x"这个白虎地址）。
     */
    private fun setActivePanelId(panelId: String) {
        prefs.edit(commit = true) { putString("active_panel_id", panelId) }
    }

    /**
     * 拉取面板远端数据。
     *
     * @param scopes 需要刷新的数据类别；传 null（默认）表示全量刷新。
     *               写操作应只传自己真正影响的类别，避免无谓的全量请求。
     */
    fun refreshPanelRemoteData(
        panel: PanelInstance,
        notifyOnNoCredential: Boolean = false,
        scopes: Set<RefreshScope>? = null
    ) {
        viewModelScope.launch {
            // 对应范围开始重新拉取时收起旧错误条，避免提示过期
            val errorScope = _uiState.value.lastRefreshErrorScope
            if (errorScope != null && (scopes == null || scopes.contains(errorScope))) {
                _uiState.value = _uiState.value.copy(
                    lastRefreshError = null,
                    lastRefreshErrorScope = null
                )
            }
            // 若面板无凭证，尝试使用已存账号密码静默认证；若无凭据直接停止，避免发空请求被 401 拦截
            var activePanel = panel
            if (activePanel.token.isNullOrEmpty()) {
                if (!activePanel.username.isNullOrEmpty() && !activePanel.password.isNullOrEmpty()) {
                    // 静默重登：这里的异常同样要就地收敛，否则冒到主线程就是闪退
                    val authRes = runSafely { repository.testAuthenticate(activePanel) }
                        .getOrElse { Result.failure(it) }
                    if (authRes.isSuccess && authRes.getOrNull() != null) {
                        activePanel = activePanel.copy(token = authRes.getOrNull())
                        repository.savePanel(activePanel)
                    } else {
                        if (getActivePanel().id == panel.id) {
                            val err = authRes.exceptionOrNull()
                            when {
                                // 面板开启 2FA（密码已验证正确）：与官方 web 一致，回登录页手动完成验证
                                err is TwoFactorRequiredException && getActivePanel().id == panel.id ->
                                    requestReloginAtLogin(panel, "面板已开启两步验证，请在登录页输入动态验证码")
                                // 认证类失败（密码错误等）：停止静默重试，回登录页并透传原因
                                !isNetworkFailure(err) && getActivePanel().id == panel.id ->
                                    requestReloginAtLogin(panel, "账号或密码验证失败${err?.message?.let { "（$it）" } ?: ""}")
                                // 网络失败：维持原提示，不跳登录页
                                else -> {
                                    _uiState.value = _uiState.value.copy(
                                        isLoading = false,
                                        toastMessage = "面板未登录或账号密码失效，请重新登录"
                                    )
                                }
                            }
                        }
                        return@launch
                    }
                } else {
                    if (getActivePanel().id == panel.id) {
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            toastMessage = if (notifyOnNoCredential) "面板未登录，请先在面板管理登录" else _uiState.value.toastMessage
                        )
                    }
                    return@launch
                }
            }

            // 检查当前选中的面板是否匹配，不匹配则中止
            if (getActivePanel().id != activePanel.id) {
                return@launch
            }

            _uiState.value = _uiState.value.copy(isLoading = true)
            try {
                // 适配器在构造阶段就会用 baseUrl 建 Retrofit，地址非法会抛异常，
                // 这一步必须就地收敛，否则异常冒到主线程就是闪退
                val adapter = runSafely { repository.getAdapter(activePanel) }.getOrElse { e ->
                    if (getActivePanel().id == activePanel.id) {
                        _uiState.value = _uiState.value.copy(
                            toastMessage = "面板地址不可用: ${e.message ?: "无法创建连接"}"
                        )
                    }
                    return@launch
                }

                // V10 适配器自动升级：探测版本，>= 2.15 自动切换到 V15 适配器
                if (activePanel.type == PanelType.QINGLONG_V10) {
                    val v10Adapter = adapter as? QinglongV10Adapter
                    val shouldUpgrade = v10Adapter?.needsVersionUpgrade == true
                            || (v10Adapter?.probeVersion() == true)
                    if (shouldUpgrade) {
                        activePanel = activePanel.copy(type = PanelType.QINGLONG_V15)
                        repository.savePanel(activePanel)
                        val currentPanels = repository.panelsFlow.first()
                        _uiState.value = _uiState.value.copy(panels = currentPanels)
                    }
                }
                val effectiveAdapter = repository.getAdapter(activePanel)

                // 冷启动不再主动发登录请求（旧预重登逻辑即使 token 有效也会每次开机撞一次
                // /user/login，在服务端堆登录记录、触发失败限流）。token 缺失由上方静默重登
                // 处理，token 失效由请求级 401 自愈重登兜底（见下方 sessionHealedPanels 分支）。

                // 并发异步拉取：全部核心接口并发发起，拉取时间从 8-10s 降低到 1-2s。
                // scopes 非空时只发起真正需要的请求，其余类别沿用内存中已有数据。
                fun wants(scope: RefreshScope) = scopes == null || scope in scopes

                val tasksDeferred = if (wants(RefreshScope.TASKS)) safeAsync { effectiveAdapter.getTasks() } else null
                val subsDeferred = if (wants(RefreshScope.SUBS)) safeAsync { effectiveAdapter.getSubscriptions() } else null
                val envsDeferred = if (wants(RefreshScope.ENVS)) safeAsync { effectiveAdapter.getEnvs() } else null
                val depsDeferred = if (wants(RefreshScope.DEPS)) safeAsync { effectiveAdapter.getDeps() } else null
                val configFilesDeferred = if (wants(RefreshScope.CONFIG)) safeAsync { effectiveAdapter.getConfigFiles() } else null
                val scriptTreeDeferred = if (wants(RefreshScope.SCRIPTS)) safeAsync { effectiveAdapter.getScriptTree() } else null
                val metricsDeferred = if (wants(RefreshScope.METRICS)) safeAsync { effectiveAdapter.getMetrics() } else null

                val tasksRes = tasksDeferred?.await()
                val subsRes = subsDeferred?.await()
                val envsRes = envsDeferred?.await()
                val depsRes = depsDeferred?.await()
                val configFilesRes = configFilesDeferred?.await()
                val scriptTreeRes = scriptTreeDeferred?.await()
                val metricsRes = metricsDeferred?.await()

                // 再次检查用户是否在网络请求期间切换了面板，如果是则丢弃结果以防旧数据覆盖
                if (getActivePanel().id != activePanel.id) {
                    return@launch
                }

                // 关键：请求失败时**保留上一次的数据**。
                // 以前是 `getOrNull() ?: emptyList()`，一次网络抖动/断网就会：
                //  1. 把已加载的界面清成空（看起来像"未登录"）；
                //  2. 把空列表写进磁盘缓存 —— 断网进出一次，该面板的数据就永久没了。
                // 局部刷新时未发起请求的类别同样走这里，天然沿用既有数据。
                val previous = _uiState.value
                val remoteTasks = tasksRes?.getOrNull() ?: previous.tasks
                val remoteSubs = subsRes?.getOrNull() ?: previous.subscriptions
                val remoteEnvs = envsRes?.getOrNull() ?: previous.envs
                val remoteDeps = depsRes?.getOrNull() ?: previous.deps
                val remoteScriptTree = scriptTreeRes?.getOrNull() ?: previous.scriptTree

                // 过滤以 "-" 开头的非法文件名（服务端 ls 参数残留等解析产物）
                val fileList = (configFilesRes?.getOrNull() ?: previous.configFiles)
                    .filter { !it.startsWith("-") }
                val defaultFile = fileList.firstOrNull { it.equals("config.sh", ignoreCase = true) || it.equals("config.json", ignoreCase = true) }
                    ?: fileList.firstOrNull { !it.contains("/") && (it.endsWith(".sh") || it.endsWith(".json") || it.endsWith(".js")) }
                    ?: fileList.firstOrNull()
                    ?: "config.sh"
                var effectiveFile = defaultFile
                val configContentRes = when {
                    // 服务端明确返回空列表（如 demo 站文件树里没有任何配置类文件）：
                    // 跳过读取，不再用兜底文件名打注定 404/500 的请求
                    configFilesRes?.isSuccess == true && fileList.isEmpty() ->
                        Result.failure(Exception("该面板没有可用的配置文件"))
                    configFilesRes?.isSuccess == true -> {
                        // 失效文件记忆：上次确认读不到的文件（列表有名字、磁盘没有）直接跳过，
                        // 避免每次刷新都打一遍 500 日志；成功读到时从名单移除（服务端可能已重建）
                        val broken = brokenConfigSet(activePanel.id)
                        if (effectiveFile in broken) {
                            effectiveFile = fileList.firstOrNull { it !in broken } ?: effectiveFile
                        }
                        val primary = safeCall { effectiveAdapter.readConfig(effectiveFile) }
                        if (primary.isSuccess) {
                            broken.remove(effectiveFile)
                            saveBrokenConfigSet(activePanel.id, broken)
                            primary
                        } else {
                            broken.add(effectiveFile)
                            // 按列表顺序自动回退到下一个可读配置（最多再试 5 个）
                            var picked: Pair<String, Result<String>>? = null
                            var tried = 1
                            for (f in fileList) {
                                if (f == effectiveFile || f in broken || tried >= 5) continue
                                tried++
                                val r = safeCall { effectiveAdapter.readConfig(f) }
                                if (r.isSuccess) {
                                    picked = f to r
                                    break
                                }
                            }
                            if (picked != null) {
                                effectiveFile = picked.first
                                saveBrokenConfigSet(activePanel.id, broken)
                                picked.second
                            } else {
                                saveBrokenConfigSet(activePanel.id, broken)
                                primary
                            }
                        }
                    }
                    else -> Result.failure(configFilesRes?.exceptionOrNull() ?: Exception("配置文件列表加载失败"))
                }
                val content = configContentRes.getOrNull() ?: previous.configContent

                val previousPanel = _uiState.value.panels.firstOrNull { it.id == activePanel.id }
                val (cpu, ram) = metricsRes?.getOrNull()
                    ?: Pair(previousPanel?.cpuUsage ?: "--", previousPanel?.ramUsage ?: "--")

                val errorMsg = listOfNotNull(
                    tasksRes?.exceptionOrNull()?.let { "任务加载失败: ${it.message}" },
                    envsRes?.exceptionOrNull()?.let { "环境变量加载失败: ${it.message}" },
                    scriptTreeRes?.exceptionOrNull()?.let { "脚本文件加载失败: ${it.message}" },
                    subsRes?.exceptionOrNull()?.let { "订阅加载失败: ${it.message}" },
                    depsRes?.exceptionOrNull()?.let { "依赖加载失败: ${it.message}" }
                ).firstOrNull()

                // 凭据过期检测：若核心接口报 401/鉴权/JWT/Token 过期异常，且面板存有账号密码，
                // 立即执行静默重新登录换取新 Token 并自动重试，用户无感
                val hasAuthFailure = listOfNotNull(tasksRes, envsRes, scriptTreeRes, subsRes, depsRes)
                    .any { it.isFailure && isAuthException(it.exceptionOrNull()) }

                // 自愈重登每会话每面板最多一次：本会话已试过就不再重登（防止 401→重登→再失败→再重登的循环）
                if (hasAuthFailure && activePanel.id !in sessionHealedPanels &&
                    !activePanel.username.isNullOrEmpty() && !activePanel.password.isNullOrEmpty()
                ) {
                    sessionHealedPanels.add(activePanel.id)
                    // 已知开启 2FA：自动登录必然失败（420 需要动态码），直接回登录页不白发请求
                    if (isTwoFactorKnown(hostOf(activePanel.baseUrl))) {
                        if (getActivePanel().id == activePanel.id) {
                            requestReloginAtLogin(activePanel, "面板已开启两步验证，请在登录页输入动态验证码")
                        }
                        return@launch
                    }
                    repository.invalidateAdapter(activePanel.id)
                    val reauthRes = runSafely { repository.testAuthenticate(activePanel) }
                        .getOrElse { Result.failure(it) }
                    if (reauthRes.isSuccess && reauthRes.getOrNull() != null) {
                        val newToken = reauthRes.getOrNull()
                        val updatedPanel = activePanel.copy(token = newToken)
                        repository.savePanel(updatedPanel)
                        // 携带新鲜有效的 Token 重新发起拉取，不向用户报误导性的未登录错误
                        refreshPanelRemoteData(updatedPanel, notifyOnNoCredential, scopes)
                        return@launch
                    }
                    // 请求级自愈重登撞 420：持久化 2FA 标记，回登录页手动完成验证
                    if (reauthRes.exceptionOrNull() is TwoFactorRequiredException) {
                        markTwoFactorKnown(hostOf(activePanel.baseUrl))
                        if (getActivePanel().id == activePanel.id) {
                            requestReloginAtLogin(activePanel, "面板已开启两步验证，请在登录页输入动态验证码")
                        }
                        return@launch
                    }
                    // 重登失败且非网络原因（密码错误/限流等）：停止自愈风暴，回登录页让用户重新认证
                    if (!isNetworkFailure(reauthRes.exceptionOrNull())) {
                        if (getActivePanel().id == activePanel.id) {
                            requestReloginAtLogin(
                                activePanel,
                                "登录已过期且自动重登失败（${reauthRes.exceptionOrNull()?.message ?: "凭据无效"}）"
                            )
                        }
                        return@launch
                    }
                }

                if (errorMsg != null) {
                    com.panel.app.data.logger.AppLogger.log(
                        com.panel.app.data.logger.LogLevel.ERROR,
                        "RemoteSync",
                        errorMsg
                    )
                }

                val updatedPanels = _uiState.value.panels.map {
                    if (it.id == activePanel.id) it.copy(cpuUsage = cpu, ramUsage = ram) else it
                }
                prefs.edit { putString("cached_panels_list", panelsSnapshotJson(updatedPanels)) }

                val hasSuccess = listOfNotNull<Result<Any?>>(
                    tasksRes, envsRes, scriptTreeRes, subsRes, depsRes, configFilesRes
                ).any { it.isSuccess }
                if (hasSuccess) {
                    hasNetworkDataLoaded = true
                    saveDiskCache(activePanel.id, remoteTasks, remoteEnvs, remoteSubs, remoteDeps, remoteScriptTree, fileList, effectiveFile, content)
                }

                _uiState.value = _uiState.value.copy(
                    panels = updatedPanels,
                    tasks = remoteTasks,
                    subscriptions = remoteSubs,
                    envs = remoteEnvs,
                    deps = remoteDeps,
                    depsLoadError = depsRes?.let { if (it.isSuccess) null else it.exceptionOrNull()?.message }
                        ?: _uiState.value.depsLoadError,
                    configFiles = fileList,
                    selectedConfigFile = effectiveFile,
                    configContent = content,
                    scriptTree = remoteScriptTree,
                    toastMessage = errorMsg ?: _uiState.value.toastMessage
                )

                // 懒加载树刷新后 children 被重置：已展开目录逐个自动补拉，
                // 否则刷新一次已展开的白虎目录就全部变空
                _uiState.value.expandedScriptFolders.forEach { p ->
                    val n = findScriptNode(remoteScriptTree, p)
                    if (n?.isDir == true && n.children.isNullOrEmpty() &&
                        p !in _uiState.value.loadingScriptDirs
                    ) {
                        loadScriptDirectory(p)
                    }
                }
            } finally {
                if (getActivePanel().id == activePanel.id) {
                    _uiState.value = _uiState.value.copy(isLoading = false)
                }
            }
        }
    }

    fun toggleHistoryScriptExpanded(scriptName: String) {
        val current = _uiState.value.expandedHistoryScripts
        val updated = if (current.contains(scriptName)) current - scriptName else current + scriptName
        _uiState.value = _uiState.value.copy(expandedHistoryScripts = updated)
        prefs.edit { putStringSet("history_expanded", updated) }
    }

    /** 执行历史"默认展开前 5 组"只在首次生效（持久化），之后完全保留用户的展开/收起状态 */
    fun isHistoryAutoExpandDone(): Boolean = prefs.getBoolean("history_expanded_init", false)

    fun markHistoryAutoExpandDone() {
        prefs.edit { putBoolean("history_expanded_init", true) }
    }

    /** 细粒度局部刷新：仅拉取任务列表，避免下拉刷新触发全局全量 API */
    fun refreshTasks() {
        val activePanel = getActivePanel()
        if (activePanel.token.isNullOrEmpty()) {
            refreshPanelRemoteData(activePanel)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            val adapter = repository.getAdapter(activePanel)
            val res = adapter.getTasks()
            if (getActivePanel().id != activePanel.id) return@launch

            res.fold(
                onSuccess = { newTasks ->
                    _uiState.value = _uiState.value.copy(
                        tasks = newTasks,
                        isLoading = false
                    )
                    saveDiskCache(
                        activePanel.id,
                        newTasks,
                        _uiState.value.envs,
                        _uiState.value.subscriptions,
                        _uiState.value.deps,
                        _uiState.value.scriptTree,
                        _uiState.value.configFiles,
                        _uiState.value.selectedConfigFile,
                        _uiState.value.configContent
                    )
                },
                onFailure = { e ->
                    com.panel.app.data.logger.AppLogger.log(
                        com.panel.app.data.logger.LogLevel.ERROR,
                        "Tasks",
                        "刷新任务列表失败: ${e.message}"
                    )
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        toastMessage = "任务列表刷新失败: ${e.message}",
                        lastRefreshError = "任务列表刷新失败: ${e.message}",
                        lastRefreshErrorScope = RefreshScope.TASKS
                    )
                }
            )
        }
    }

    /** 细粒度局部刷新：仅拉取仓库/订阅同步列表 */
    fun refreshSubscriptions() {
        val activePanel = getActivePanel()
        if (activePanel.token.isNullOrEmpty()) {
            refreshPanelRemoteData(activePanel)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            val adapter = repository.getAdapter(activePanel)
            val res = adapter.getSubscriptions()
            if (getActivePanel().id != activePanel.id) return@launch

            res.fold(
                onSuccess = { newSubs ->
                    _uiState.value = _uiState.value.copy(
                        subscriptions = newSubs,
                        isLoading = false
                    )
                    saveDiskCache(
                        activePanel.id,
                        _uiState.value.tasks,
                        _uiState.value.envs,
                        newSubs,
                        _uiState.value.deps,
                        _uiState.value.scriptTree,
                        _uiState.value.configFiles,
                        _uiState.value.selectedConfigFile,
                        _uiState.value.configContent
                    )
                },
                onFailure = { e ->
                    com.panel.app.data.logger.AppLogger.log(
                        com.panel.app.data.logger.LogLevel.ERROR,
                        "Subscriptions",
                        "刷新订阅列表失败: ${e.message}"
                    )
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        toastMessage = "订阅列表刷新失败: ${e.message}",
                        lastRefreshError = "订阅列表刷新失败: ${e.message}",
                        lastRefreshErrorScope = RefreshScope.SUBS
                    )
                }
            )
        }
    }

    /** 细粒度局部刷新：仅拉取环境变量列表 */
    fun refreshEnvs() {
        val activePanel = getActivePanel()
        if (activePanel.token.isNullOrEmpty()) {
            refreshPanelRemoteData(activePanel)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            val adapter = repository.getAdapter(activePanel)
            val res = adapter.getEnvs()
            if (getActivePanel().id != activePanel.id) return@launch

            res.fold(
                onSuccess = { newEnvs ->
                    _uiState.value = _uiState.value.copy(
                        envs = newEnvs,
                        isLoading = false
                    )
                    saveDiskCache(
                        activePanel.id,
                        _uiState.value.tasks,
                        newEnvs,
                        _uiState.value.subscriptions,
                        _uiState.value.deps,
                        _uiState.value.scriptTree,
                        _uiState.value.configFiles,
                        _uiState.value.selectedConfigFile,
                        _uiState.value.configContent
                    )
                },
                onFailure = { e ->
                    com.panel.app.data.logger.AppLogger.log(
                        com.panel.app.data.logger.LogLevel.ERROR,
                        "Envs",
                        "刷新环境变量列表失败: ${e.message}"
                    )
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        toastMessage = "环境变量刷新失败: ${e.message}",
                        lastRefreshError = "环境变量刷新失败: ${e.message}",
                        lastRefreshErrorScope = RefreshScope.ENVS
                    )
                }
            )
        }
    }

    /** 细粒度局部刷新：仅拉取脚本文件树 */
    fun refreshScripts() {
        val activePanel = getActivePanel()
        if (activePanel.token.isNullOrEmpty()) {
            refreshPanelRemoteData(activePanel)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            val adapter = repository.getAdapter(activePanel)
            val res = adapter.getScriptTree()
            if (getActivePanel().id != activePanel.id) return@launch

            res.fold(
                onSuccess = { newTree ->
                    _uiState.value = _uiState.value.copy(
                        scriptTree = newTree,
                        isLoading = false
                    )
                    saveDiskCache(
                        activePanel.id,
                        _uiState.value.tasks,
                        _uiState.value.envs,
                        _uiState.value.subscriptions,
                        _uiState.value.deps,
                        newTree,
                        _uiState.value.configFiles,
                        _uiState.value.selectedConfigFile,
                        _uiState.value.configContent
                    )
                },
                onFailure = { e ->
                    com.panel.app.data.logger.AppLogger.log(
                        com.panel.app.data.logger.LogLevel.ERROR,
                        "Scripts",
                        "刷新脚本文件树失败: ${e.message}"
                    )
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        toastMessage = "脚本文件树刷新失败: ${e.message}",
                        lastRefreshError = "脚本文件树刷新失败: ${e.message}",
                        lastRefreshErrorScope = RefreshScope.SCRIPTS
                    )
                }
            )
        }
    }

    /** 细粒度局部刷新：仅拉取依赖列表 */
    fun refreshDeps() {
        val activePanel = getActivePanel()
        if (activePanel.token.isNullOrEmpty()) {
            refreshPanelRemoteData(activePanel)
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            val adapter = repository.getAdapter(activePanel)
            val res = adapter.getDeps()
            if (getActivePanel().id != activePanel.id) return@launch

            res.fold(
                onSuccess = { newDeps ->
                    _uiState.value = _uiState.value.copy(
                        deps = newDeps,
                        depsLoadError = null,
                        isLoading = false
                    )
                    saveDiskCache(
                        activePanel.id,
                        _uiState.value.tasks,
                        _uiState.value.envs,
                        _uiState.value.subscriptions,
                        newDeps,
                        _uiState.value.scriptTree,
                        _uiState.value.configFiles,
                        _uiState.value.selectedConfigFile,
                        _uiState.value.configContent
                    )
                },
                onFailure = { e ->
                    com.panel.app.data.logger.AppLogger.log(
                        com.panel.app.data.logger.LogLevel.ERROR,
                        "Deps",
                        "刷新依赖列表失败: ${e.message}"
                    )
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        depsLoadError = e.message,
                        toastMessage = "依赖列表刷新失败: ${e.message}",
                        lastRefreshError = "依赖列表刷新失败: ${e.message}",
                        lastRefreshErrorScope = RefreshScope.DEPS
                    )
                }
            )
        }
    }

    fun refreshCurrentPanel() {
        val active = getActivePanel()
        refreshPanelRemoteData(active, notifyOnNoCredential = true)
    }

    fun loginAndSavePanel(
        existingId: String?,
        name: String,
        type: PanelType,
        baseUrl: String,
        username: String,
        password: String,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isAuthenticating = true)

            // 地址先校验再发请求：非法地址会让 Retrofit 在构造适配器时抛 IllegalArgumentException，
            // 那一步在适配器的构造器里，业务层 catch 不到，会直接闪退
            val cleanUrl = PanelUrl.normalize(baseUrl).getOrElse { e ->
                val urlMsg = e.message ?: "面板地址格式不正确"
                _uiState.value = _uiState.value.copy(isAuthenticating = false, toastMessage = urlMsg)
                onResult(false, urlMsg)
                return@launch
            }

            // 规则：如果改变了 URL，则这是一个全新的面板实例（生成新 ID），保留原有旧实例；如果 URL 未变，则就地更新该实例
            val existingPanel = existingId?.let { id -> _uiState.value.panels.firstOrNull { it.id == id } }
            val isNewUrl = existingPanel != null && !existingPanel.baseUrl.trimEnd('/').equals(cleanUrl, ignoreCase = true)
            val finalId = if (existingPanel == null || isNewUrl) UUID.randomUUID().toString() else existingId

            val candidate = PanelInstance(
                id = finalId,
                name = name,
                type = type,
                baseUrl = cleanUrl,
                username = username,
                password = password
            )

            // 就地收敛异常：适配器构造、地址解析等阶段的异常不冒到主线程，统一变成登录失败提示
            val authResult = runSafely { repository.testAuthenticate(candidate) }
                .getOrElse { Result.failure(it) }
            _uiState.value = _uiState.value.copy(isAuthenticating = false)

            if (authResult.isSuccess) {
                val validToken = authResult.getOrNull()
                // 版本自动升级：V10 适配器登录时探测到实际版本 >= 2.15，自动切换为 V15 适配器
                val upgradedType = if (type == PanelType.QINGLONG_V10) {
                    val adapter = repository.getAdapter(candidate)
                    if (adapter.needsVersionUpgrade) PanelType.QINGLONG_V15 else type
                } else type
                val savedInstance = candidate.copy(token = validToken ?: candidate.token, type = upgradedType)
                setActivePanelId(savedInstance.id)
                repository.savePanel(savedInstance)
                val currentPanels = repository.panelsFlow.first()
                prefs.edit { putString("cached_panels_list", panelsSnapshotJson(currentPanels)) }
                val targetIndex = currentPanels.indexOfFirst { it.id == savedInstance.id }.let { if (it >= 0) it else 0 }
                _uiState.value = _uiState.value.copy(
                    panels = currentPanels,
                    selectedPanelIndex = targetIndex,
                    tasks = emptyList(),
                    subscriptions = emptyList(),
                    envs = emptyList(),
                    deps = emptyList(),
                    scriptTree = emptyList(),
                    isLoading = true,
                    toastMessage = "[$name] 登录成功！"
                )
                refreshPanelRemoteData(savedInstance)
                onResult(true, "登录成功")
            } else {
                val err = authResult.exceptionOrNull()
                // 两步验证：把待验证的面板挂到状态上，由登录页弹出验证码输入框
                // （白虎 = OtpRequiredException，青龙 = TwoFactorRequiredException）
                if (err is OtpRequiredException || err is TwoFactorRequiredException) {
                    _uiState.value = _uiState.value.copy(otpPendingPanel = candidate)
                    onResult(false, err.message ?: "请输入动态验证码")
                    return@launch
                }
                val msg = err?.message ?: "登录失败，请检查账号密码"
                _uiState.value = _uiState.value.copy(toastMessage = msg)
                onResult(false, msg)
            }
        }
    }

    /** 两步验证第二步：提交动态验证码 */
    fun submitOtp(code: String, onResult: (Boolean, String) -> Unit) {
        val panel = _uiState.value.otpPendingPanel ?: run {
            onResult(false, "验证会话已失效，请重新登录")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isAuthenticating = true)
            val adapter = repository.getAdapter(panel)
            val res = when (adapter) {
                is BaihuPanelAdapter -> runSafely { adapter.submitOtp(code.trim()) }
                // 青龙：PUT /user/two-factor/login（code+username+password 重新提交）
                is QinglongV15Adapter -> runSafely { adapter.loginTwoFactor(code.trim()) }
                else -> {
                    _uiState.value = _uiState.value.copy(isAuthenticating = false)
                    onResult(false, "当前面板不支持两步验证")
                    return@launch
                }
            }.getOrElse { Result.failure(it) }
            _uiState.value = _uiState.value.copy(isAuthenticating = false)
            if (res.isSuccess) {
                val saved = panel.copy(token = res.getOrNull())
                _uiState.value = _uiState.value.copy(otpPendingPanel = null)
                setActivePanelId(saved.id)
                repository.savePanel(saved)
                val currentPanels = repository.panelsFlow.first()
                prefs.edit { putString("cached_panels_list", panelsSnapshotJson(currentPanels)) }
                val targetIndex = currentPanels.indexOfFirst { it.id == saved.id }.let { if (it >= 0) it else 0 }
                _uiState.value = _uiState.value.copy(
                    panels = currentPanels,
                    selectedPanelIndex = targetIndex,
                    isLoading = true,
                    toastMessage = "[${saved.name}] 登录成功！"
                )
                refreshPanelRemoteData(saved)
                onResult(true, "登录成功")
            } else {
                val msg = res.exceptionOrNull()?.message ?: "验证码校验失败"
                _uiState.value = _uiState.value.copy(toastMessage = msg)
                onResult(false, msg)
            }
        }
    }

    fun cancelOtp() {
        _uiState.value = _uiState.value.copy(otpPendingPanel = null)
    }

    // ==================== 1. 任务管理 ====================
    fun runTask(taskId: String) {
        viewModelScope.launch {
            val panel = getActivePanel()
            val before = _uiState.value.tasks.firstOrNull { it.id == taskId } ?: return@launch

            _uiState.value = _uiState.value.copy(
                tasks = _uiState.value.tasks.map {
                    if (it.id == taskId) it.copy(isRunning = true, statusText = "运行中") else it
                },
                toastMessage = "任务开始执行..."
            )

            val res = repository.getAdapter(panel).runTask(listOf(taskId))
            if (!res.isSuccess) {
                if (getActivePanel().id == panel.id) {
                    _uiState.value = _uiState.value.copy(
                        tasks = _uiState.value.tasks.map {
                            if (it.id == taskId) it.copy(isRunning = before.isRunning, statusText = before.statusText) else it
                        },
                        toastMessage = "启动失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                    )
                }
                return@launch
            }

            // 60s 覆盖多数短任务；超时后交给手动刷新，不再无限轮询
            var consecutiveFailures = 0
            repeat(20) {
                delay(3000)
                // 每轮校验面板未切换，避免把旧面板结果写进新面板
                if (getActivePanel().id != panel.id) return@launch

                val freshTasks = repository.getAdapter(panel).getTasks().getOrNull()
                if (freshTasks == null) {
                    if (++consecutiveFailures >= 3) return@launch
                    return@repeat
                }
                consecutiveFailures = 0

                val target = freshTasks.firstOrNull { it.id == taskId } ?: return@launch
                _uiState.value = _uiState.value.copy(
                    tasks = _uiState.value.tasks.map { if (it.id == taskId) target else it }
                )
                if (!target.isRunning) return@launch
            }
        }
    }

    fun stopTask(taskId: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(toastMessage = "正在停止任务...")
            // 先拿真实结果再更新 UI：之前是先乐观置为"已停止"再发请求，失败也会被显示成成功
            val res = repository.getAdapter(getActivePanel()).stopTask(listOf(taskId))
            if (res.isSuccess) {
                val list = _uiState.value.tasks.map {
                    if (it.id == taskId) it.copy(isRunning = false, statusText = "已停止") else it
                }
                _uiState.value = _uiState.value.copy(tasks = list, toastMessage = "任务已停止")
            } else {
                _uiState.value = _uiState.value.copy(
                    toastMessage = "停止失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    fun toggleTask(taskId: String, enable: Boolean) {
        viewModelScope.launch {
            val panel = getActivePanel()
            val previous = _uiState.value.tasks.firstOrNull { it.id == taskId } ?: return@launch

            // 立即反馈，保证开关不卡顿
            _uiState.value = _uiState.value.copy(
                tasks = _uiState.value.tasks.map {
                    if (it.id == taskId) it.copy(isDisabled = !enable) else it
                }
            )

            val res = repository.getAdapter(panel).toggleTask(taskId, enable)
            // 请求期间切换了面板：结果属于旧面板，直接丢弃
            if (getActivePanel().id != panel.id) return@launch

            if (res.isSuccess) {
                persistCurrentStateToDiskCache()
            } else {
                // 只回滚 isDisabled，保留期间可能变化的 isRunning 等字段
                _uiState.value = _uiState.value.copy(
                    tasks = _uiState.value.tasks.map {
                        if (it.id == taskId) it.copy(isDisabled = previous.isDisabled) else it
                    },
                    toastMessage = "切换任务状态失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    fun createTask(name: String, command: String, schedule: String) {
        createTask(UnifiedTask(id = "", name = name, command = command, schedule = schedule, statusText = ""))
    }

    fun createTask(task: UnifiedTask) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).createTask(task)
            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "任务 [${task.name}] 创建成功！")
            } else {
                val err = res.exceptionOrNull()?.message ?: "未知错误"
                _uiState.value = _uiState.value.copy(toastMessage = "创建任务失败: $err")
            }
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.TASKS))
        }
    }

    fun updateTask(updated: UnifiedTask) {
        viewModelScope.launch {
            repository.getAdapter(getActivePanel()).updateTask(updated)
            val list = _uiState.value.tasks.map { if (it.id == updated.id) updated else it }
            _uiState.value = _uiState.value.copy(tasks = list, toastMessage = "任务 [${updated.name}] 修改成功！")
            persistCurrentStateToDiskCache()
        }
    }

    fun pinTask(taskId: String, pin: Boolean) {
        viewModelScope.launch {
            val list = _uiState.value.tasks.map { if (it.id == taskId) it.copy(isPinned = pin) else it }
            _uiState.value = _uiState.value.copy(tasks = list, toastMessage = if (pin) "任务已置顶 📌" else "已取消置顶")
            persistCurrentStateToDiskCache()
            repository.getAdapter(getActivePanel()).pinTask(listOf(taskId), pin)
        }
    }

    fun setTaskBatchMode(enabled: Boolean) {
        val list = _uiState.value.tasks.map { it.copy(selected = false) }
        _uiState.value = _uiState.value.copy(isTaskBatchMode = enabled, tasks = list)
    }

    fun toggleTaskSelection(taskId: String) {
        val list = _uiState.value.tasks.map { if (it.id == taskId) it.copy(selected = !it.selected) else it }
        _uiState.value = _uiState.value.copy(tasks = list)
    }

    fun selectAllTasks(select: Boolean) {
        val list = _uiState.value.tasks.map { it.copy(selected = select) }
        _uiState.value = _uiState.value.copy(tasks = list)
    }

    fun batchRunTasks(taskIds: List<String>) {
        viewModelScope.launch {
            val list = _uiState.value.tasks.map { if (taskIds.contains(it.id)) it.copy(isRunning = true, statusText = "运行中") else it }
            _uiState.value = _uiState.value.copy(tasks = list, toastMessage = "已下发运行 ${taskIds.size} 个任务")
            repository.getAdapter(getActivePanel()).runTask(taskIds)
        }
    }

    fun batchStopTasks(taskIds: List<String>) {
        viewModelScope.launch {
            val list = _uiState.value.tasks.map { if (taskIds.contains(it.id)) it.copy(isRunning = false, statusText = "已停止") else it }
            _uiState.value = _uiState.value.copy(tasks = list, toastMessage = "已停止 ${taskIds.size} 个任务")
            repository.getAdapter(getActivePanel()).stopTask(taskIds)
        }
    }

    fun batchToggleTasks(taskIds: List<String>, enable: Boolean) {
        viewModelScope.launch {
            val list = _uiState.value.tasks.map { if (taskIds.contains(it.id)) it.copy(isDisabled = !enable) else it }
            _uiState.value = _uiState.value.copy(tasks = list, toastMessage = "已批量${if (enable) "启用" else "禁用"} ${taskIds.size} 个任务")
            val adapter = repository.getAdapter(getActivePanel())
            for (id in taskIds) {
                adapter.toggleTask(id, enable)
            }
        }
    }

    fun batchPinTasks(taskIds: List<String>, pin: Boolean) {
        viewModelScope.launch {
            val list = _uiState.value.tasks.map { if (taskIds.contains(it.id)) it.copy(isPinned = pin) else it }
            _uiState.value = _uiState.value.copy(tasks = list, toastMessage = "已批量${if (pin) "置顶" else "取消置顶"} ${taskIds.size} 个任务")
            repository.getAdapter(getActivePanel()).pinTask(taskIds, pin)
        }
    }

    fun batchDeleteTasks(taskIds: List<String>) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(toastMessage = "正在删除 ${taskIds.size} 个任务...")
            val res = repository.getAdapter(getActivePanel()).deleteTask(taskIds)
            if (res.isSuccess) {
                val list = _uiState.value.tasks.filterNot { taskIds.contains(it.id) }
                _uiState.value = _uiState.value.copy(tasks = list, toastMessage = "已删除 ${taskIds.size} 个任务")
                persistCurrentStateToDiskCache()
            } else {
                val errMsg = res.exceptionOrNull()?.message ?: "未知错误"
                _uiState.value = _uiState.value.copy(toastMessage = "批量删除失败: $errMsg")
            }
        }
    }

    fun deleteTask(taskId: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(toastMessage = "正在删除任务...")
            val res = repository.getAdapter(getActivePanel()).deleteTask(listOf(taskId))
            if (res.isSuccess) {
                val list = _uiState.value.tasks.filterNot { it.id == taskId }
                _uiState.value = _uiState.value.copy(tasks = list, toastMessage = "任务已删除")
                persistCurrentStateToDiskCache()
            } else {
                val errMsg = res.exceptionOrNull()?.message ?: "未知错误"
                _uiState.value = _uiState.value.copy(toastMessage = "删除任务失败: $errMsg")
            }
        }
    }

    fun loadTaskInstancesAndLog(taskId: String, onLoaded: (List<TaskInstanceRecord>, String) -> Unit) {
        val cachedLog = _uiState.value.taskLogCache[taskId]
        if (!cachedLog.isNullOrBlank() && _uiState.value.activeTaskInstances.isNotEmpty()) {
            onLoaded(_uiState.value.activeTaskInstances, cachedLog)
        }
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val instancesRes = adapter.getTaskInstances(taskId)
            val logRes = adapter.getTaskLog(taskId)
            val remoteInstances = instancesRes.getOrNull()
            val instances = if (!remoteInstances.isNullOrEmpty()) {
                remoteInstances
            } else if (instancesRes.isSuccess && remoteInstances != null) {
                remoteInstances
            } else {
                _uiState.value.activeTaskInstances
            }
            val log = logRes.getOrNull() ?: cachedLog ?: "暂无运行日志输出"
            val parsedDuration = QinglongApiHelpers.parseDurationFromLog(log)
            val durationUpdates: Map<String, String> = if (parsedDuration != null) mapOf(taskId to parsedDuration) else emptyMap()
            val updatedInstances = if (parsedDuration != null) {
                instances.map { inst ->
                    if (inst.duration == "--" || inst.duration.isBlank()) inst.copy(duration = parsedDuration) else inst
                }
            } else instances

            _uiState.update {
                it.copy(
                    activeTaskInstances = updatedInstances,
                    activeLogContent = log,
                    taskLogCache = it.taskLogCache + (taskId to log),
                    taskDurationCache = it.taskDurationCache + durationUpdates
                )
            }
            onLoaded(updatedInstances, log)
        }
    }

    fun loadExecutionHistory(taskId: String? = null, onLoaded: (List<TaskInstanceRecord>) -> Unit) {
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val targetId = taskId.orEmpty()
            val instancesRes = adapter.getTaskInstances(targetId)
            val rawList = instancesRes.getOrNull()
            val list = rawList?.map { inst ->
                if (inst.duration == "--" || inst.duration.isBlank()) {
                    val fromCache = _uiState.value.taskDurationCache[inst.logPath]
                        ?: _uiState.value.taskDurationCache[inst.id]
                        ?: _uiState.value.taskDurationCache[inst.taskId]
                    val fromTask = if (inst.statusText != "运行中") {
                        _uiState.value.tasks.find { it.id == inst.taskId }?.lastRunningTime?.takeIf { it > 0 }?.let {
                            QinglongApiHelpers.formatSeconds(it)
                        }
                    } else null
                    val dur = fromCache ?: fromTask
                    if (dur != null) inst.copy(duration = dur) else inst
                } else inst
            }
            if (instancesRes.isSuccess && list != null) {
                if (targetId.isNullOrBlank()) {
                    _uiState.update { it.copy(activeTaskInstances = list) }
                } else {
                    val others = _uiState.value.activeTaskInstances.filter { it.taskId != targetId }
                    _uiState.update { it.copy(activeTaskInstances = others + list) }
                }
                onLoaded(list)
            } else {
                // 请求异常时保留已有历史记录，绝不冲刷成空列表导致消失
                val fallback = if (targetId.isNullOrBlank()) {
                    _uiState.value.activeTaskInstances
                } else {
                    _uiState.value.activeTaskInstances.filter { it.taskId == targetId }
                }
                onLoaded(fallback)
            }
        }
    }

    fun loadAllExecutionHistory(onLoaded: (List<TaskInstanceRecord>) -> Unit) {
        loadExecutionHistory(null, onLoaded)
    }

    fun deleteTaskInstance(instanceId: String, onDeleted: () -> Unit) {
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val res = adapter.deleteTaskInstance(instanceId)
            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(
                    activeTaskInstances = _uiState.value.activeTaskInstances.filter { it.id != instanceId },
                    toastMessage = "已删除"
                )
                onDeleted()
            } else {
                _uiState.value = _uiState.value.copy(toastMessage = res.exceptionOrNull()?.message ?: "删除失败")
            }
        }
    }

    fun batchDeleteTaskInstances(instanceIds: List<String>, onDeleted: () -> Unit) {
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val res = adapter.batchDeleteTaskInstances(instanceIds)
            if (res.isSuccess) {
                val remaining = _uiState.value.activeTaskInstances.filter { it.id !in instanceIds }
                _uiState.value = _uiState.value.copy(activeTaskInstances = remaining, toastMessage = "已删除 ${instanceIds.size} 条")
                onDeleted()
            } else {
                _uiState.value = _uiState.value.copy(toastMessage = res.exceptionOrNull()?.message ?: "批量删除失败")
            }
        }
    }

    // ==================== 2. 订阅管理 ====================
    fun createSubscription(sub: UnifiedSubscription) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).createSubscription(sub)
            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "订阅 [${sub.name}] 保存成功！")
            } else {
                val err = res.exceptionOrNull()?.message ?: "未知错误"
                _uiState.value = _uiState.value.copy(toastMessage = "订阅创建失败：$err")
            }
            // 白虎的"订阅"就是 type=repo 的任务，其任务列表接口不筛 type，
            // 因此订阅的增删会同时反映在订阅页和任务页，两边都要刷
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SUBS, RefreshScope.TASKS))
        }
    }

    fun updateSubscription(sub: UnifiedSubscription) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).updateSubscription(sub)
            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "仓库任务 [${sub.name}] 更新成功！")
            } else {
                val err = res.exceptionOrNull()?.message ?: "未知错误"
                _uiState.value = _uiState.value.copy(toastMessage = "仓库任务更新失败：$err")
            }
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SUBS, RefreshScope.TASKS))
        }
    }

    fun toggleSubscription(subId: String, enable: Boolean) {
        batchToggleSubscriptions(listOf(subId), enable)
    }

    fun batchToggleSubscriptions(subIds: List<String>, enable: Boolean) {
        if (subIds.isEmpty()) return
        val idSet = subIds.toSet()
        val prevList = _uiState.value.subscriptions
        val optimistic = prevList.map { sub ->
            if (sub.id in idSet) sub.copy(
                isDisabled = !enable,
                isRunning = if (enable) sub.isRunning else false,
                statusText = if (enable) "空闲" else "已禁用"
            ) else sub
        }
        _uiState.value = _uiState.value.copy(subscriptions = optimistic)
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val res = if (enable) adapter.enableSubscription(subIds) else adapter.disableSubscription(subIds)
            if (res.isSuccess) {
                val msg = if (subIds.size == 1) {
                    if (enable) "订阅已启用" else "订阅已禁用"
                } else {
                    if (enable) "已启用 ${subIds.size} 个订阅" else "已禁用 ${subIds.size} 个订阅"
                }
                _uiState.value = _uiState.value.copy(toastMessage = msg)
                refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SUBS, RefreshScope.TASKS))
            } else {
                val err = res.exceptionOrNull()?.message ?: "操作失败"
                _uiState.value = _uiState.value.copy(
                    subscriptions = prevList,
                    toastMessage = (if (enable) "启用失败：" else "禁用失败：") + err
                )
            }
        }
    }

    fun runSubscription(subId: String) {
        viewModelScope.launch {
            val list = _uiState.value.subscriptions.map { if (it.id == subId) it.copy(isRunning = true, statusText = "同步中") else it }
            _uiState.value = _uiState.value.copy(subscriptions = list, toastMessage = "开始同步仓库...")
            repository.getAdapter(getActivePanel()).runSubscription(listOf(subId))
        }
    }

    fun stopSubscription(subId: String) {
        viewModelScope.launch {
            val list = _uiState.value.subscriptions.map { if (it.id == subId) it.copy(isRunning = false, statusText = "已停止") else it }
            _uiState.value = _uiState.value.copy(subscriptions = list, toastMessage = "已停止同步")
            repository.getAdapter(getActivePanel()).stopSubscription(listOf(subId))
        }
    }

    fun deleteSubscription(subId: String) {
        viewModelScope.launch {
            repository.getAdapter(getActivePanel()).deleteSubscription(listOf(subId))
            val list = _uiState.value.subscriptions.filterNot { it.id == subId }
            _uiState.value = _uiState.value.copy(subscriptions = list, toastMessage = "订阅已删除")
        }
    }

    fun getSubscriptionLog(subId: String, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).getSubscriptionLog(subId)
            onResult(res.getOrNull() ?: "暂无同步日志")
        }
    }

    fun batchDeleteSubscriptions(subIds: List<String>) {
        viewModelScope.launch {
            repository.getAdapter(getActivePanel()).deleteSubscription(subIds)
            val list = _uiState.value.subscriptions.filterNot { it.id in subIds }
            _uiState.value = _uiState.value.copy(subscriptions = list, toastMessage = "已删除选中的同步任务")
        }
    }

    fun toggleSubSelection(subId: String) {
        val list = _uiState.value.subscriptions.map {
            if (it.id == subId) it.copy(selected = !it.selected) else it
        }
        _uiState.value = _uiState.value.copy(subscriptions = list)
    }

    fun selectAllSubs(select: Boolean) {
        val list = _uiState.value.subscriptions.map { it.copy(selected = select) }
        _uiState.value = _uiState.value.copy(subscriptions = list)
    }

    // ==================== 3. 配置文件 ====================
    fun readConfigFile(path: String, onLoaded: (String) -> Unit = {}) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).readConfig(path)
            val content = res.getOrNull() ?: ""
            _uiState.value = _uiState.value.copy(selectedConfigFile = path, configContent = content)
            onLoaded(content)
        }
    }

    fun saveConfigFile(path: String, content: String) {
        if (_uiState.value.isSavingConfig) return
        _uiState.value = _uiState.value.copy(isSavingConfig = true)
        viewModelScope.launch {
            try {
                val res = repository.getAdapter(getActivePanel()).saveConfig(path, content)
                if (res.isSuccess) {
                    _uiState.value = _uiState.value.copy(
                        configContent = content,
                        toastMessage = "配置文件 [$path] 保存成功！"
                    )
                } else {
                    val err = res.exceptionOrNull()?.message ?: "未知错误"
                    // 失败时保留本地内容，但提示必须明确，不能伪装成“已保存”
                    _uiState.value = _uiState.value.copy(
                        configContent = content,
                        toastMessage = "配置保存失败: $err"
                    )
                }
                persistCurrentStateToDiskCache()
            } finally {
                _uiState.value = _uiState.value.copy(isSavingConfig = false)
            }
        }
    }

    fun toggleScriptFolderExpanded(path: String) {
        val current = _uiState.value.expandedScriptFolders
        if (current.contains(path)) {
            _uiState.value = _uiState.value.copy(expandedScriptFolders = current - path)
            return
        }
        _uiState.value = _uiState.value.copy(expandedScriptFolders = current + path)

        // 目录懒加载：白虎文件树目录只带 hasChildren 标记不下发 children，
        // 展开时若子节点为空且未在加载中，按需补拉并注入本地树（青龙深层目录同样受益）
        val node = findScriptNode(_uiState.value.scriptTree, path)
        if (node?.isDir == true && node.children.isNullOrEmpty() &&
            path !in _uiState.value.loadingScriptDirs
        ) {
            loadScriptDirectory(path)
        }
    }

    private fun findScriptNode(nodes: List<ScriptNode>, path: String): ScriptNode? {
        for (n in nodes) {
            if (n.path == path) return n
            n.children?.let { findScriptNode(it, path)?.let { hit -> return hit } }
        }
        return null
    }

    private fun loadScriptDirectory(path: String) {
        viewModelScope.launch {
            val panel = getActivePanel()
            _uiState.update { it.copy(loadingScriptDirs = it.loadingScriptDirs + path) }
            var res = repository.getAdapter(panel).listDirectory(path)
            // 鉴权自愈：白虎 Cookie 失效时懒加载请求会 401（与刷新流程同款自愈，否则展开目录静默失败）
            if (res.isFailure && isAuthException(res.exceptionOrNull())) {
                repository.invalidateAdapter(panel.id)
                val reauth = runSafely { repository.testAuthenticate(panel) }
                if (reauth.isSuccess) {
                    res = repository.getAdapter(panel).listDirectory(path)
                }
            }
            _uiState.update { it.copy(loadingScriptDirs = it.loadingScriptDirs - path) }
            res.onSuccess { children ->
                if (children.isEmpty()) return@onSuccess
                _uiState.update { st ->
                    st.copy(scriptTree = injectScriptChildren(st.scriptTree, path, children))
                }
            }
        }
    }

    /** 把拉到的子项注入树中对应目录节点（递归替换） */
    private fun injectScriptChildren(
        nodes: List<ScriptNode>,
        path: String,
        children: List<ScriptNode>
    ): List<ScriptNode> = nodes.map { n ->
        when {
            n.path == path -> n.copy(children = children)
            n.children != null -> n.copy(children = injectScriptChildren(n.children, path, children))
            else -> n
        }
    }

    fun setScriptFoldersExpanded(paths: Set<String>) {
        _uiState.value = _uiState.value.copy(expandedScriptFolders = _uiState.value.expandedScriptFolders + paths)
    }

    // ==================== 4. 环境变量 ====================
    fun toggleEnv(envId: String, enable: Boolean) {
        viewModelScope.launch {
            val panel = getActivePanel()
            val previous = _uiState.value.envs.firstOrNull { it.id == envId } ?: return@launch

            // 立即反馈，保证开关不卡顿
            _uiState.value = _uiState.value.copy(
                envs = _uiState.value.envs.map {
                    if (it.id == envId) it.copy(enabled = enable) else it
                }
            )

            val res = repository.getAdapter(panel).toggleEnv(envId, enable)
            if (getActivePanel().id != panel.id) return@launch

            if (res.isSuccess) {
                persistCurrentStateToDiskCache()
            } else {
                // 只回滚 enabled，保留 isPinned/selected 等字段
                _uiState.value = _uiState.value.copy(
                    envs = _uiState.value.envs.map {
                        if (it.id == envId) it.copy(enabled = previous.enabled) else it
                    },
                    toastMessage = "切换变量状态失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    fun saveEnv(env: UnifiedEnv, onResult: ((Boolean, String?) -> Unit)? = null) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).saveEnv(env)
            if (res.isSuccess) {
                onResult?.invoke(true, null)
            } else {
                val err = res.exceptionOrNull()?.message ?: "保存失败，请检查服务响应"
                _uiState.value = _uiState.value.copy(toastMessage = "保存变量失败: $err")
                onResult?.invoke(false, err)
            }
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.ENVS))
        }
    }

    fun createScriptAndTask(
        fileName: String,
        content: String,
        taskName: String,
        command: String,
        schedule: String,
        onComplete: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val scriptRes = adapter.createScript(fileName, content)
            if (!scriptRes.isSuccess) {
                val err = scriptRes.exceptionOrNull()?.message ?: "保存脚本失败"
                _uiState.value = _uiState.value.copy(toastMessage = "保存脚本失败: $err")
                onComplete(false, err)
                return@launch
            }
            val taskRes = adapter.createTask(taskName, command, schedule)
            if (taskRes.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "脚本与任务 [$taskName] 已创建")
                onComplete(true, "脚本与任务创建成功")
            } else {
                val err = taskRes.exceptionOrNull()?.message ?: "创建定时任务失败"
                _uiState.value = _uiState.value.copy(toastMessage = "脚本已保存，任务创建失败: $err")
                onComplete(false, "脚本已保存，任务创建失败: $err")
            }
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SCRIPTS, RefreshScope.TASKS))
        }
    }

    fun addEnvs(newEnvs: List<UnifiedEnv>) {
        viewModelScope.launch {
            // 批量导入必须检查真实结果：之前逐条 saveEnv 且忽略返回值，
            // 变量名不合法被面板拒绝时也会提示"成功导入"
            val res = repository.getAdapter(getActivePanel()).importEnvs(newEnvs)
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) {
                    "成功导入 ${res.getOrNull()} 条环境变量"
                } else {
                    "导入失败: ${res.exceptionOrNull()?.message}"
                }
            )
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.ENVS))
        }
    }

    fun deleteEnv(envId: String) {
        viewModelScope.launch {
            val panel = getActivePanel()
            val before = _uiState.value.envs
            val index = before.indexOfFirst { it.id == envId }
            if (index < 0) return@launch

            _uiState.value = _uiState.value.copy(
                envs = before.filterNot { it.id == envId },
                toastMessage = "正在删除..."
            )

            val res = repository.getAdapter(panel).deleteEnv(listOf(envId))
            if (getActivePanel().id != panel.id) return@launch

            if (res.isSuccess) {
                persistCurrentStateToDiskCache()
                _uiState.value = _uiState.value.copy(toastMessage = "环境变量已删除")
            } else {
                // 按原索引插回，避免整表还原覆盖期间产生的新数据
                val current = _uiState.value.envs
                val restored = if (current.any { it.id == envId }) current else
                    current.toMutableList().apply { add(index.coerceIn(0, size), before[index]) }
                _uiState.value = _uiState.value.copy(
                    envs = restored,
                    toastMessage = "删除失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    /** 拖拽排序后同步到服务端（仅青龙支持） */
    fun moveEnvToServer(envId: String, fromIndex: Int, toIndex: Int) {
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            adapter.moveEnv(envId, fromIndex, toIndex)
                // 成功静默：本地列表已经排好了，成功再弹 toast 只会打扰；失败才提示
                .onFailure { e ->
                    val msg = e.message ?: ""
                    val friendlyMsg = if (msg.contains("不支持移动") || msg.contains("不支持")) {
                        "当前面板不支持拖拽排序环境变量，仅支持列表视图顺序"
                    } else {
                        "排序同步失败: $msg"
                    }
                    _uiState.value = _uiState.value.copy(toastMessage = friendlyMsg)
                }
        }
    }

    fun setEnvBatchMode(enabled: Boolean) {
        val list = _uiState.value.envs.map { it.copy(selected = false) }
        _uiState.value = _uiState.value.copy(isEnvBatchMode = enabled, envs = list)
    }

    fun toggleEnvSelection(envId: String) {
        val list = _uiState.value.envs.map { if (it.id == envId) it.copy(selected = !it.selected) else it }
        _uiState.value = _uiState.value.copy(envs = list)
    }

    fun selectAllEnvs(select: Boolean) {
        val list = _uiState.value.envs.map { it.copy(selected = select) }
        _uiState.value = _uiState.value.copy(envs = list)
    }

    fun batchToggleEnvs(envIds: List<String>, enable: Boolean) {
        viewModelScope.launch {
            val panel = getActivePanel()
            val previous = _uiState.value.envs.filter { it.id in envIds }.associate { it.id to it.enabled }

            _uiState.value = _uiState.value.copy(
                envs = _uiState.value.envs.map { if (it.id in envIds) it.copy(enabled = enable) else it },
                toastMessage = "正在批量${if (enable) "启用" else "禁用"} ${envIds.size} 个变量..."
            )

            val adapter = repository.getAdapter(panel)
            val res = if (enable) adapter.batchEnableEnvs(envIds) else adapter.batchDisableEnvs(envIds)
            if (getActivePanel().id != panel.id) return@launch

            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(
                    toastMessage = "已批量${if (enable) "启用" else "禁用"} ${envIds.size} 个变量"
                )
                persistCurrentStateToDiskCache()
                refreshPanelRemoteData(panel, scopes = setOf(RefreshScope.ENVS))
            } else {
                _uiState.value = _uiState.value.copy(
                    envs = _uiState.value.envs.map {
                        if (it.id in envIds) it.copy(enabled = previous[it.id] ?: it.enabled) else it
                    },
                    toastMessage = "批量操作失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    fun pinEnv(envId: String, pin: Boolean) {
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val res = if (pin) adapter.pinEnv(listOf(envId)) else adapter.unpinEnv(listOf(envId))
            if (res.isSuccess) {
                val list = _uiState.value.envs.map {
                    if (it.id == envId) it.copy(isPinned = pin) else it
                }
                _uiState.value = _uiState.value.copy(envs = list, toastMessage = if (pin) "已置顶变量" else "已取消置顶")
                refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.ENVS))
            } else {
                _uiState.value = _uiState.value.copy(toastMessage = res.exceptionOrNull()?.message ?: "操作失败")
            }
        }
    }

    fun loadExportEnvsJson(envIds: List<String>, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).exportEnvsJson(envIds)
            onResult(res.getOrNull())
        }
    }

    fun batchDeleteEnvs(envIds: List<String>) {
        viewModelScope.launch {
            val panel = getActivePanel()
            val before = _uiState.value.envs
            val removed = before.filter { it.id in envIds }
            if (removed.isEmpty()) return@launch

            _uiState.value = _uiState.value.copy(
                envs = before.filterNot { it.id in envIds },
                toastMessage = "正在删除 ${removed.size} 个变量..."
            )

            val res = repository.getAdapter(panel).deleteEnv(envIds)
            if (getActivePanel().id != panel.id) return@launch

            if (res.isSuccess) {
                persistCurrentStateToDiskCache()
                _uiState.value = _uiState.value.copy(toastMessage = "已删除 ${removed.size} 个变量")
            } else {
                // 按原始顺序把缺少的项插回，避免覆盖期间的新数据
                val current = _uiState.value.envs
                val currentIds = current.map { it.id }.toSet()
                val restored = current.toMutableList()
                removed.forEach { item ->
                    if (item.id !in currentIds) {
                        restored.add(before.indexOf(item).coerceIn(0, restored.size), item)
                    }
                }
                _uiState.value = _uiState.value.copy(
                    envs = restored,
                    toastMessage = "删除失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    // ==================== 5. 依赖管理 ====================
    fun setDepBatchMode(enabled: Boolean) {
        val list = _uiState.value.deps.map { it.copy(selected = false) }
        _uiState.value = _uiState.value.copy(isDepBatchMode = enabled, deps = list)
    }

    fun toggleDepSelection(depId: String) {
        val list = _uiState.value.deps.map { if (it.id == depId) it.copy(selected = !it.selected) else it }
        _uiState.value = _uiState.value.copy(deps = list)
    }

    fun selectAllDeps(select: Boolean) {
        val list = _uiState.value.deps.map { it.copy(selected = select) }
        _uiState.value = _uiState.value.copy(deps = list)
    }

    fun batchDeleteDeps(depIds: List<String>) {
        viewModelScope.launch {
            val panel = getActivePanel()
            val before = _uiState.value.deps
            val removed = before.filter { it.id in depIds }
            if (removed.isEmpty()) return@launch

            _uiState.value = _uiState.value.copy(
                deps = before.filterNot { it.id in depIds },
                toastMessage = "正在删除 ${removed.size} 个依赖..."
            )

            val res = repository.getAdapter(panel).batchDeleteDeps(depIds)
            if (getActivePanel().id != panel.id) return@launch

            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "已删除 ${removed.size} 个依赖")
                refreshPanelRemoteData(panel, scopes = setOf(RefreshScope.DEPS))
            } else {
                // 按原始顺序把缺少的项插回，避免覆盖期间的新数据
                val current = _uiState.value.deps
                val currentIds = current.map { it.id }.toSet()
                val restored = current.toMutableList()
                removed.forEach { item ->
                    if (item.id !in currentIds) {
                        restored.add(before.indexOf(item).coerceIn(0, restored.size), item)
                    }
                }
                _uiState.value = _uiState.value.copy(
                    deps = restored,
                    toastMessage = "删除失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    fun installDep(name: String, version: String, type: String, remark: String) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).installDep(name, version, type, remark)
            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "依赖 [$name] 已下发安装")
            } else {
                _uiState.value = _uiState.value.copy(toastMessage = "安装失败: ${res.exceptionOrNull()?.message}")
            }
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.DEPS))
        }
    }

    fun deleteDep(depId: String, type: String, depName: String = "") {
        viewModelScope.launch {
            val panel = getActivePanel()
            val before = _uiState.value.deps
            val target = before.firstOrNull { it.id == depId } ?: return@launch
            val index = before.indexOf(target)
            val displayName = depName.ifBlank { target.name }

            _uiState.value = _uiState.value.copy(
                deps = before.filterNot { it.id == depId },
                toastMessage = "正在删除依赖 [$displayName]..."
            )

            val res = repository.getAdapter(panel).deleteDep(depId, type)
            if (getActivePanel().id != panel.id) return@launch

            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "依赖 [$displayName] 已删除")
                refreshPanelRemoteData(panel, scopes = setOf(RefreshScope.DEPS))
            } else {
                val current = _uiState.value.deps
                val restored = if (current.any { it.id == depId }) current else
                    current.toMutableList().apply { add(index.coerceIn(0, size), before[index]) }
                _uiState.value = _uiState.value.copy(
                    deps = restored,
                    toastMessage = "删除依赖失败: ${res.exceptionOrNull()?.message ?: "未知错误"}"
                )
            }
        }
    }

    fun forceDeleteDeps(depIds: List<String>) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).forceDeleteDeps(depIds)
            val updated = _uiState.value.deps.filterNot { depIds.contains(it.id) }
            _uiState.value = _uiState.value.copy(deps = updated)
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.DEPS))
        }
    }

    fun toggleDevMode(enabled: Boolean) {
        // 状态没有变化时不重复提示（本地模式每次进控制台都弹"已开启"的根因）
        if (_uiState.value.isDevMode == enabled) return
        prefs.edit { putBoolean("is_dev_mode", enabled) }
        com.panel.app.data.logger.AppLogger.isDevModeEnabled = enabled
        _uiState.value = _uiState.value.copy(isDevMode = enabled, toastMessage = if (enabled) "开发者模式已开启" else "开发者模式已关闭")
    }

    /** 进入调试控制台前静默确保记录已开启，不弹重复提示 */
    fun ensureDevModeEnabled() {
        if (_uiState.value.isDevMode) return
        prefs.edit { putBoolean("is_dev_mode", true) }
        com.panel.app.data.logger.AppLogger.isDevModeEnabled = true
        _uiState.value = _uiState.value.copy(isDevMode = true)
    }

    fun updateRunningCardAnim(config: RunningCardAnimConfig) {
        val clamped = config.copy(intensity = config.intensity.coerceIn(0.35f, 1.0f))
        prefs.edit {
            putBoolean("running_anim_enabled", clamped.enabled)
            putString("running_anim_style", clamped.style.name)
            putString("running_anim_speed", clamped.speed.name)
            putFloat("running_anim_intensity", clamped.intensity)
        }
        _uiState.value = _uiState.value.copy(runningCardAnim = clamped)
    }

    fun loadLoginLogs(onLoaded: (List<Map<String, Any>>) -> Unit) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).getLoginLogs()
            onLoaded(res.getOrNull() ?: emptyList())
        }
    }

    /** 无论成败都回调：失败时 elem 为 null 且携带错误原因，避免调用方永久停留在加载态 */
    fun loadServerLogsTree(onResult: (com.google.gson.JsonElement?, String?) -> Unit) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).getLogsTree()
            onResult(res.getOrNull(), res.exceptionOrNull()?.message)
        }
    }

    fun loadServerLogDetail(
        path: String,
        file: String,
        fallbackTaskId: String? = null,
        onLoaded: (String) -> Unit
    ) {
        val cacheKey = if (file.isNotBlank()) "$path/$file" else path
        val cached = _uiState.value.taskLogCache[cacheKey] ?: _uiState.value.taskLogCache[file]
        if (!cached.isNullOrBlank()) {
            onLoaded(cached)
        }
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            var log = adapter.getLogDetail(path, file).getOrNull()
            if ((log.isNullOrBlank() || log == "暂无日志内容" || log == "暂无运行日志输出") && !fallbackTaskId.isNullOrBlank()) {
                val fallbackLog = adapter.getTaskLog(fallbackTaskId).getOrNull()
                if (!fallbackLog.isNullOrBlank() && fallbackLog != "暂无运行日志输出") {
                    log = fallbackLog
                }
            }
            val finalLog = if (!log.isNullOrBlank()) log else "暂无日志内容"
            val parsedDuration = QinglongApiHelpers.parseDurationFromLog(finalLog)
            val durationUpdates: Map<String, String> = if (parsedDuration != null) {
                buildMap<String, String> {
                    put(cacheKey, parsedDuration)
                    if (file.isNotBlank()) put(file, parsedDuration)
                    if (!fallbackTaskId.isNullOrBlank()) put(fallbackTaskId, parsedDuration)
                }
            } else emptyMap()

            // 同步更新 activeTaskInstances 中匹配的实例的 duration
            val updatedInstances = if (parsedDuration != null) {
                _uiState.value.activeTaskInstances.map { inst ->
                    val match = inst.id == file || inst.id == cacheKey ||
                            (inst.logPath != null && (inst.logPath == file || inst.logPath == cacheKey || inst.logPath.endsWith("/$file"))) ||
                            (!fallbackTaskId.isNullOrBlank() && inst.taskId == fallbackTaskId && (inst.duration == "--" || inst.duration.isBlank()))
                    if (match && (inst.duration == "--" || inst.duration.isBlank())) {
                        inst.copy(duration = parsedDuration)
                    } else inst
                }
            } else _uiState.value.activeTaskInstances

            _uiState.update {
                it.copy(
                    taskLogCache = it.taskLogCache + (cacheKey to finalLog) + (file to finalLog),
                    taskDurationCache = it.taskDurationCache + durationUpdates,
                    activeLogContent = finalLog,
                    activeTaskInstances = updatedInstances
                )
            }
            onLoaded(finalLog)
        }
    }

    // ==================== 备份 / 恢复 ====================

    /**
     * 收集勾选的分类，序列化为统一 JSON 备份文件内容。
     * 单个分类拉取失败只让该分类为空，不中断整个备份。
     */
    fun buildBackup(
        includeTasks: Boolean,
        includeEnvs: Boolean,
        includeScripts: Boolean,
        includeConfigs: Boolean,
        includePanels: Boolean = false,
        includeEnvSegRules: Boolean = false,
        includeLocalFiles: Boolean = false,
        includeLocalTasks: Boolean = false,
        includeLocalEnvs: Boolean = false,
        includeLocalRunLogs: Boolean = false,
        onResult: (String?) -> Unit
    ) {
        com.panel.app.data.logger.AppLogger.beginTrace("导出备份")
        viewModelScope.launch {
            val panel = getActivePanel()
            val adapter = repository.getAdapter(panel)

            val tasks = if (includeTasks) {
                adapter.getTasks().getOrNull().orEmpty().map {
                    BackupTask(
                        name = it.name,
                        command = it.command,
                        schedule = it.schedule,
                        labels = it.labels,
                        isDisabled = it.isDisabled,
                        isPinned = it.isPinned
                    )
                }
            } else emptyList()

            val envs = if (includeEnvs) {
                adapter.getEnvs().getOrNull().orEmpty().map {
                    BackupEnv(it.name, it.value, it.remarks, it.enabled)
                }
            } else emptyList()

            val scripts = if (includeScripts) {
                val tree = adapter.getScriptTree().getOrNull() ?: emptyList()
                tree.extractScriptFiles().mapNotNull { path ->
                    adapter.readScript(path).getOrNull()?.let { BackupScript(path, it) }
                }
            } else emptyList()

            val configs = if (includeConfigs) {
                adapter.getConfigFiles().getOrNull().orEmpty().mapNotNull { path ->
                    adapter.readConfig(path).getOrNull()?.let { BackupConfigFile(path, it) }
                }
            } else emptyList()

            // 新本地模式：工作区文件 / 任务 / 变量（文件读取下沉 IO）
            val localFiles = if (includeLocalFiles) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    localScriptFeature.exportLocalFilesForBackup().orEmpty()
                }
            } else emptyList()
            val localTasks = if (includeLocalTasks) {
                localScriptFeature.exportLocalTasksForBackup().orEmpty()
            } else emptyList()
            val localEnvs = if (includeLocalEnvs) {
                localScriptFeature.exportLocalEnvsForBackup().orEmpty()
            } else emptyList()
            // 运行日志默认不备份，仅在勾选时导出（文件可能较大，读取下沉 IO）
            val localRunLogs = if (includeLocalRunLogs) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    localScriptFeature.exportLocalRunLogsForBackup().orEmpty()
                }
            } else emptyList()

            // 面板实例：含登录凭据，换机迁移免重录
            val panels = if (includePanels) {
                _uiState.value.panels.map {
                    BackupPanelInstance(
                        name = it.name,
                        type = it.type.name,
                        baseUrl = it.baseUrl,
                        username = it.username,
                        password = it.password,
                        token = it.token
                    )
                }
            } else emptyList()

            // 环境变量分段规则：本机 SP 直读（含新 rules_v2/bindings_v2 与旧 seg_* 条目）
            // 追加自定义符号库 sym_acct/sym_field 与自定义模板 tpl_custom（恢复侧不按 key 过滤，整表写回，两侧一致）
            val envSegRules = if (includeEnvSegRules) envSegPrefs().all
                .filterKeys {
                    it.startsWith(segRuleKeyPrefix) ||
                        it == SegRuleStore.KEY_RULES ||
                        it == SegRuleStore.KEY_BINDINGS ||
                        it == SegRuleStore.KEY_SYM_ACCT ||
                        it == SegRuleStore.KEY_SYM_FIELD ||
                        it == SegRuleStore.KEY_TPL_CUSTOM
                }
                .mapValues { it.value?.toString().orEmpty() }
            else emptyMap()

            onResult(
                buildBackupJson(
                    sourcePanelType = panel.type.name,
                    sourcePanelName = panel.name,
                    tasks = tasks,
                    envs = envs,
                    scripts = scripts,
                    configFiles = configs,
                    panels = panels,
                    envSegRules = envSegRules,
                    localFiles = localFiles,
                    localTasks = localTasks,
                    localEnvs = localEnvs,
                    localRunLogs = localRunLogs
                )
            )
        }
    }

    /** 新本地模式：工作区文件数 / 任务数 / 变量数；standard 返回 null */
    fun localBackupCounts(): Triple<Int, Int, Int>? = localScriptFeature.localBackupCounts()

    /** 本地运行日志文件数（备份页展示）；standard 返回 null */
    fun localRunLogBackupCount(): Int? = localScriptFeature.localRunLogCount()

    /** 旧版分段配置 key 前缀（v2 规则表为 rules_v2/bindings_v2；旧条目由 SegRuleStore 读取时迁移） */
    private val segRuleKeyPrefix = "seg_"

    /** 环境变量分段规则存储（与 SegRuleStore 同一个 SP；恢复旧备份写回 seg_* 后读取时仍会触发迁移） */
    private fun envSegPrefs(): SharedPreferences =
        context.getSharedPreferences("env_seg_prefs", Context.MODE_PRIVATE)

    /** 环境变量分段规则条目数（备份页展示）：rules_v2 规则条数 + 尚未迁移的旧 seg_* 条数 */
    fun envSegBackupCount(): Int = SegRuleStore.ruleCount(context)

    /** 解析备份 JSON 并返回预览数据（不执行恢复） */
    fun previewRestore(json: String): PreviewRestoreData? {
        return parseBackupJson(json)?.let { backup ->
            PreviewRestoreData(
                sourcePanelType = backup.sourcePanelType,
                sourcePanelName = backup.sourcePanelName,
                tasks = backup.tasks,
                envs = backup.envs,
                scripts = backup.scripts,
                configFiles = backup.configFiles,
                panels = backup.panels,
                envSegRules = backup.envSegRules,
                localFiles = backup.localFiles,
                localTasks = backup.localTasks,
                localEnvs = backup.localEnvs,
                localRunLogs = backup.localRunLogs
            )
        }
    }

    /** 从备份数据选择性恢复，返回逐类报告 */
    fun restorePreview(
        data: PreviewRestoreData,
        selectedTasks: List<BackupTask> = data.tasks,
        selectedEnvs: List<BackupEnv> = data.envs,
        selectedScripts: List<BackupScript> = data.scripts,
        selectedConfigs: List<BackupConfigFile> = data.configFiles,
        selectedPanels: List<BackupPanelInstance> = data.panels,
        selectedEnvSegRules: Map<String, String> = data.envSegRules,
        selectedLocalFiles: List<BackupLocalFile> = data.localFiles,
        selectedLocalTasks: List<BackupLocalTask> = data.localTasks,
        selectedLocalEnvs: List<BackupLocalEnv> = data.localEnvs,
        selectedLocalRunLogs: List<BackupLocalRunLog> = data.localRunLogs,
        localRestoreMode: LocalRestoreMode = LocalRestoreMode.SKIP,
        onResult: (List<RestoreReport>, String?) -> Unit
    ) {
        com.panel.app.data.logger.AppLogger.beginTrace("恢复备份")
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val sourceType = data.sourcePanelType?.let { raw ->
                runCatching {
                    when (raw.uppercase()) {
                        "QINGLONG" -> PanelType.QINGLONG_V15 // 兼容旧备份
                        "BAIHU" -> PanelType.BAIHU
                        else -> PanelType.valueOf(raw)
                    }
                }.getOrNull()
            } ?: getActivePanel().type

            val reports = mutableListOf<RestoreReport>()
            if (selectedTasks.isNotEmpty()) {
                adapter.restoreTasks(selectedTasks).getOrNull()?.let { reports.add(it) }
            }
            if (selectedEnvs.isNotEmpty()) {
                adapter.restoreEnvs(selectedEnvs).getOrNull()?.let { reports.add(it) }
            }
            // 环境变量分段规则：合并写回本机 SP（同 key 覆盖，不删除备份外的现有条目）
            if (selectedEnvSegRules.isNotEmpty()) {
                val editor = envSegPrefs().edit()
                var segOk = 0
                val segErrors = mutableListOf<String>()
                selectedEnvSegRules.forEach { (key, value) ->
                    runCatching { editor.putString(key, value) }
                        .onSuccess { segOk++ }
                        .onFailure { segErrors.add("${key.removePrefix(segRuleKeyPrefix)}: ${it.message}") }
                }
                runCatching { editor.apply() }
                    .onFailure { segErrors.add("写入失败: ${it.message}") }
                reports.add(
                    RestoreReport("环境变量分段规则", selectedEnvSegRules.size, segOk, 0, segErrors)
                )
            }
            if (selectedScripts.isNotEmpty()) {
                adapter.restoreScripts(selectedScripts).getOrNull()?.let { reports.add(it) }
            }
            if (selectedConfigs.isNotEmpty()) {
                adapter.restoreConfigFiles(selectedConfigs, sourceType).getOrNull()?.let { reports.add(it) }
            }
            // 新本地模式：工作区 / 任务 / 变量（文件写入下沉 IO）
            if (selectedLocalFiles.isNotEmpty()) {
                if (localScriptFeature.enabled) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        localScriptFeature.restoreLocalFilesFromBackup(selectedLocalFiles, localRestoreMode)
                    }?.let { reports.add(it) }
                } else {
                    reports.add(RestoreReport("本地工作区", selectedLocalFiles.size, 0, selectedLocalFiles.size, emptyList()))
                }
            }
            if (selectedLocalTasks.isNotEmpty()) {
                if (localScriptFeature.enabled) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        localScriptFeature.restoreLocalTasksFromBackup(selectedLocalTasks, localRestoreMode)
                    }?.let { reports.add(it) }
                } else {
                    reports.add(RestoreReport("本地任务", selectedLocalTasks.size, 0, selectedLocalTasks.size, emptyList()))
                }
            }
            if (selectedLocalEnvs.isNotEmpty()) {
                if (localScriptFeature.enabled) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        localScriptFeature.restoreLocalEnvsFromBackup(selectedLocalEnvs, localRestoreMode)
                    }?.let { reports.add(it) }
                } else {
                    reports.add(RestoreReport("本地变量", selectedLocalEnvs.size, 0, selectedLocalEnvs.size, emptyList()))
                }
            }
            // 运行日志：同 runId 已存在则跳过，不覆盖现有历史
            if (selectedLocalRunLogs.isNotEmpty()) {
                if (localScriptFeature.enabled) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        localScriptFeature.restoreLocalRunLogsFromBackup(selectedLocalRunLogs)
                    }?.let { reports.add(it) }
                } else {
                    reports.add(RestoreReport("本地运行日志", selectedLocalRunLogs.size, 0, selectedLocalRunLogs.size, emptyList()))
                }
            }
            // 面板实例恢复：同类型同地址的已存在实例跳过，其余以新 id 插入
            if (selectedPanels.isNotEmpty()) {
                val existing = _uiState.value.panels
                var added = 0
                val skippedPanels = mutableListOf<String>()
                selectedPanels.forEach { bp ->
                    val type = when (bp.type.uppercase()) {
                        "QINGLONG" -> PanelType.QINGLONG_V15 // 兼容旧备份的类型写法
                        else -> runCatching { PanelType.valueOf(bp.type) }.getOrNull()
                    }
                    if (type == null || bp.baseUrl.isBlank()) {
                        skippedPanels.add(bp.baseUrl.ifBlank { bp.name })
                        return@forEach
                    }
                    val duplicated = existing.any {
                        it.type == type && PanelUrl.sanitize(it.baseUrl) == PanelUrl.sanitize(bp.baseUrl)
                    }
                    if (duplicated) {
                        skippedPanels.add(bp.baseUrl)
                        return@forEach
                    }
                    repository.savePanel(
                        PanelInstance(
                            id = UUID.randomUUID().toString(),
                            name = bp.name.ifBlank { bp.baseUrl },
                            type = type,
                            baseUrl = bp.baseUrl,
                            username = bp.username,
                            password = bp.password,
                            token = bp.token
                        )
                    )
                    added++
                }
                reports.add(
                    RestoreReport("面板实例", selectedPanels.size, added, skippedPanels.size, emptyList())
                )
            }
            if (reports.isEmpty()) {
                onResult(emptyList(), "没有选中的内容")
                return@launch
            }
            refreshPanelRemoteData(getActivePanel())
            onResult(reports, null)
        }
    }

    // ==================== 运行中任务 ====================

    /**
     * 拉取真实运行中的任务。
     * 与"停止任务"配套：先拿到实例再停止，避免拿任务 ID 直接停止在白虎侧失败。
     */
    fun loadRunningTasks(onResult: (List<RunningTaskInfo>, String?) -> Unit) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).getRunningTasks()
            onResult(res.getOrNull() ?: emptyList(), res.exceptionOrNull()?.message)
        }
    }

    fun getCachedDashboard(): PanelDashboard? {
        return repository.getCachedDashboard(getActivePanel().id)
    }

    /**
     * 仪表盘聚合数据，带本地持久化秒开与异步刷新。
     *
     * @param force true 忽略 TTL 强制走网络（用户主动下拉/点刷新按钮时使用）；
     *              false 时 TTL 内直接复用缓存。青龙一次会并发 6~8 个接口，
     *              自动触发场景（如切到设置 Tab）没必要每次都重打服务端。
     */
    fun loadDashboard(force: Boolean = false, onResult: (Result<PanelDashboard>) -> Unit) {
        val panel = getActivePanel()
        val cached = repository.getCachedDashboard(panel.id)
        val withinTtl = System.currentTimeMillis() - (dashboardFetchedAt[panel.id] ?: 0L) < dashboardTtlMs
        if (!force && cached != null && withinTtl) {
            onResult(Result.success(cached))
            return
        }
        if (cached != null) {
            onResult(Result.success(cached))
        }

        viewModelScope.launch {
            val res = repository.getAdapter(panel).getDashboard()
            res.onSuccess { dashboard ->
                repository.saveCachedDashboard(panel.id, dashboard)
                dashboardFetchedAt[panel.id] = System.currentTimeMillis()
            }
            onResult(res)
        }
    }

    /** 退出当前面板登录：吊销面板侧会话并清空本地 token */
    fun logoutCurrentPanel(onResult: (Boolean, String) -> Unit) {
        val panel = getActivePanel()
        viewModelScope.launch {
            val res = repository.getAdapter(panel).logout()
            // 无论面板侧是否成功，本地 token 都要清掉，否则会残留一个已失效的凭据
            repository.savePanel(panel.copy(token = ""))
            _uiState.value = _uiState.value.copy(panels = repository.panelsFlow.first())
            if (res.isSuccess) {
                onResult(true, "已退出 [${panel.name}] 登录")
            } else {
                onResult(false, res.exceptionOrNull()?.message ?: "退出失败")
            }
        }
    }

    fun stopRunningTask(task: RunningTaskInfo) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(toastMessage = "正在停止 [${task.name}]...")
            val res = repository.getAdapter(getActivePanel())
                .stopRunningTask(task.taskId, task.instanceId)
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) {
                    "[${task.name}] 已停止"
                } else {
                    "停止失败: ${res.exceptionOrNull()?.message}"
                }
            )
        }
    }

    // ==================== 面板系统设置（目前仅青龙提供） ====================

    /** 非青龙面板返回 null，UI 据此隐藏设置卡片 */
    fun loadQinglongSystemSettings(onResult: (Map<String, String>?) -> Unit) {
        viewModelScope.launch {
            val res = when (val adapter = repository.getAdapter(getActivePanel())) {
                is QinglongV15Adapter -> adapter.fetchSystemSettings().getOrNull()
                is QinglongV10Adapter -> adapter.fetchSystemSettings().getOrNull()
                else -> null
            }
            onResult(res)
        }
    }

    fun saveLogRemoveFrequency(days: Int?) {
        viewModelScope.launch {
            val res = when (val adapter = repository.getAdapter(getActivePanel())) {
                is QinglongV15Adapter -> adapter.saveLogRemoveFrequency(days)
                is QinglongV10Adapter -> adapter.saveLogRemoveFrequency(days)
                else -> return@launch
            }
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) "日志保留天数已保存" else "保存失败: ${res.exceptionOrNull()?.message}"
            )
        }
    }

    fun saveCronConcurrency(count: Int?) {
        viewModelScope.launch {
            val res = when (val adapter = repository.getAdapter(getActivePanel())) {
                is QinglongV15Adapter -> adapter.saveCronConcurrency(count)
                is QinglongV10Adapter -> adapter.saveCronConcurrency(count)
                else -> return@launch
            }
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) "任务并发数已保存" else "保存失败: ${res.exceptionOrNull()?.message}"
            )
        }
    }

    fun sendTestNotify(title: String, content: String) {
        viewModelScope.launch {
            val res = when (val adapter = repository.getAdapter(getActivePanel())) {
                is QinglongV15Adapter -> adapter.sendTestNotify(title, content)
                is QinglongV10Adapter -> adapter.sendTestNotify(title, content)
                else -> return@launch
            }
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) "测试通知已发送" else "发送失败: ${res.exceptionOrNull()?.message}"
            )
        }
    }

    fun reloadQinglongSystem() {
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            _uiState.value = _uiState.value.copy(toastMessage = "正在重载配置...")
            val res = when (adapter) {
                is QinglongV15Adapter -> adapter.reloadSystem()
                is QinglongV10Adapter -> adapter.reloadSystem()
                else -> return@launch
            }
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) "面板配置已重载" else "重载失败: ${res.exceptionOrNull()?.message}"
            )
        }
    }

    /** 重命名/移动脚本或文件夹。青龙的 rename 不允许跨目录，跨目录请用白虎的 move 或青龙另建 */
    fun renameScript(path: String, newPath: String) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).renameScript(path, newPath)
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) {
                    "已重命名为 [${newPath.substringAfterLast('/')}]"
                } else {
                    "重命名失败: ${res.exceptionOrNull()?.message}"
                }
            )
            if (res.isSuccess) refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SCRIPTS))
        }
    }

    fun reinstallDeps(depIds: List<String>) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(toastMessage = "正在重装依赖...")
            val res = repository.getAdapter(getActivePanel()).reinstallDeps(depIds)
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) {
                    "已重装（${depIds.size} 个）"
                } else {
                    "重装失败: ${res.exceptionOrNull()?.message}"
                }
            )
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.DEPS))
        }
    }

    fun cancelDeps(depIds: List<String>) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).cancelDeps(depIds)
            _uiState.value = _uiState.value.copy(
                toastMessage = if (res.isSuccess) {
                    "已取消安装（${depIds.size} 个）"
                } else {
                    "取消失败: ${res.exceptionOrNull()?.message}"
                }
            )
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.DEPS))
        }
    }

    fun getDepLog(depId: String, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).getDepLog(depId)
            onResult(res.getOrNull() ?: "暂无依赖安装/构建日志")
        }
    }

    // ==================== 6. 脚本管理 ====================
    fun createScript(fileName: String, content: String, onComplete: ((Boolean, String) -> Unit)? = null) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).createScript(fileName, content)
            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "脚本 [$fileName] 创建成功！")
                onComplete?.invoke(true, "创建成功")
            } else {
                val err = res.exceptionOrNull()?.message ?: "未知错误"
                _uiState.value = _uiState.value.copy(toastMessage = "创建失败: $err")
                onComplete?.invoke(false, err)
            }
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SCRIPTS))
        }
    }

    /**
     * 批量导入远程脚本：逐文件创建/覆盖/改名，结束后只刷新一次脚本树。
     * 不逐文件弹 Toast，结果统一交给 [ImportReport] 展示。
     */
    fun importScripts(
        files: List<ImportedTextFile>,
        targetDir: String,
        strategy: ImportDuplicateStrategy,
        onProgress: (ImportProgress) -> Unit,
        onDone: (ImportReport) -> Unit
    ) {
        if (files.isEmpty()) {
            onDone(ImportReport(emptyList(), emptyList(), emptyList()))
            return
        }
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val existing = _uiState.value.scriptTree.extractScriptFiles().toMutableSet()
            val imported = mutableListOf<String>()
            val skipped = mutableListOf<String>()
            val failed = mutableListOf<Pair<String, String>>()

            files.forEachIndexed { index, file ->
                val cleanName = TextFileImporter.sanitizeFileName(
                    file.fileName,
                    TextFileImporter.REMOTE_SCRIPT_EXTENSIONS
                )
                if (cleanName == null) {
                    failed += file.fileName to "文件名不合法或类型不支持"
                    onProgress(ImportProgress(index + 1, files.size, file.fileName))
                    return@forEachIndexed
                }
                val basePath = if (targetDir.isBlank()) {
                    cleanName
                } else {
                    "${targetDir.trimEnd('/')}/$cleanName"
                }
                val targetPath = when {
                    basePath !in existing -> basePath
                    strategy == ImportDuplicateStrategy.SKIP -> {
                        skipped += basePath
                        onProgress(ImportProgress(index + 1, files.size, cleanName))
                        return@forEachIndexed
                    }
                    strategy == ImportDuplicateStrategy.OVERWRITE -> basePath
                    else -> uniqueImportPath(basePath, existing)
                }

                var res = try {
                    if (targetPath in existing) {
                        adapter.saveScript(targetPath, file.content)
                    } else {
                        adapter.createScript(targetPath, file.content)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                // 脚本树缓存可能滞后：覆盖策略下创建报“已存在”时再尝试保存
                if (res.isFailure && strategy == ImportDuplicateStrategy.OVERWRITE &&
                    targetPath !in existing
                ) {
                    res = runCatching { adapter.saveScript(targetPath, file.content) }
                        .getOrElse { Result.failure(it) }
                }

                if (res.isSuccess) {
                    imported += targetPath
                    existing += targetPath
                } else {
                    failed += targetPath to (res.exceptionOrNull()?.message ?: "写入失败")
                }
                onProgress(ImportProgress(index + 1, files.size, cleanName))
            }

            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SCRIPTS))
            onDone(ImportReport(imported, skipped, failed))
        }
    }

    /** 同名自动改名：name.js → name_1.js → name_2.js */
    private fun uniqueImportPath(basePath: String, existing: Set<String>): String {
        val slash = basePath.lastIndexOf('/')
        val dot = basePath.lastIndexOf('.')
        val hasExt = dot > slash
        val stem = if (hasExt) basePath.substring(0, dot) else basePath
        val ext = if (hasExt) basePath.substring(dot) else ""
        var index = 1
        while ("${stem}_$index$ext" in existing) index++
        return "${stem}_$index$ext"
    }

    fun saveScript(
        path: String,
        content: String,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        // 防重复保存：按钮点击后到请求返回前忽略第二次点击
        if (_uiState.value.savingScriptPath != null) {
            onComplete?.invoke(false, "正在保存，请稍候")
            return
        }
        _uiState.value = _uiState.value.copy(savingScriptPath = path)
        viewModelScope.launch {
            try {
                val res = repository.getAdapter(getActivePanel()).saveScript(path, content)
                if (res.isSuccess) {
                    withContext(Dispatchers.IO) {
                        ScriptDiskCache.save(context, path, content)
                    }
                    // 同步回写脚本缓存，否则保存后退出再进入，读到的仍是旧内容
                    val updatedCache = _uiState.value.scriptViewerCache + (path to content)
                    _uiState.value = _uiState.value.copy(
                        scriptViewerCache = updatedCache,
                        toastMessage = "脚本 [$path] 保存成功！"
                    )
                    onComplete?.invoke(true, "保存成功")
                } else {
                    val err = res.exceptionOrNull()?.message ?: "未知错误"
                    _uiState.value = _uiState.value.copy(toastMessage = "保存失败: $err")
                    onComplete?.invoke(false, err)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = e.message ?: "未知错误"
                _uiState.value = _uiState.value.copy(toastMessage = "保存失败: $err")
                onComplete?.invoke(false, err)
            } finally {
                _uiState.value = _uiState.value.copy(savingScriptPath = null)
            }
        }
    }

    fun readScript(path: String, onRead: (String) -> Unit = {}) {
        viewModelScope.launch {
            // 优先使用缓存，避免重复请求
            val cached = _uiState.value.scriptViewerCache[path]
            if (cached != null) {
                onRead(cached)
                return@launch
            }
            // 内存未命中时先展示磁盘缓存（尤其是大文件），再请求服务端刷新
            val diskCached = withContext(Dispatchers.IO) {
                ScriptDiskCache.load(context, path)
            }
            if (diskCached != null) {
                onRead(diskCached)
            }
            _uiState.update {
                it.copy(scriptViewerLoadingPath = path, scriptViewerErrorPath = null, scriptViewerError = null)
            }
            val res = repository.getAdapter(getActivePanel()).readScript(path)
            res.fold(
                onSuccess = { content ->
                    // 失败绝不能当成功缓存空串：缓存命中后每次进入都直接返回空，
                    // 编辑页会永远停在"正在读取"且无法重试
                    if (content.isNotEmpty()) {
                        if (content.length <= 512 * 1024) {
                            _uiState.update { it.copy(scriptViewerCache = it.scriptViewerCache + (path to content), scriptViewerLoadingPath = null) }
                        } else {
                            // 大文件（如 14MB 脚本）同样必须缓存——文件越大越不能每次全量重下。
                            // 内存护栏：大文件条目累计超 48MB 时淘汰最大的一条
                            val big = _uiState.value.scriptViewerCache.filterValues { it.length > 512 * 1024 }
                            var updated = _uiState.value.scriptViewerCache + (path to content)
                            if (big.values.sumOf { it.length } + content.length > 48 * 1024 * 1024) {
                                val evict = big.entries
                                    .sortedByDescending { it.value.length }
                                    .firstOrNull()?.key
                                if (evict != null && evict != path) updated = updated - evict
                            }
                            _uiState.update { it.copy(scriptViewerCache = updated, scriptViewerLoadingPath = null) }
                        }
                    } else {
                        withContext(Dispatchers.IO) {
                            ScriptDiskCache.invalidate(context, path)
                        }
                        _uiState.update { it.copy(scriptViewerLoadingPath = null) }
                    }
                    if (content.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            ScriptDiskCache.save(context, path, content)
                        }
                    }
                    onRead(content)
                },
                onFailure = { e ->
                    if (diskCached != null) {
                        // 网络失败但本地有缓存：继续展示缓存内容，不清空编辑器
                        _uiState.update {
                            it.copy(
                                scriptViewerLoadingPath = null,
                                scriptViewerErrorPath = null,
                                scriptViewerError = null,
                                toastMessage = "网络请求失败，已显示本地缓存"
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                scriptViewerLoadingPath = null,
                                scriptViewerErrorPath = path,
                                scriptViewerError = e.message ?: "未知错误",
                                toastMessage = "脚本读取失败: ${e.message ?: "未知错误"}"
                            )
                        }
                    }
                }
            )
        }
    }

    fun createDirectory(path: String) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).createDirectory(path)
            if (res.isSuccess) {
                _uiState.value = _uiState.value.copy(toastMessage = "文件夹 [$path] 创建成功！")
                persistCurrentStateToDiskCache()
            } else {
                _uiState.value = _uiState.value.copy(toastMessage = "创建文件夹失败: ${res.exceptionOrNull()?.message}")
            }
            refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SCRIPTS))
        }
    }

    fun deleteScript(path: String) {
        viewModelScope.launch {
            val res = repository.getAdapter(getActivePanel()).deleteScript(path)
            if (res.isSuccess) {
                // 1. 立即乐观更新本地状态树，剔除该文件/文件夹（含所有子节点），UI 秒级响应无需等待刷新
                val updatedTree = removeNodeFromTree(_uiState.value.scriptTree, path)
                _uiState.update {
                    it.copy(
                        scriptTree = updatedTree,
                        toastMessage = "脚本/文件夹 [$path] 已删除！"
                    )
                }
                persistCurrentStateToDiskCache()
                // 2. 稍作延迟（让后台 rm -rf 完成文件系统落盘），再向服务端拉取全量校准
                kotlinx.coroutines.delay(300)
                refreshPanelRemoteData(getActivePanel(), scopes = setOf(RefreshScope.SCRIPTS))
            } else {
                _uiState.update {
                    it.copy(toastMessage = "删除失败: ${res.exceptionOrNull()?.message}")
                }
            }
        }
    }

    private fun removeNodeFromTree(tree: List<ScriptNode>, targetPath: String): List<ScriptNode> {
        val cleanTarget = targetPath.trim('/')
        return tree.filterNot {
            val p = it.path.trim('/')
            p == cleanTarget || p.startsWith("$cleanTarget/")
        }.map { node ->
            if (node.children != null) {
                node.copy(children = removeNodeFromTree(node.children, targetPath))
            } else node
        }
    }

    fun deletePanelInstance(panelId: String, onAllDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            repository.deletePanel(panelId)
            try {
                val cacheFile = java.io.File(context.filesDir, "cache/panel_cache_${panelId}.json")
                if (cacheFile.exists()) cacheFile.delete()
            } catch (_: Exception) {}
            val remaining = _uiState.value.panels.filter { it.id != panelId }
            _uiState.value = _uiState.value.copy(
                panels = remaining,
                selectedPanelIndex = 0,
                toastMessage = "面板已删除"
            )
            if (remaining.isEmpty()) {
                prefs.edit { remove("cached_panels_list") }
                onAllDeleted()
            } else {
                prefs.edit { putString("cached_panels_list", panelsSnapshotJson(remaining)) }
                refreshPanelRemoteData(remaining[0])
            }
        }
    }

    fun getLogFromCache(key: String): String? {
        return _uiState.value.taskLogCache[key]
    }

    fun getTaskLog(taskNameOrId: String, onLoaded: (String) -> Unit) {
        val cached = _uiState.value.taskLogCache[taskNameOrId]
        if (!cached.isNullOrBlank()) {
            onLoaded(cached)
        }
        viewModelScope.launch {
            val matchedTask = _uiState.value.tasks.firstOrNull { it.id == taskNameOrId }
                ?: _uiState.value.tasks.firstOrNull { it.name.equals(taskNameOrId, ignoreCase = true) }
            val realId = matchedTask?.id ?: taskNameOrId
            val res = repository.getAdapter(getActivePanel()).getTaskLog(realId)
            val log = res.getOrNull() ?: "暂无日志输出: ${res.exceptionOrNull()?.message ?: ""}"
            _uiState.update {
                it.copy(
                    taskLogCache = it.taskLogCache + (taskNameOrId to log) + (realId to log),
                    activeLogContent = log
                )
            }
            onLoaded(log)
        }
    }

    /**
     * 导出日志专用：绕过页面显示的 1MB 尾部截断，从面板重新读取完整日志。
     * 优先按日志文件路径读取完整文件；文件读不到时退回该任务/实例的完整任务日志。
     * 完整日志可能很大，这里不写入 UI 状态缓存，只回调给调用方立即写盘/分享。
     */
    fun loadFullLogForExport(logPath: String, taskId: String, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val adapter = repository.getAdapter(getActivePanel())
            val normalized = logPath.replace('\\', '/')
            val result = if (normalized.isNotBlank()) {
                val fileName = normalized.substringAfterLast('/')
                val dirPath = if (normalized.contains('/')) normalized.substringBeforeLast('/') else ""
                val fileRes = adapter.getFullLogDetail(dirPath, fileName)
                val fileContent = fileRes.getOrNull()
                if (fileRes.isSuccess && !isPlaceholderLog(fileContent)) {
                    fileRes
                } else if (taskId.isNotBlank()) {
                    loadFullTaskLog(adapter, taskId)
                } else {
                    fileRes
                }
            } else if (taskId.isNotBlank()) {
                loadFullTaskLog(adapter, taskId)
            } else {
                Result.failure(Exception("缺少日志定位信息"))
            }
            onResult(result)
        }
    }

    private suspend fun loadFullTaskLog(
        adapter: com.panel.app.data.adapter.IPanelAdapter,
        taskNameOrId: String
    ): Result<String> {
        val matchedTask = _uiState.value.tasks.firstOrNull { it.id == taskNameOrId }
            ?: _uiState.value.tasks.firstOrNull { it.name.equals(taskNameOrId, ignoreCase = true) }
        val realId = matchedTask?.id ?: taskNameOrId
        val res = adapter.getFullTaskLog(realId)
        val content = res.getOrNull()
        return if (res.isSuccess && content != null && !isPlaceholderLog(content)) {
            Result.success(content)
        } else {
            Result.failure(res.exceptionOrNull() ?: Exception("日志为空"))
        }
    }

    private fun isPlaceholderLog(content: String?): Boolean {
        if (content.isNullOrBlank()) return true
        return content.trim() in setOf(
            "暂无日志内容",
            "暂无运行日志输出",
            "暂无任务执行日志记录",
            "任务正在运行中，正在等待日志输出..."
        )
    }

    fun clearToast(message: String? = null) {
        // 只清除 UI 已经展示的那条；避免把刚到达的新提示一起清掉
        if (message == null || _uiState.value.toastMessage == message) {
            _uiState.value = _uiState.value.copy(toastMessage = null)
        }
    }

    fun clearRefreshError() {
        _uiState.value = _uiState.value.copy(lastRefreshError = null, lastRefreshErrorScope = null)
    }

    /** 切换证书校验策略：关闭自签名信任后立即重建适配器并重新拉取当前面板 */
    fun setAllowInsecureTls(enabled: Boolean) {
        if (_uiState.value.allowInsecureTls == enabled) return
        prefs.edit { putBoolean("allow_insecure_tls", enabled) }
        com.panel.app.data.remote.NetworkClient.setAllowInsecureTls(enabled)
        repository.invalidateAllAdapters()
        _uiState.value = _uiState.value.copy(
            allowInsecureTls = enabled,
            toastMessage = if (enabled) {
                "已允许自签名证书，正在重新连接..."
            } else {
                "已启用严格证书校验，正在重新连接..."
            }
        )
        refreshPanelRemoteData(getActivePanel())
    }

    /** 顶部错误条的重试入口：按失败范围重新拉取当前面板数据 */
    fun retryLastRefresh() {
        val scope = _uiState.value.lastRefreshErrorScope ?: return
        _uiState.value = _uiState.value.copy(lastRefreshError = null, lastRefreshErrorScope = null)
        refreshPanelRemoteData(getActivePanel(), scopes = setOf(scope))
    }

    /**
     * 实时日志流：轮询面板直到任务结束，内容有变化才推送新值。
     * 供日志页"跟随"模式使用。
     */
    fun streamTaskLog(logId: String): Flow<String> {
        val matchedTask = _uiState.value.tasks.firstOrNull { it.id == logId }
            ?: _uiState.value.tasks.firstOrNull { it.name.equals(logId, ignoreCase = true) }
        val realId = matchedTask?.id ?: logId
        return repository.getAdapter(getActivePanel()).streamLog(realId)
    }

    /** 将局域网接收的环境变量手动导入到指定远程面板（支持 @ 合并或覆盖） */
    fun importLanEnvsToPanel(
        panel: PanelInstance,
        mode: String,
        envs: List<com.panel.app.data.local.LanEnvPayload>,
        onResult: (Result<Pair<Int, Int>>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                val adapter = repository.getAdapter(panel)
                val existing = adapter.getEnvs().getOrDefault(emptyList()).toMutableList()
                val isMerge = mode != "overwrite"
                var imported = 0
                var updated = 0
                for (item in envs) {
                    val cleanName = item.name.trim()
                    if (cleanName.isBlank()) continue
                    val matchIdx = existing.indexOfFirst { it.name == cleanName }
                    if (matchIdx >= 0) {
                        val match = existing[matchIdx]
                        val mergedValue = if (isMerge) {
                            if (item.value.isBlank()) {
                                match.value
                            } else {
                                val parts = match.value.split("@").filter { it.isNotBlank() }
                                if (parts.contains(item.value)) match.value
                                else (parts + item.value).joinToString("@")
                            }
                        } else {
                            item.value
                        }
                        val nextEnv = match.copy(
                            value = mergedValue,
                            remarks = item.remarks.ifBlank { match.remarks },
                            enabled = item.enabled
                        )
                        adapter.saveEnv(nextEnv).getOrThrow()
                        existing[matchIdx] = nextEnv
                        updated++
                    } else {
                        val nextEnv = UnifiedEnv(
                            id = "",
                            name = cleanName,
                            value = item.value,
                            remarks = item.remarks,
                            enabled = item.enabled
                        )
                        adapter.saveEnv(nextEnv).getOrThrow()
                        existing.add(nextEnv)
                        imported++
                    }
                }
                if (panel.id == getActivePanel().id) {
                    refreshPanelRemoteData(panel, scopes = setOf(RefreshScope.ENVS))
                }
                imported to updated
            }
            onResult(result)
        }
    }

    /**
     * 将局域网接收的脚本/文件手动保存到指定远程面板。
     * @return Triple(新建数, 覆盖更新数, 跳过数)
     */
    fun importLanFilesToPanel(
        panel: PanelInstance,
        files: List<com.panel.app.data.local.LanFilePayload>,
        overwrite: Boolean,
        onResult: (Result<Triple<Int, Int, Int>>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                val adapter = repository.getAdapter(panel)
                val existingPaths = adapter.getScriptTree().getOrNull()
                    ?.extractScriptFiles()
                    ?.map { it.trimStart('/') }
                    ?.toSet()
                    .orEmpty()
                var created = 0
                var updated = 0
                var skipped = 0
                for (file in files) {
                    val normPath = file.path.trimStart('/')
                    val exists = normPath in existingPaths
                    if (exists) {
                        if (overwrite) {
                            adapter.saveScript(file.path, file.content).getOrThrow()
                            updated++
                        } else {
                            skipped++
                        }
                    } else {
                        val createRes = adapter.createScript(file.path, file.content)
                        if (createRes.isSuccess) {
                            created++
                        } else if (overwrite) {
                            adapter.saveScript(file.path, file.content).getOrThrow()
                            updated++
                        } else {
                            val msg = createRes.exceptionOrNull()?.message.orEmpty()
                            if (msg.contains("已存在") || msg.contains("exist", ignoreCase = true) || msg.contains("重复")) {
                                skipped++
                            } else {
                                adapter.saveScript(file.path, file.content).getOrThrow()
                                updated++
                            }
                        }
                    }
                }
                if (panel.id == getActivePanel().id) {
                    refreshPanelRemoteData(panel, scopes = setOf(RefreshScope.SCRIPTS))
                }
                Triple(created, updated, skipped)
            }
            onResult(result)
        }
    }
}
