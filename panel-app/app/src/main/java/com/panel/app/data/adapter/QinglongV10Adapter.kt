package com.panel.app.data.adapter

import com.panel.app.data.model.*
import com.panel.app.data.remote.NetworkClient
import com.panel.app.data.remote.api.*
import com.panel.app.data.remote.unwrap
import com.panel.app.data.remote.unwrapTo
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive

/**
 * 青龙面板 2.10 ~ 2.14 适配器。
 *
 * 青龙鉴权用 `Authorization: Bearer <token>`
 *（见官方前端 `src/utils/http.tsx` 的请求拦截器），与白虎的 Cookie 机制不同。
 */
class QinglongV10Adapter(
    override val instance: PanelInstance
) : IPanelAdapter {

    companion object {
        /** 日志流最长持续 10 分钟，避免任务卡死时无限轮询服务端 */
        private const val MAX_LOG_STREAM_DURATION_MS = 10 * 60 * 1000L
    }

    private val api: QinglongV10Api = NetworkClient.buildRetrofit(instance.baseUrl).create(QinglongV10Api::class.java)
    private var currentToken: String? = instance.token

    /** 登录探测到实际版本 >= 2.15 时置 true，提示上层切换到 V15 适配器 */
    @Volatile
    override var needsVersionUpgrade: Boolean = false
        private set

    private fun cleanToken(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var t = raw.trim().removeSurrounding("\"").removeSurrounding("'").trim()
        while (t.startsWith("Bearer ", ignoreCase = true)) {
            t = t.substring(7).trim()
        }
        return t
    }

    private fun getAuthHeader(): String {
        val t = cleanToken(currentToken ?: instance.token)
        return if (t.isNotBlank()) "Bearer $t" else ""
    }

    private suspend fun ensureAuth(): Boolean {
        val t = cleanToken(currentToken ?: instance.token)
        if (t.isNotBlank()) {
            currentToken = t
            return true
        }
        val user = instance.username?.trim().orEmpty()
        val pass = instance.password?.trim().orEmpty()
        if (user.isNotEmpty() && pass.isNotEmpty()) {
            return authenticate().isSuccess
        }
        return false
    }

    private fun isAuthError(e: Throwable?): Boolean {
        val msg = e?.message?.lowercase() ?: return false
        return msg.contains("401") ||
                msg.contains("jwt") ||
                msg.contains("unauthorized") ||
                msg.contains("token") ||
                msg.contains("鉴权") ||
                msg.contains("未登录") ||
                msg.contains("登录已过期") ||
                msg.contains("凭据已失效")
    }

    private fun toIds(ids: List<String>): List<Long> = ids.mapNotNull { it.toLongOrNull() }

    /** 主动探测面板版本，若 >= 2.15 则设置 needsVersionUpgrade = true 并返回 true */
    suspend fun probeVersion(): Boolean {
        if (needsVersionUpgrade) return true
        val t = cleanToken(currentToken ?: instance.token)
        if (t.isBlank()) return false
        return try {
            val sysResp = api.getSystemInfo("Bearer $t")
            if (sysResp.isSuccessful) {
                val data = sysResp.body()?.data
                val version = data?.let { d ->
                    if (d.isJsonObject) d.asJsonObject.get("version")?.asString else null
                }
                if (version != null) {
                    val parts = version.split(".")
                    val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
                    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    if (major > 2 || (major == 2 && minor >= 15)) {
                        needsVersionUpgrade = true
                        return true
                    }
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun authenticate(): Result<String> {
        val user = instance.username?.trim().orEmpty()
        val pass = instance.password?.trim().orEmpty()
        if (user.isEmpty() || pass.isEmpty()) {
            val saved = cleanToken(instance.token)
            if (saved.isNotBlank()) {
                currentToken = saved
                return Result.success(saved)
            }
            return Result.failure(Exception("请输入青龙面板登录账号与密码"))
        }

        val resp = try {
            api.login(QlV10LoginReq(user, pass))
        } catch (e: Exception) {
            return Result.failure(Exception("连接失败: ${e.message ?: "网络超时，请检查面板地址"}"))
        }
        val envelope = resp.unwrap("登录失败").getOrElse { return Result.failure(it) }
        val rawToken = envelope.data?.token
            ?: return Result.failure(Exception("登录失败: 服务端未返回 token (${envelope.message ?: ""})"))
        val token = cleanToken(rawToken)
        if (token.isBlank()) {
            return Result.failure(Exception("登录失败: 服务端返回无效的空 token"))
        }
        currentToken = token

        // 版本探测：如果 /api/system 返回 version >= 2.15，说明实际是 V15 面板
        try {
            val sysResp = api.getSystemInfo("Bearer $token")
            if (sysResp.isSuccessful) {
                val data = sysResp.body()?.data
                val version = data?.let { d ->
                    if (d.isJsonObject) d.asJsonObject.get("version")?.asString else null
                }
                if (version != null) {
                    val parts = version.split(".")
                    val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
                    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    if (major > 2 || (major == 2 && minor >= 15)) {
                        needsVersionUpgrade = true
                    }
                }
            }
        } catch (_: Exception) { }

        return Result.success(token)
    }

    // ---------------------------------------------------------------- 1. 任务

    override suspend fun getTasks(query: String?): Result<List<UnifiedTask>> {
        if (!ensureAuth()) return Result.failure(Exception("青龙面板未登录或凭据已失效，请重新登录"))
        return try {
            val res = api.getCrons(getAuthHeader(), query)
                .unwrapTo("获取任务列表失败") { env ->
                    parseCronArray(env.data).map { it.toUnifiedTask() }
                }
            if (res.isFailure && isAuthError(res.exceptionOrNull())) {
                // Token 失效，尝试重新登录一次
                if (!instance.username.isNullOrBlank() && !instance.password.isNullOrBlank()) {
                    val authRes = authenticate()
                    if (authRes.isSuccess) {
                        return api.getCrons(getAuthHeader(), query)
                            .unwrapTo("获取任务列表失败") { env ->
                                parseCronArray(env.data).map { it.toUnifiedTask() }
                            }
                    }
                }
            }
            res
        } catch (e: Exception) {
            Result.failure(Exception("网络异常: ${e.message ?: "获取任务失败"}"))
        }
    }

    /** 青龙 /crons 可能返回数组，也可能返回 {data: [...], total} */
    private fun parseCronArray(data: com.google.gson.JsonElement?): List<QlCronItem> {
        if (data == null) return emptyList()
        val type = com.google.gson.reflect.TypeToken.getParameterized(List::class.java, QlCronItem::class.java).type
        return when {
            data.isJsonArray -> com.google.gson.Gson().fromJson(data, type) ?: emptyList()
            data.isJsonObject && data.asJsonObject.get("data")?.isJsonArray == true ->
                com.google.gson.Gson().fromJson(data.asJsonObject.get("data"), type) ?: emptyList()
            else -> emptyList()
        }
    }

    private fun QlCronItem.toUnifiedTask(): UnifiedTask {
        // CrontabStatus: 0=running, 1=idle, 2=disabled, 3=queued
        val running = status == 0
        val queued = status == 3
        val disabled = isDisabled == 1
        val parsedRunningTime = QinglongApiHelpers.parseSeconds(last_running_time)
        val parsedExecutionTime = QinglongApiHelpers.parseSeconds(last_execution_time)
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
        val lastRunTimeStr = QinglongApiHelpers.parseTimestampToMillis(last_execution_time)?.let {
            sdf.format(java.util.Date(it))
        }

        return UnifiedTask(
            id = cleanId(id),
            name = name.orEmpty(),
            command = command.orEmpty(),
            schedule = schedule.orEmpty(),
            statusText = when {
                running -> "运行中"
                queued -> "排队中"
                disabled -> "已禁用"
                else -> "已启用"
            },
            isRunning = running,
            isDisabled = disabled,
            isPinned = isPinned == 1,
            labels = labels.orEmpty(),
            lastRunningTime = parsedRunningTime,
            lastExecutionTime = parsedExecutionTime,
            lastRunTime = lastRunTimeStr,
            createdAt = createdAt,
            updatedAt = updatedAt,
            pid = when (pid) {
                is Number -> pid.toInt()
                is String -> pid.toIntOrNull()
                else -> null
            }
        )
    }

    private fun cleanId(raw: Any?): String = when (raw) {
        is Number -> raw.toString()
        is String -> raw.toDoubleOrNull()?.let { runCatching { it.toLong() }.getOrNull() }?.toString() ?: raw.substringBefore('.')
        else -> raw?.toString()?.substringBefore('.') ?: ""
    }

    override suspend fun createTask(name: String, command: String, schedule: String): Result<Boolean> {
        ensureAuth()
        return api.createCron(getAuthHeader(), QlCreateCronReq(name, command, schedule))
            .unwrap("创建任务失败").map { true }
    }

    override suspend fun updateTask(task: UnifiedTask): Result<Boolean> {
        ensureAuth()
        val id: Any = task.id.toLongOrNull() ?: task.id
        return api.updateCron(getAuthHeader(), QlUpdateCronReq(id, task.name, task.command, task.schedule))
            .unwrap("更新任务失败").map { true }
    }

    override suspend fun runTask(taskIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = toIds(taskIds)
        if (ids.isEmpty()) return Result.failure(Exception("任务 ID 无效"))
        return api.runCrons(getAuthHeader(), ids).unwrap("运行任务失败").map { true }
    }

    override suspend fun stopTask(taskIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = toIds(taskIds)
        if (ids.isEmpty()) return Result.failure(Exception("任务 ID 无效"))
        return api.stopCrons(getAuthHeader(), ids).unwrap("停止任务失败").map { true }
    }

    override suspend fun toggleTask(taskId: String, enable: Boolean): Result<Boolean> {
        ensureAuth()
        val id = taskId.toLongOrNull() ?: return Result.failure(Exception("任务 ID 无效"))
        return (if (enable) api.enableCrons(getAuthHeader(), listOf(id))
        else api.disableCrons(getAuthHeader(), listOf(id)))
            .unwrap("切换任务状态失败").map { true }
    }

    override suspend fun deleteTask(taskIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = toIds(taskIds)
        if (ids.isEmpty()) return Result.failure(Exception("任务 ID 无效"))
        return api.deleteCrons(getAuthHeader(), ids).unwrap("删除任务失败").map { true }
    }

    override suspend fun pinTask(taskIds: List<String>, pin: Boolean): Result<Boolean> {
        ensureAuth()
        val ids = toIds(taskIds)
        if (ids.isEmpty()) return Result.failure(Exception("任务 ID 无效"))
        return (if (pin) api.pinCrons(getAuthHeader(), ids) else api.unpinCrons(getAuthHeader(), ids))
            .unwrap("置顶操作失败").map { true }
    }

    override suspend fun getTaskInstances(taskId: String): Result<List<TaskInstanceRecord>> =
        Result.failure(Exception("青龙 2.10 无运行实例接口，请升级到 2.15+"))

    override suspend fun getTaskLog(taskNameOrId: String): Result<String> {
        ensureAuth()
        return api.getCronLog(getAuthHeader(), taskNameOrId.substringBefore('.'))
            .unwrapTo("读取任务日志失败") { it.data ?: "暂无运行日志输出" }
    }

    // ---------------------------------------------------------------- 2. 订阅（旧版无此模块）

    override suspend fun getSubscriptions(query: String?): Result<List<UnifiedSubscription>> =
        Result.failure(Exception("青龙 2.10 无订阅模块，请升级到 2.15+"))

    override suspend fun createSubscription(sub: UnifiedSubscription): Result<Boolean> =
        Result.failure(Exception("青龙 2.10 无订阅模块"))

    override suspend fun updateSubscription(sub: UnifiedSubscription): Result<Boolean> =
        Result.failure(Exception("青龙 2.10 无订阅模块"))

    override suspend fun deleteSubscription(subIds: List<String>): Result<Boolean> =
        Result.failure(Exception("青龙 2.10 无订阅模块"))

    override suspend fun runSubscription(subIds: List<String>): Result<Boolean> =
        Result.failure(Exception("青龙 2.10 无订阅模块"))

    override suspend fun stopSubscription(subIds: List<String>): Result<Boolean> =
        Result.failure(Exception("青龙 2.10 无订阅模块"))

    override suspend fun enableSubscription(subIds: List<String>): Result<Boolean> =
        Result.failure(Exception("青龙 2.10 无订阅模块"))

    override suspend fun disableSubscription(subIds: List<String>): Result<Boolean> =
        Result.failure(Exception("青龙 2.10 无订阅模块"))

    override suspend fun getSubscriptionLog(subId: String): Result<String> =
        Result.failure(Exception("青龙 2.10 无订阅模块"))

    // ---------------------------------------------------------------- 3. 环境变量

    override suspend fun getEnvs(query: String?): Result<List<UnifiedEnv>> {
        ensureAuth()
        return api.getEnvs(getAuthHeader(), query)
            .unwrapTo("获取环境变量失败") { env ->
                env.data.orEmpty().map { item ->
                    UnifiedEnv(
                        id = cleanId(item.id),
                        name = item.name,
                        value = item.value,
                        remarks = item.remarks,
                        // EnvStatus: 0=normal, 1=disabled
                        enabled = item.status == 0
                    )
                }
            }
    }

    override suspend fun saveEnv(env: UnifiedEnv): Result<Boolean> {
        ensureAuth()
        val isNew = env.id.isEmpty() || env.id.toLongOrNull() == null
        return (if (isNew) {
            api.createEnvs(getAuthHeader(), listOf(QlCreateEnvReq(env.name, env.value, env.remarks)))
                .unwrap("创建环境变量失败")
        } else {
            val id: Any = env.id.toLongOrNull() ?: env.id
            api.updateEnv(getAuthHeader(), QlUpdateEnvReq(id, env.name, env.value, env.remarks))
                .unwrap("更新环境变量失败")
        }).map { true }
    }

    override suspend fun toggleEnv(envId: String, enable: Boolean): Result<Boolean> {
        ensureAuth()
        val id = envId.toLongOrNull() ?: return Result.failure(Exception("环境变量 ID 无效"))
        return (if (enable) api.enableEnvs(getAuthHeader(), listOf(id))
        else api.disableEnvs(getAuthHeader(), listOf(id)))
            .unwrap("切换变量状态失败").map { true }
    }

    override suspend fun deleteEnv(envIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = toIds(envIds)
        if (ids.isEmpty()) return Result.failure(Exception("环境变量 ID 无效"))
        return api.deleteEnvs(getAuthHeader(), ids).unwrap("删除环境变量失败").map { true }
    }

    // ---------------------------------------------------------------- 4. 配置文件

    override suspend fun getConfigFiles(): Result<List<String>> =
        Result.success(listOf("config.sh", "extra.sh", "config.json"))

    override suspend fun readConfig(path: String): Result<String> {
        ensureAuth()
        return api.getConfig(getAuthHeader(), path)
            .unwrapTo("读取配置文件失败") { it.data ?: "" }
    }

    override suspend fun saveConfig(path: String, content: String): Result<Boolean> {
        ensureAuth()
        return api.saveConfig(getAuthHeader(), QlSaveConfigReq(path, content))
            .unwrap("保存配置失败").map { true }
    }

    // ---------------------------------------------------------------- 5. 脚本

    private fun mapScriptNode(item: QlScriptNodeItem): ScriptNode {
        val nodeName = item.title ?: item.name ?: item.value ?: item.key?.substringAfterLast('/') ?: "未命名"
        val nodePath = item.key ?: item.value ?: item.title ?: nodeName
        val isDirectory = item.type?.equals("directory", ignoreCase = true)
            ?: (!item.children.isNullOrEmpty() || item.isLeaf == false)
        return ScriptNode(
            name = nodeName,
            path = nodePath,
            isDir = isDirectory,
            size = if (isDirectory) null else "-",
            mtime = item.mtime,
            children = item.children?.map { mapScriptNode(it) }
        )
    }

    override suspend fun getScriptTree(): Result<List<ScriptNode>> {
        ensureAuth()
        return api.getScripts(getAuthHeader())
            .unwrapTo("获取脚本文件树失败") { env ->
                env.data.orEmpty().map { mapScriptNode(it) }
            }
    }

    override suspend fun readScript(path: String): Result<String> {
        ensureAuth()
        val normalized = path.replace('\\', '/')
        val fileName = normalized.substringAfterLast("/")
        val dirPath = normalized.substringBeforeLast("/").takeIf { normalized.contains("/") }
        // v2.10.x 的 GET /scripts/:file 通过 req.query.path + req.params.file 拼接路径，
        // 不传 path 查询参数会导致服务端 join(scriptPath, undefined, file) 抛 TypeError。
        return api.getScriptContent(getAuthHeader(), fileName, dirPath)
            .unwrapTo("读取脚本失败") { it.data ?: "" }
    }

    override suspend fun saveScript(path: String, content: String): Result<Boolean> {
        ensureAuth()
        val fileName = path.substringAfterLast("/")
        val dirPath = if (path.contains("/")) path.substringBeforeLast("/") else ""
        return api.saveScript(getAuthHeader(), QlSaveScriptReq(fileName, content, dirPath))
            .unwrap("保存脚本失败").map { true }
    }

    override suspend fun createScript(path: String, content: String): Result<Boolean> {
        ensureAuth()
        val fileName = path.substringAfterLast("/")
        val dirPath = if (path.contains("/")) path.substringBeforeLast("/") else ""
        return api.createScript(getAuthHeader(), QlCreateScriptReq(fileName, content, dirPath))
            .unwrap("新建脚本失败").map { true }
    }

    override suspend fun createDirectory(path: String): Result<Boolean> {
        ensureAuth()
        val dirName = path.substringAfterLast("/")
        val parentPath = if (path.contains("/")) path.substringBeforeLast("/") else ""
        return api.createScript(
            getAuthHeader(),
            QlCreateScriptReq(filename = dirName, directory = dirName, path = parentPath)
        ).unwrap("新建目录失败").map { true }
    }

    override suspend fun deleteScript(path: String): Result<Boolean> {
        ensureAuth()
        val fileName = path.substringAfterLast("/")
        val dirPath = if (path.contains("/")) path.substringBeforeLast("/") else ""
        val res = api.deleteScript(getAuthHeader(), QlDeleteScriptReq(fileName, dirPath))
            .unwrap("删除脚本失败")
        if (res.isSuccess) return Result.success(true)

        val err = res.exceptionOrNull()?.message.orEmpty()
        if (err.contains("EISDIR", ignoreCase = true) || err.contains("illegal operation on a directory", ignoreCase = true)) {
            val cleanPath = path.trim('/').replace("\"", "")
            val tmpFile = ".cleanup_${System.currentTimeMillis()}.sh"
            val fallbackRun = runCatching {
                val r = api.runScript(
                    getAuthHeader(),
                    QlRunScriptReq(
                        filename = tmpFile,
                        content = "rm -rf \"/ql/data/scripts/$cleanPath\"\nrm -rf \"/ql/scripts/$cleanPath\"\nrm -f \"/ql/data/scripts/$tmpFile\"\nrm -f \"/ql/scripts/$tmpFile\"",
                        path = ""
                    )
                ).unwrap("删除目录失败")
                kotlinx.coroutines.delay(400)
                runCatching { api.deleteScript(getAuthHeader(), QlDeleteScriptReq(tmpFile, "")) }
                r
            }.getOrElse { Result.failure(it) }
            if (fallbackRun.isSuccess) {
                return Result.success(true)
            }
        }
        return Result.failure(res.exceptionOrNull() ?: Exception("删除脚本失败"))
    }

    // ---------------------------------------------------------------- 6. 依赖

    override suspend fun getDeps(query: String?): Result<List<UnifiedDep>> {
        ensureAuth()
        // v2.10.x 使用 NeDB，不传 type 时 condition 不含 type 字段，返回全部；
        // 传 type="" 反而会让 DependenceTypes[""] → undefined，NeDB 匹配不到任何记录。
        return api.getDependencies(getAuthHeader(), query)
            .unwrapTo("获取依赖失败") { env ->
                parseDepArray(env.data).map { it.toUnifiedDep() }
            }
    }

    private fun parseDepArray(data: com.google.gson.JsonElement?): List<QlDepItem> {
        if (data == null) return emptyList()
        val type = com.google.gson.reflect.TypeToken.getParameterized(List::class.java, QlDepItem::class.java).type
        return when {
            data.isJsonArray -> com.google.gson.Gson().fromJson(data, type) ?: emptyList()
            data.isJsonObject && data.asJsonObject.get("data")?.isJsonArray == true ->
                com.google.gson.Gson().fromJson(data.asJsonObject.get("data"), type) ?: emptyList()
            else -> emptyList()
        }
    }

    private fun QlDepItem.toUnifiedDep(): UnifiedDep = UnifiedDep(
        id = cleanId(id),
        name = name,
        version = "",
        type = depTypeToString(type),
        remarks = remark,
        status = status ?: 1,
        log = log?.joinToString("\n")
    )

    private fun depTypeToString(raw: Any?): String = when (raw) {
        is Number -> when (raw.toLong()) { 0L -> "nodejs"; 1L -> "python3"; 2L -> "linux"; else -> "nodejs" }
        is String -> when (raw.lowercase()) {
            "0", "nodejs", "node" -> "nodejs"
            "1", "python3", "python" -> "python3"
            "2", "linux" -> "linux"
            else -> raw.lowercase()
        }
        else -> "nodejs"
    }

    override suspend fun installDep(name: String, version: String, type: String, remark: String): Result<Boolean> {
        ensureAuth()
        val typeInt = when (type.lowercase()) {
            "nodejs", "node" -> 0
            "python3", "python" -> 1
            else -> 2
        }
        return api.installDependencies(
            getAuthHeader(),
            listOf(QlCreateDepReq(name, typeInt, remark.trim().ifEmpty { null }))
        ).unwrap("安装依赖失败").map { true }
    }

    override suspend fun deleteDep(depId: String, type: String): Result<Boolean> = batchDeleteDeps(listOf(depId))

    override suspend fun batchDeleteDeps(depIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = toIds(depIds)
        if (ids.isEmpty()) return Result.failure(Exception("依赖 ID 无效"))
        return api.deleteDependencies(getAuthHeader(), ids).unwrap("删除依赖失败").map { true }
    }

    override suspend fun forceDeleteDeps(depIds: List<String>): Result<Boolean> = batchDeleteDeps(depIds)

    override suspend fun getDepLog(depId: String): Result<String> {
        ensureAuth()
        return api.getDependencies(getAuthHeader(), null)
            .unwrapTo("获取依赖日志失败") { env ->
                val items = parseDepArray(env.data)
                items.firstOrNull { QinglongApiHelpers.cleanId(it.id) == QinglongApiHelpers.cleanId(depId) }
                    ?.log?.joinToString("\n")?.takeIf { it.isNotBlank() }
                    ?: "暂无日志输出"
            }
    }

    // ---------------------------------------------------------------- 7. 日志流

    override fun streamLog(logId: String): Flow<String> = flow {
        var last = ""
        val startAt = System.currentTimeMillis()
        // V10 无 offset 参数，每轮都是全量拉取，代价更高，因此空闲时退避得更激进
        val backoffSteps = longArrayOf(2000L, 4000L, 8000L, 10000L, 15000L)
        var idleStep = 0
        // 标准青龙 log 接口响应不含 logStatus 字段（恒为 null），不能据此判定任务结束，
        // 否则首轮就退出、日志永远不更新。回退：查任务自身状态（10s 节流，避免每轮全量拉列表）
        var lastStatusCheckAt = 0L
        var lastStatusRunning = true
        while (currentCoroutineContext().isActive) {
            if (System.currentTimeMillis() - startAt > MAX_LOG_STREAM_DURATION_MS) {
                emit("$last\n[INFO] 日志流已达 10 分钟上限，已自动停止。")
                return@flow
            }
            val res = api.getCronLog(getAuthHeader(), logId).unwrap("读取日志失败")
            if (res.isFailure) {
                emit("[ERROR] ${res.exceptionOrNull()?.message}")
                return@flow
            }
            val chunk = res.getOrNull()
            val content = chunk?.data ?: ""
            idleStep = if (content != last) 0 else minOf(idleStep + 1, backoffSteps.lastIndex)
            if (content != last) {
                last = content
                emit(content)
            }
            if (chunk?.logStatus == "running") {
                delay(backoffSteps[idleStep])
                continue
            }
            if (chunk?.logStatus != null) return@flow // 明确的非运行状态
            // logStatus 缺失（标准青龙）：节流查询任务自身状态，0=运行中 3=排队中
            val now = System.currentTimeMillis()
            if (now - lastStatusCheckAt > 10_000L) {
                lastStatusCheckAt = now
                lastStatusRunning = isCronRunning(logId)
            }
            if (!lastStatusRunning) return@flow
            delay(backoffSteps[idleStep])
        }
    }

    /**
     * 查询任务自身是否运行中：GET /api/crons → 遍历匹配 id（CrontabStatus 0=运行中 3=排队中）。
     * V10 无 /api/crons/detail 接口，只能全量列表后匹配；请求失败按"未运行"处理（与旧行为一致）。
     */
    private suspend fun isCronRunning(cronId: String): Boolean = runCatching {
        val arr = api.getCrons(getAuthHeader(), null)
            .unwrap("查询任务状态失败").getOrNull()?.data
            ?.takeIf { it.isJsonArray }?.asJsonArray
        arr?.any { elem ->
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return@any false
            val idField = obj.get("id")?.takeIf { it.isJsonPrimitive }
            val idStr = idField?.asString ?: idField?.asLong?.toString()
            val status = obj.get("status")?.takeIf { it.isJsonPrimitive }?.asInt
            idStr == cronId && (status == 0 || status == 3)
        } ?: false
    }.getOrNull() ?: false

    // ---------------------------------------------------------------- 8. 监控 / 审计

    override suspend fun getMetrics(): Result<Pair<String, String>> {
        ensureAuth()
        return try {
            api.getDashboardSystem(getAuthHeader())
                .unwrapTo("获取监控数据失败") { env ->
                    val obj = env.data?.takeIf { it.isJsonObject }?.asJsonObject
                    if (obj == null) {
                        "--" to "--"
                    } else {
                        val ram = obj.takeIf { it.has("memUsagePercent") }?.get("memUsagePercent")?.takeIf { it.isJsonPrimitive }?.asString ?: "--"
                        val load1 = obj.takeIf { it.has("loadAvg") }
                            ?.get("loadAvg")?.takeIf { it.isJsonArray }?.asJsonArray
                            ?.firstOrNull { it.isJsonPrimitive }
                            ?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0
                        val cpus = obj.takeIf { it.has("cpus") }?.get("cpus")?.takeIf { it.isJsonPrimitive }?.asInt ?: 1
                        val cpu = String.format(java.util.Locale.US, "%.1f%%", (load1 / cpus.coerceAtLeast(1)) * 100.0)
                        cpu to ram
                    }
                }
        } catch (e: Exception) {
            Result.success("--" to "--")
        }
    }

    override suspend fun getLoginLogs(): Result<List<Map<String, Any>>> {
        ensureAuth()
        return api.getLoginLogs(getAuthHeader())
            .unwrapTo("获取登录日志失败") { env ->
                QinglongApiHelpers.parseJsonArray(env.data).mapNotNull { elem ->
                    if (!elem.isJsonObject) return@mapNotNull null
                    elem.asJsonObject.entrySet().associate { (k, v) ->
                        k to (if (v.isJsonPrimitive) v.asString else v.toString())
                    }
                }
            }
    }

    override suspend fun getLogsTree(): Result<com.google.gson.JsonElement> {
        ensureAuth()
        return try {
            api.getLogsTree(getAuthHeader())
                .unwrapTo("获取日志文件列表失败") { env ->
                    env.data?.takeIf { it.isJsonArray || it.isJsonObject } ?: com.google.gson.JsonArray()
                }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getLogDetail(path: String, file: String): Result<String> {
        ensureAuth()
        val normalized = file.replace('\\', '/')
        val finalFile = if (path.isEmpty() && normalized.contains('/')) normalized.substringAfterLast('/') else file
        val finalPath = if (path.isEmpty() && normalized.contains('/')) normalized.substringBeforeLast('/') else path

        var result = api.getLogDetail(
            auth = getAuthHeader(),
            file = finalFile,
            path = finalPath.ifEmpty { null },
            tail = true
        ).unwrapTo("读取日志失败") { chunk ->
            chunk.data.orEmpty()
        }

        // 降级不带 tail
        if (result.isFailure || result.getOrNull().isNullOrBlank()) {
            val noTail = runCatching {
                api.getLogDetail(
                    auth = getAuthHeader(),
                    file = finalFile,
                    path = finalPath.ifEmpty { null },
                    tail = null
                ).unwrapTo("读取日志失败") { chunk -> chunk.data.orEmpty() }
            }.getOrNull()
            if (noTail?.isSuccess == true && !noTail.getOrNull().isNullOrBlank()) {
                result = noTail
            }
        }

        // 兼容 2.15.x 及更早版本端点：GET /api/logs/:file?path=...
        if (result.isFailure || result.getOrNull().isNullOrBlank()) {
            val legacy = runCatching {
                api.getLogDetailLegacy(
                    auth = getAuthHeader(),
                    file = finalFile,
                    path = finalPath.ifEmpty { null }
                ).unwrapTo("读取日志失败") { chunk -> chunk.data.orEmpty() }
            }.getOrNull()
            if (legacy?.isSuccess == true && !legacy.getOrNull().isNullOrBlank()) {
                result = legacy
            }
        }

        if (result.isSuccess && !result.getOrNull().isNullOrBlank()) {
            return result
        }

        val numericId = QinglongApiHelpers.toId(finalFile) ?: QinglongApiHelpers.toId(file)
        if (numericId != null) {
            val cronLogResult = api.getCronLog(getAuthHeader(), numericId.toString())
                .unwrapTo("读取任务日志失败") { chunk -> chunk.data ?: "" }
            if (cronLogResult.isSuccess && !cronLogResult.getOrNull().isNullOrBlank()) {
                return cronLogResult
            }
        }

        return result
    }

    suspend fun fetchSystemSettings(): Result<Map<String, String>> =
        QinglongV15Adapter(instance).fetchSystemSettings()

    suspend fun saveLogRemoveFrequency(days: Int?): Result<Boolean> =
        QinglongV15Adapter(instance).saveLogRemoveFrequency(days)

    suspend fun saveCronConcurrency(count: Int?): Result<Boolean> =
        QinglongV15Adapter(instance).saveCronConcurrency(count)

    suspend fun sendTestNotify(title: String, content: String): Result<Boolean> =
        QinglongV15Adapter(instance).sendTestNotify(title, content)

    suspend fun reloadSystem(type: String? = null): Result<Boolean> =
        QinglongV15Adapter(instance).reloadSystem(type)
}
