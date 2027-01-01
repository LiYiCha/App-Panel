package com.panel.app.data.adapter

import com.panel.app.data.backup.*
import com.panel.app.data.model.*
import com.panel.app.data.remote.ApiError
import com.panel.app.data.remote.NetworkClient
import com.panel.app.data.remote.TwoFactorRequiredException
import com.panel.app.data.remote.api.*
import com.panel.app.data.remote.unwrap
import com.panel.app.data.remote.unwrapTo
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
import com.google.gson.JsonObject

/**
 * 青龙面板 2.15+ 适配器。
 *
 * 鉴权：`Authorization: Bearer <token>`（官方前端 `src/utils/http.tsx` 的拦截器就是这么写的）。
 *
 * 错误处理：青龙的业务错误用 HTTP 200 + `{"code":4xx,"message":"..."}` 返回，
 * 所有响应都要经 [unwrap] 解包。
 *
 * 契约来源：`qinglong/back/api` 目录下的路由与 celebrate(Joi) 校验规则。
 */
class QinglongV15Adapter(
    override val instance: PanelInstance
) : IPanelAdapter {

    companion object {
        /** 日志流最长持续 10 分钟，避免任务卡死时无限轮询服务端 */
        private const val MAX_LOG_STREAM_DURATION_MS = 10 * 60 * 1000L

        /** 完整日志导出：单页读取字节数（青龙后端 limit 上限为 1MB） */
        private const val FULL_LOG_PAGE_BYTES = 1024 * 1024

        /** 完整日志导出：总读取上限，防止服务端异常分页导致无限循环 */
        private const val FULL_LOG_MAX_BYTES = 64L * 1024 * 1024

        /** 完整日志导出：最大请求页数，双保险 */
        private const val FULL_LOG_MAX_PAGES = 128

        /** 登录被限流（410）后的退避时长：期间不再向服务端发登录请求，防止自动重登风暴刷新限流 */
        private const val AUTH_BACKOFF_MS = 5 * 60 * 1000L

        // ---- 按面板持久化的端点能力表（版本感知）----
        // 记录"什么面板缺什么端点"，存 SharedPreferences：重启后直接查表跳过，
        // 连探测请求都不发；面板升级（版本号变化）时自动清空重新学习。
        private const val CAPS_SP_KEY = "ql_caps_table"
        private const val DETAIL_EP = "api/crons/detail"
        private const val INSTANCES_EP = "api/crons/{id}/instances"
        private const val SCRIPT_DETAIL_EP = "api/scripts/detail"
        private val capsLock = Any()
        private var capsTable: MutableMap<String, PanelCaps>? = null

        class PanelCaps(
            var version: String?,
            val missing: LinkedHashSet<String>,
            val broken: LinkedHashSet<String>
        )

        private fun panelKey(baseUrl: String) = baseUrl.trim().trimEnd('/').lowercase()

        private fun capsFor(baseUrl: String): PanelCaps = synchronized(capsLock) {
            (capsTable ?: loadCapsTable().also { capsTable = it })
                .getOrPut(panelKey(baseUrl)) { PanelCaps(null, LinkedHashSet(), LinkedHashSet()) }
        }

        private fun markMissing(baseUrl: String, name: String) =
            mutateCaps(baseUrl) { it.missing.add(name) }

        private fun markBroken(baseUrl: String, name: String) =
            mutateCaps(baseUrl) { it.broken.add(name) }

        private inline fun mutateCaps(baseUrl: String, block: (PanelCaps) -> Unit) {
            synchronized(capsLock) {
                block(capsFor(baseUrl))
                persistCapsTable()
            }
        }

        private fun loadCapsTable(): MutableMap<String, PanelCaps> {
            val out = HashMap<String, PanelCaps>()
            runCatching {
                val raw = com.panel.app.PanelApp.appContext
                    .getSharedPreferences("ql_caps", 0).getString(CAPS_SP_KEY, null) ?: return out
                val root = org.json.JSONObject(raw)
                for (key in root.keys()) {
                    val o = root.optJSONObject(key) ?: continue
                    fun setOf(name: String) = LinkedHashSet<String>().also { s ->
                        o.optJSONArray(name)?.let { a -> for (i in 0 until a.length()) s.add(a.getString(i)) }
                    }
                    out[key] = PanelCaps(o.optString("v").ifBlank { null }, setOf("missing"), setOf("broken"))
                }
            }
            return out
        }

        private fun persistCapsTable() = synchronized(capsLock) {
            val table = capsTable ?: return@synchronized
            runCatching {
                val root = org.json.JSONObject()
                table.forEach { (k, c) ->
                    root.put(k, org.json.JSONObject()
                        .put("v", c.version ?: "")
                        .put("missing", org.json.JSONArray(c.missing.toList()))
                        .put("broken", org.json.JSONArray(c.broken.toList())))
                }
                com.panel.app.PanelApp.appContext
                    .getSharedPreferences("ql_caps", 0)
                    .edit().putString(CAPS_SP_KEY, root.toString()).apply()
            }
        }
    }

    private val api: QinglongV15Api = NetworkClient.buildRetrofit(instance.baseUrl).create(QinglongV15Api::class.java)
    private var currentToken: String? = instance.token

    /**
     * 自动登录每 adapter 实例最多一次：并发请求同时 401 时只允许第一个触发静默登录，
     * 其余直接失败（由上层请求级自愈统一处理），避免并发轰炸服务端登录接口。
     */
    private val autoLoginAttempted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 登录限流退避截止时间（epoch ms）；0 表示无退避 */
    @Volatile
    private var authBackoffUntil = 0L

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

    private suspend fun ensureAuth(): Boolean {
        val t = cleanToken(currentToken ?: instance.token)
        if (t.isNotBlank()) {
            currentToken = t
            return true
        }
        // 限流退避期内直接放弃，避免自动重登风暴让服务端限流一直刷新
        if (System.currentTimeMillis() < authBackoffUntil) return false
        val user = instance.username?.trim().orEmpty()
        val pass = instance.password?.trim().orEmpty()
        if (user.isNotEmpty() && pass.isNotEmpty()) {
            // 每 adapter 实例只自动登录一次：并发 401 场景只放行第一个，其余直接失败
            if (!autoLoginAttempted.compareAndSet(false, true)) return false
            val ok = authenticate().isSuccess
            if (ok) autoLoginAttempted.set(false) // 成功后复位，后续 token 再失效仍可重登一次
            return ok
        }
        return false
    }

    // ---------------------------------------------------------------- 认证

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

        // 有账号密码时，直接向服务端发起标准密码登录换取合法 JWT
        val resp = try {
            api.login(mapOf("username" to user, "password" to pass))
        } catch (e: Exception) {
            return Result.failure(Exception("连接失败: ${e.message ?: "无法连接青龙面板"}"))
        }

        // 青龙开启两步验证：普通登录返回 {code:420, message:''}（源码 back/services/user.ts）。
        // 必须在 unwrap 之前识别，否则会被当成普通登录失败提示出去。
        if (resp.body()?.code == 420) {
            return Result.failure(TwoFactorRequiredException())
        }

        // 限流 410：服务端要求等待，进入退避期（成功登录会清除）
        if (resp.body()?.code == 410) {
            authBackoffUntil = System.currentTimeMillis() + AUTH_BACKOFF_MS
        }

        val envelope = resp.unwrap("登录失败").getOrElse { return Result.failure(it) }
        val rawToken = envelope.tokenOrNull()
            ?: return Result.failure(Exception("登录失败: 服务端未返回 token (${envelope.message ?: ""})"))
        val token = cleanToken(rawToken)
        if (token.isBlank()) {
            return Result.failure(Exception("登录失败: 服务端返回无效的空 token"))
        }
        currentToken = token
        authBackoffUntil = 0
        return Result.success(token)
    }

    /**
     * 两步验证第二步：PUT /api/user/two-factor/login（code + username + password 重新提交）。
     * 成功 200 + data.token；验证码错 430 "验证失败"；限流 410 —— 全部经 unwrap 透传给 UI。
     */
    suspend fun loginTwoFactor(code: String): Result<String> {
        val user = instance.username?.trim().orEmpty()
        val pass = instance.password?.trim().orEmpty()
        if (user.isEmpty() || pass.isEmpty()) {
            return Result.failure(Exception("验证会话缺少账号密码，请返回重新登录"))
        }

        val resp = try {
            api.loginTwoFactor(
                mapOf(
                    "code" to code,
                    "username" to user,
                    "password" to pass
                )
            )
        } catch (e: Exception) {
            return Result.failure(Exception("连接失败: ${e.message ?: "无法连接青龙面板"}"))
        }

        val envelope = resp.unwrap("验证码校验失败").getOrElse { return Result.failure(it) }
        val rawToken = envelope.tokenOrNull()
            ?: return Result.failure(Exception("验证码校验失败: 服务端未返回 token"))
        val token = cleanToken(rawToken)
        if (token.isBlank()) {
            return Result.failure(Exception("验证码校验失败: 服务端返回无效的空 token"))
        }
        currentToken = token
        return Result.success(token)
    }

    /** POST /api/user/logout，面板侧吊销该 token */
    override suspend fun logout(): Result<Boolean> {
        val token = currentToken ?: instance.token
        if (token.isNullOrEmpty()) return Result.success(true)
        return api.logout(getAuthHeader()).unwrap("退出登录失败").map { true }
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

    /** /crons 可能返回数组，也可能返回 {data:[...], total} */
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
        // CrontabStatus (back/data/cron.ts): 0=running, 1=idle, 2=disabled, 3=queued
        val running = status == 0
        val queued = status == 3
        val disabled = isDisabled == 1
        val extraSchedules = runCatching {
            extra_schedules?.let {
                when (it) {
                    is com.google.gson.JsonArray -> (0 until it.size()).mapNotNull { i ->
                        val el = it.get(i)
                        if (el.isJsonPrimitive && !el.isJsonNull) el.asString else null
                    }
                    is List<*> -> it.filterIsInstance<String>()
                    else -> emptyList()
                }
            } ?: emptyList()
        }.getOrDefault(emptyList())

        val parsedRunningTime = QinglongApiHelpers.parseSeconds(last_running_time)
        val parsedExecutionTime = QinglongApiHelpers.parseSeconds(last_execution_time)
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
        val lastRunTimeStr = QinglongApiHelpers.parseTimestampToMillis(last_execution_time)?.let {
            sdf.format(java.util.Date(it))
        }
        // 新版青龙任务列表返回 next_execution_time（毫秒）；旧版无此字段时对齐官方 web 前端
        // （CronExpressionParser.parse(schedule).next()）：本地按 cron 推算，含额外定时取最早
        val nextRunTimeStr = QinglongApiHelpers.parseTimestampToMillis(next_execution_time)?.let {
            sdf.format(java.util.Date(it))
        } ?: run {
            val candidates = buildList {
                schedule?.takeIf { it.isNotBlank() }?.let { add(it) }
                extraSchedules.forEach { if (it.isNotBlank()) add(it) }
            }
            candidates.mapNotNull { com.panel.app.util.CronNextRun.computeNextMillis(it) }
                .minOrNull()?.let { sdf.format(java.util.Date(it)) }
        }

        return UnifiedTask(
            id = QinglongApiHelpers.cleanId(id),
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
            nextRunTime = nextRunTimeStr,
            extraSchedules = extraSchedules,
            workDir = work_dir,
            allowMultipleInstances = allow_multiple_instances == 1,
            createdAt = createdAt,
            updatedAt = updatedAt,
            pid = when (pid) {
                is Number -> pid.toInt()
                is String -> pid.toIntOrNull()
                else -> null
            }
        )
    }

    override suspend fun createTask(name: String, command: String, schedule: String): Result<Boolean> {
        ensureAuth()
        return api.createCron(getAuthHeader(), QlCreateCronReq(name = name, command = command, schedule = schedule))
            .unwrap("创建任务失败").map { true }
    }

    override suspend fun updateTask(task: UnifiedTask): Result<Boolean> {
        ensureAuth()
        val id: Any = QinglongApiHelpers.toId(task.id) ?: task.id
        return api.updateCron(
            getAuthHeader(),
            QlUpdateCronReq(id = id, name = task.name, command = task.command, schedule = task.schedule)
        ).unwrap("更新任务失败").map { true }
    }

    override suspend fun runTask(taskIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(taskIds)
        if (ids.isEmpty()) return Result.failure(Exception("任务 ID 无效"))
        return api.runCrons(getAuthHeader(), ids).unwrap("运行任务失败").map { true }
    }

    override suspend fun stopTask(taskIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(taskIds)
        if (ids.isEmpty()) return Result.failure(Exception("任务 ID 无效"))
        return api.stopCrons(getAuthHeader(), ids).unwrap("停止任务失败").map { true }
    }

    /** 停止指定的运行实例（比 stopCrons 更精确，可只停掉某一个并发实例） */
    suspend fun stopCronInstance(cronId: String, instanceId: String): Result<Boolean> {
        ensureAuth()
        return api.stopCronInstance(getAuthHeader(), cronId, instanceId)
            .unwrap("停止运行实例失败").map { true }
    }

    override suspend fun toggleTask(taskId: String, enable: Boolean): Result<Boolean> {
        ensureAuth()
        val id = QinglongApiHelpers.toId(taskId) ?: return Result.failure(Exception("任务 ID 无效"))
        return (if (enable) api.enableCrons(getAuthHeader(), listOf(id))
        else api.disableCrons(getAuthHeader(), listOf(id)))
            .unwrap("切换任务状态失败").map { true }
    }

    override suspend fun deleteTask(taskIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(taskIds)
        if (ids.isEmpty()) return Result.failure(Exception("任务 ID 列表为空或无效"))
        return api.deleteCrons(getAuthHeader(), ids).unwrap("删除任务失败").map { true }
    }

    override suspend fun pinTask(taskIds: List<String>, pin: Boolean): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(taskIds)
        if (ids.isEmpty()) return Result.failure(Exception("任务 ID 无效"))
        return (if (pin) api.pinCrons(getAuthHeader(), ids) else api.unpinCrons(getAuthHeader(), ids))
            .unwrap("置顶操作失败").map { true }
    }

    /** 批量打标签 / 去标签 */
    suspend fun addTaskLabels(taskIds: List<String>, labels: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(taskIds)
        if (ids.isEmpty() || labels.isEmpty()) return Result.failure(Exception("任务 ID 或标签为空"))
        return api.addCronLabels(getAuthHeader(), QlLabelBatchReq(ids, labels))
            .unwrap("添加标签失败").map { true }
    }

    suspend fun removeTaskLabels(taskIds: List<String>, labels: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(taskIds)
        if (ids.isEmpty() || labels.isEmpty()) return Result.failure(Exception("任务 ID 或标签为空"))
        return api.removeCronLabels(getAuthHeader(), QlLabelBatchReq(ids, labels))
            .unwrap("移除标签失败").map { true }
    }

    override suspend fun getTaskInstances(taskId: String): Result<List<TaskInstanceRecord>> {
        ensureAuth()
        val cronId = QinglongApiHelpers.toId(taskId)?.toString() ?: taskId.substringBefore('.')
        if (cronId.isBlank()) {
            return try {
                loadAllInstances()
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        return try {
            loadTaskInstances(cronId)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun loadAllInstances(): Result<List<TaskInstanceRecord>> {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
        val cronsResp = api.getCrons(getAuthHeader(), null).unwrap("获取任务列表失败").getOrNull()
        val crons = parseCronArray(cronsResp?.data)
        val records = mutableListOf<TaskInstanceRecord>()

        // 1. 仅当支持 runtime 接口时才请求运行中实例补充，否则直接跳过
        val runningRes = if (isRuntimeApiSupported) runCatching {
            api.getDashboardRuntime(getAuthHeader()).unwrap("获取运行态失败").getOrNull()?.data
        }.getOrNull() else null
        val runningArr = runningRes?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("running")?.takeIf { it.isJsonArray }?.asJsonArray
        runningArr?.forEach { elem ->
            if (elem.isJsonObject) {
                val item = elem.asJsonObject
                val tid = item.strOrNull("id") ?: item.longOrNull("id")?.toString() ?: ""
                val tname = item.strOrNull("name") ?: "任务 #$tid"
                val instId = item.strOrNull("instanceId") ?: item.longOrNull("instanceId")?.toString() ?: tid
                val elapsed = item.longOrNull("elapsed")
                records.add(
                    TaskInstanceRecord(
                        id = instId,
                        taskId = tid,
                        taskName = tname,
                        startTime = "运行中",
                        endTime = null,
                        duration = elapsed?.let { QinglongApiHelpers.formatSeconds(it) } ?: "--",
                        exitCode = 0,
                        statusText = "运行中",
                        logPath = item.strOrNull("logPath"),
                        pid = item.intOrNull("pid")
                    )
                )
            }
        }

        // 2. 对最近活跃的任务并行拉取**完整**执行历史。
        // 旧方案只给每个任务合成一条"最近一次执行"记录，导致设置页历史日志
        // 每个任务只显示 1 条，而任务详情页有完整多条 —— 现在与详情页同口径。
        val executedCrons = crons.filter {
            it.status == 0 || it.lastExecutionTimeLong > 0
        }.sortedByDescending { it.lastExecutionTimeLong }

        val historyLists = coroutineScope {
            val targets = executedCrons.take(12)
            val results = ArrayList<List<TaskInstanceRecord>>(targets.size)
            // 先用第一个任务探测多实例接口能力：老版本只需 1 次 404 就能标记缺失，
            // 避免执行历史页首次加载就并发打出十几个相同 404
            targets.firstOrNull()?.let { first ->
                val cid = QinglongApiHelpers.cleanId(first.id)
                results.add(
                    cid?.let { loadTaskInstances(it, first).getOrNull().orEmpty() } ?: emptyList()
                )
            }
            val rest = targets.drop(1).map { cron ->
                async {
                    val cid = QinglongApiHelpers.cleanId(cron.id)
                        ?: return@async emptyList<TaskInstanceRecord>()
                    // 复用上面已取到的任务元数据，避免每个任务再拉一次 /api/crons
                    loadTaskInstances(cid, cron).getOrNull() ?: emptyList()
                }
            }.awaitAll()
            results.addAll(rest)
            results
        }
        historyLists.forEach { list ->
            list.forEach { rec ->
                if (records.none { it.id == rec.id && it.taskId == rec.taskId }) {
                    records.add(rec)
                }
            }
        }

        // 3. 兜底：并行拉取全部失败时，至少保留"每任务最近一次执行"的合成记录
        if (historyLists.all { it.isEmpty() }) {
            for (cron in executedCrons.take(40)) {
                val cid = QinglongApiHelpers.cleanId(cron.id) ?: continue
                if (records.any { it.id == cid }) continue
                val timeMs = QinglongApiHelpers.parseTimestampToMillis(cron.last_execution_time)
                val timeStr = if (timeMs != null && timeMs > 0) {
                    sdf.format(java.util.Date(timeMs))
                } else "--"
                val runningSec = QinglongApiHelpers.parseSeconds(cron.last_running_time)
                records.add(
                    TaskInstanceRecord(
                        id = cid,
                        taskId = cid,
                        taskName = cron.name ?: "任务 #$cid",
                        startTime = timeStr,
                        endTime = null,
                        duration = runningSec?.takeIf { it > 0 }?.let { QinglongApiHelpers.formatSeconds(it) } ?: "--",
                        exitCode = 0,
                        statusText = if (cron.status == 0) "运行中" else "已完成",
                        logPath = null
                    )
                )
            }
        }
        return Result.success(records)
    }

    /**
     * 读取单个任务的运行记录。
     * @param knownCron 已从任务列表拿到的元数据；批量场景传入可避免重复请求 /api/crons
     */
    private suspend fun loadTaskInstances(
        cronId: String,
        knownCron: QlCronItem? = null
    ): Result<List<TaskInstanceRecord>> {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())

        // 预查该任务元数据（名称与最后运行时长），用于兜底与丰富展示
        val targetCron = knownCron ?: runCatching {
            val cronsResp = api.getCrons(getAuthHeader(), null).unwrap("获取任务列表失败").getOrNull()
            parseCronArray(cronsResp?.data).firstOrNull { QinglongApiHelpers.cleanId(it.id) == cronId }
        }.getOrNull()
        val cronLastRunningSec = QinglongApiHelpers.parseSeconds(targetCron?.last_running_time)
        val defaultTaskName = targetCron?.name?.ifBlank { null } ?: "任务 #$cronId"

        var instancesErr: Throwable? = null
        val fromInstances = if (instancesUnsupported) {
            emptyList()
        } else runCatching {
            val resp = api.getCronInstances(getAuthHeader(), cronId)
            val envelope = resp.unwrap("获取运行实例失败").getOrElse {
                // 老版本青龙没有多实例接口：SPA 兜底页或明确的 HTTP 404 都视为端点缺失。
                // 写入持久化能力表后，任务详情/执行历史后续连请求都不再发，避免反复 404。
                if (isEndpointMissing(it)) {
                    endpointProbeMutex.withLock {
                        if (!instancesUnsupported) {
                            instancesUnsupported = true
                            recordCapability("缺失", INSTANCES_EP)
                        }
                    }
                }
                instancesErr = it
                return@runCatching emptyList()
            }
            parseInstanceArray(envelope.data).mapIndexed { index, inst ->
                val startMs = QinglongApiHelpers.parseTimestampToMillis(inst.started_at)
                    ?: QinglongApiHelpers.parseTimestampToMillis(inst.created_at)
                val finishMs = QinglongApiHelpers.parseTimestampToMillis(inst.finished_at)
                    ?: QinglongApiHelpers.parseTimestampToMillis(inst.updated_at)
                val directDurationSec = QinglongApiHelpers.parseSeconds(inst.duration)

                val durationSec = when {
                    directDurationSec != null && directDurationSec > 0 -> {
                        if (directDurationSec > 100_000L) directDurationSec / 1000L else directDurationSec
                    }
                    finishMs != null && startMs != null && finishMs >= startMs -> {
                        (finishMs - startMs) / 1000L
                    }
                    index == 0 && cronLastRunningSec != null && cronLastRunningSec > 0 -> {
                        cronLastRunningSec
                    }
                    else -> null
                }

                val startTimeStr = startMs?.let { sdf.format(java.util.Date(it)) }
                    ?: inst.created_at ?: "--"
                val endTimeStr = finishMs?.let { sdf.format(java.util.Date(it)) }
                    ?: inst.updated_at

                TaskInstanceRecord(
                    id = QinglongApiHelpers.cleanId(inst.id),
                    taskId = cronId,
                    taskName = defaultTaskName,
                    startTime = startTimeStr,
                    endTime = endTimeStr,
                    duration = durationSec?.let { QinglongApiHelpers.formatSeconds(it) } ?: "--",
                    exitCode = inst.exit_code ?: if (inst.status == 1) 0 else 1,
                    // InstanceStatus: 0=running, 1=finished, 2=stopped, 3=error
                    statusText = when (inst.status) {
                        0 -> "运行中"
                        1 -> "成功"
                        2 -> "已停止"
                        3 -> "失败"
                        else -> "完成"
                    },
                    logPath = inst.log_path,
                    pid = when (val p = inst.pid) {
                        is Number -> p.toInt()
                        is String -> p.toIntOrNull()
                        else -> null
                    }
                )
            }
        }.getOrNull().orEmpty()

        if (fromInstances.isNotEmpty()) return Result.success(fromInstances)

        // 旧版本或无 running_instance 记录，退回历史日志文件列表
        var historyErr: Throwable? = null
        val history = runCatching {
            val resp = api.getCronHistoryLogs(getAuthHeader(), cronId)
            val envelope = resp.unwrap("获取历史日志失败").getOrElse {
                historyErr = it
                return@runCatching null
            }
            val historyList = mutableListOf<TaskInstanceRecord>()
            envelope.data
                ?.takeIf { it.isJsonArray }?.asJsonArray
                ?.forEach { elem ->
                    if (!elem.isJsonObject) return@forEach
                    val obj = elem.asJsonObject
                    val filename = obj.strOrNull("filename") ?: return@forEach
                    val directory = obj.strOrNull("directory").orEmpty()
                    val time = obj.longOrNull("time") ?: 0L
                    val directDuration = QinglongApiHelpers.parseSeconds(obj.get("duration"))
                        ?: QinglongApiHelpers.parseSeconds(obj.get("last_running_time"))
                    val isFirstRecord = historyList.isEmpty() // 第一条为最新执行记录
                    val recDuration = when {
                        directDuration != null && directDuration > 0 -> QinglongApiHelpers.formatSeconds(directDuration)
                        isFirstRecord && cronLastRunningSec != null && cronLastRunningSec > 0 -> QinglongApiHelpers.formatSeconds(cronLastRunningSec)
                        else -> "--"
                    }
                    historyList.add(
                        TaskInstanceRecord(
                            id = filename,
                            taskId = cronId,
                            taskName = directory.ifEmpty { defaultTaskName },
                            startTime = if (time > 0) sdf.format(java.util.Date(time)) else filename.removeSuffix(".log"),
                            endTime = null,
                            duration = recDuration,
                            exitCode = 0,
                            statusText = "已完成",
                            logPath = if (directory.isNotEmpty()) "$directory/$filename" else filename
                        )
                    )
                }
            historyList
        }.getOrNull()

        if (history != null) {
            return Result.success(history)
        }
        if (instancesErr != null && historyErr != null) {
            return Result.failure(instancesErr ?: historyErr ?: Exception("获取历史日志失败"))
        }
        return Result.success(emptyList())
    }

    override suspend fun getTaskLog(taskNameOrId: String): Result<String> {
        ensureAuth()
        val cronId = QinglongApiHelpers.toId(taskNameOrId)?.toString() ?: taskNameOrId.substringBefore('.')
        // 优先尝试带 tail = true 读取末尾
        var res = runCatching {
            api.getCronLog(getAuthHeader(), cronId, tail = true)
                .unwrapTo("获取任务日志失败") { formatLogChunk(it).ifBlank { "暂无运行日志输出" } }
        }.getOrElse { Result.failure(it) }

        // 兼容 2.15.x 等版本（不支持 tail 参数或 query 校验报错 400）
        if (res.isFailure) {
            res = runCatching {
                api.getCronLog(getAuthHeader(), cronId, tail = null)
                    .unwrapTo("获取任务日志失败") { formatLogChunk(it).ifBlank { "暂无运行日志输出" } }
            }.getOrElse { res }
        }
        return res
    }

    /**
     * 从 offset = 0 开始分页读取完整日志。
     *
     * 青龙 back/shared/logReader.ts 中 offset 是字节偏移，nextOffset 已按 UTF-8 边界回退，
     * 按页顺序拼接不会撕裂多字节字符；老版本面板不返回 total/nextOffset 时视为一次响应即全文。
     */
    private suspend fun readFullLogByPages(
        fetch: suspend (offset: Long, limit: Int) -> Result<QlLogChunkResp>
    ): Result<String> {
        val builder = StringBuilder()
        var offset = 0L
        var pages = 0
        try {
            while (pages < FULL_LOG_MAX_PAGES) {
                val chunk = fetch(offset, FULL_LOG_PAGE_BYTES).getOrElse { return Result.failure(it) }
                val data = chunk.data.orEmpty()
                builder.append(data)
                pages++

                val total = chunk.total
                val nextOffset = chunk.nextOffset
                // 老版本面板没有分页元数据：本次响应即全文
                if (total == null && nextOffset == null) break
                if (data.isEmpty()) break
                val next = nextOffset ?: (offset + data.toByteArray(Charsets.UTF_8).size)
                if (next <= offset) break
                if (total != null && next >= total) break
                if (next >= FULL_LOG_MAX_BYTES) break
                offset = next
            }
        } catch (e: Exception) {
            return Result.failure(e)
        }
        return Result.success(builder.toString())
    }

    /**
     * 导出用：从文件头分页读取完整任务日志。
     * [getTaskLog] 使用 tail = true 只取末尾，导出必须绕过它，否则会丢开头内容。
     */
    override suspend fun getFullTaskLog(taskNameOrId: String): Result<String> {
        ensureAuth()
        val cronId = QinglongApiHelpers.toId(taskNameOrId)?.toString() ?: taskNameOrId.substringBefore('.')
        val res = readFullLogByPages { offset, limit ->
            runCatching {
                api.getCronLog(getAuthHeader(), cronId, offset = offset, limit = limit, tail = false)
                    .unwrap("获取任务日志失败")
            }.getOrElse { Result.failure(it) }
        }
        val content = res.getOrNull()
        if (res.isSuccess && !content.isNullOrBlank()) return Result.success(content)
        // 老版本面板不支持分页参数时退回普通读取，至少保证导出可用
        return getTaskLog(cronId)
    }

    // 青龙 2.15 无单条删除运行实例的 API，通过存储清理整体清除
    override suspend fun deleteTaskInstance(instanceId: String): Result<Boolean> =
        Result.failure(Exception("青龙面板不支持删除单个任务实例，请使用\"清理存储数据\"功能"))

    override suspend fun batchDeleteTaskInstances(instanceIds: List<String>): Result<Boolean> =
        Result.failure(Exception("青龙面板不支持删除单个任务实例，请使用\"清理存储数据\"功能"))

    /**
     * 清理历史运行实例：POST /api/system/storage-retention/cleanup
     * 对齐青龙官方前端 /src/pages/setting/other.tsx 的实现。
     * body.confirmation 必须传 "CLEAN"，否则会返回 400。
     */
    suspend fun cleanupStorageRetention(
        runningInstanceRetentionDays: Int,
        cronStatRetentionDays: Int,
        compactDatabase: Boolean = false
    ): Result<String> {
        ensureAuth()
        return try {
            api.cleanupStorageRetention(
                getAuthHeader(),
                mapOf(
                    "runningInstanceRetentionDays" to runningInstanceRetentionDays,
                    "cronStatRetentionDays" to cronStatRetentionDays,
                    "dependenceCacheTypes" to emptyList<String>(),
                    "compactDatabase" to compactDatabase,
                    "confirmation" to "CLEAN"
                )
            )
                .unwrapTo("清理存储数据失败") { raw ->
                    (raw.data as? JsonObject)?.get("message")?.takeIf { !it.isJsonNull }?.asString
                        ?: "清理完成"
                }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * 把分页日志块拼上必要的提示。
     * 后端单次最多返回 1MB，truncated=true 时必须告知用户，否则会静默丢内容。
     */
    private fun formatLogChunk(chunk: QlLogChunkResp): String {
        val body = chunk.data.orEmpty()
        if (chunk.truncated != true) return body
        val total = chunk.total?.let { "（共 ${QinglongApiHelpers.formatBytes(it)}）" } ?: ""
        return "⚠ 日志过大，仅显示末尾部分$total。\n\n$body"
    }

    // ---------------------------------------------------------------- 2. 订阅

    override suspend fun getSubscriptions(query: String?): Result<List<UnifiedSubscription>> {
        ensureAuth()
        return api.getSubscriptions(getAuthHeader(), query)
            .unwrapTo("获取订阅失败") { env -> parseSubscriptionArray(env.data).map { it.toUnified() } }
    }

    private fun parseSubscriptionArray(data: com.google.gson.JsonElement?): List<QlSubscriptionItem> {
        if (data == null) return emptyList()
        val type = com.google.gson.reflect.TypeToken.getParameterized(List::class.java, QlSubscriptionItem::class.java).type
        return when {
            data.isJsonArray -> com.google.gson.Gson().fromJson(data, type) ?: emptyList()
            data.isJsonObject && data.asJsonObject.get("data")?.isJsonArray == true ->
                com.google.gson.Gson().fromJson(data.asJsonObject.get("data"), type) ?: emptyList()
            else -> emptyList()
        }
    }

    private fun QlSubscriptionItem.toUnified(): UnifiedSubscription {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
        return UnifiedSubscription(
            id = QinglongApiHelpers.cleanId(id),
            name = name ?: "未命名订阅",
            type = type ?: "public-repo",
            url = url.orEmpty(),
            branch = branch ?: "main",
            schedule = schedule ?: "0 0 * * *",
            whitelist = whitelist.orEmpty(),
            blacklist = blacklist.orEmpty(),
            dependences = dependences.orEmpty(),
            extensions = extensions.orEmpty(),
            alias = alias.orEmpty(),
            autoAddCron = autoAddCron == true || autoAddCron == 1,
            autoDelCron = autoDelCron == true || autoDelCron == 1,
            // SubscriptionStatus: 0=running, 1=idle, 2=disabled, 3=queued；部分青龙版本额外使用 is_disabled=1 标记禁用
            statusText = when {
                status == 0 -> "同步中"
                status == 3 -> "排队中"
                status == 2 || is_disabled == 1 -> "已禁用"
                else -> "就绪"
            },
            isRunning = status == 0,
            isDisabled = status == 2 || is_disabled == 1,
            lastRunTime = last_execution_time?.takeIf { it > 0 }
                ?.let { sdf.format(java.util.Date(it * 1000)) }
        )
    }

    override suspend fun createSubscription(sub: UnifiedSubscription): Result<Boolean> {
        ensureAuth()
        return api.createSubscription(
            getAuthHeader(),
            QlCreateSubscriptionReq(
                name = sub.name,
                type = sub.type,
                url = sub.url,
                branch = sub.branch,
                schedule = sub.schedule,
                whitelist = sub.whitelist.ifEmpty { null },
                blacklist = sub.blacklist.ifEmpty { null },
                dependences = sub.dependences.ifEmpty { null },
                extensions = sub.extensions.ifEmpty { null },
                alias = sub.alias.ifEmpty { "sub_${System.currentTimeMillis()}" },
                autoAddCron = sub.autoAddCron,
                autoDelCron = sub.autoDelCron
            )
        ).unwrap("创建订阅失败").map { true }
    }

    override suspend fun updateSubscription(sub: UnifiedSubscription): Result<Boolean> {
        ensureAuth()
        val id: Any = QinglongApiHelpers.toId(sub.id) ?: sub.id
        return api.updateSubscription(
            getAuthHeader(),
            QlUpdateSubscriptionReq(
                id = id,
                name = sub.name,
                type = sub.type,
                url = sub.url,
                branch = sub.branch,
                schedule = sub.schedule,
                whitelist = sub.whitelist.ifEmpty { null },
                blacklist = sub.blacklist.ifEmpty { null },
                dependences = sub.dependences.ifEmpty { null },
                extensions = sub.extensions.ifEmpty { null },
                alias = sub.alias.ifEmpty { "sub_${sub.id}" },
                autoAddCron = sub.autoAddCron,
                autoDelCron = sub.autoDelCron
            )
        ).unwrap("更新订阅失败").map { true }
    }

    override suspend fun deleteSubscription(subIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(subIds)
        if (ids.isEmpty()) return Result.failure(Exception("订阅 ID 无效"))
        return api.deleteSubscriptions(getAuthHeader(), ids).unwrap("删除订阅失败").map { true }
    }

    override suspend fun runSubscription(subIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(subIds)
        if (ids.isEmpty()) return Result.failure(Exception("订阅 ID 无效"))
        return api.runSubscriptions(getAuthHeader(), ids).unwrap("运行订阅失败").map { true }
    }

    override suspend fun stopSubscription(subIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(subIds)
        if (ids.isEmpty()) return Result.failure(Exception("订阅 ID 无效"))
        return api.stopSubscriptions(getAuthHeader(), ids).unwrap("停止订阅失败").map { true }
    }

    override suspend fun enableSubscription(subIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(subIds)
        if (ids.isEmpty()) return Result.failure(Exception("订阅 ID 无效"))
        return api.enableSubscriptions(getAuthHeader(), ids).unwrap("启用订阅失败").map { true }
    }

    override suspend fun disableSubscription(subIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(subIds)
        if (ids.isEmpty()) return Result.failure(Exception("订阅 ID 无效"))
        return api.disableSubscriptions(getAuthHeader(), ids).unwrap("禁用订阅失败").map { true }
    }

    override suspend fun getSubscriptionLog(subId: String): Result<String> {
        ensureAuth()
        return api.getSubscriptionLog(getAuthHeader(), subId, tail = true)
            .unwrapTo("获取订阅日志失败") { formatLogChunk(it) }
    }

    // ---------------------------------------------------------------- 3. 环境变量

    override suspend fun getEnvs(query: String?): Result<List<UnifiedEnv>> {
        ensureAuth()
        return api.getEnvs(getAuthHeader(), query)
            .unwrapTo("获取环境变量失败") { env ->
                env.data.orEmpty().map { item ->
                    UnifiedEnv(
                        id = QinglongApiHelpers.cleanId(item.id),
                        name = item.name,
                        value = item.value,
                        remarks = item.remarks,
                        // EnvStatus: 0=normal, 1=disabled
                        enabled = item.status == 0,
                        labels = item.labels ?: emptyList(),
                        isPinned = item.isPinned == 1
                    )
                }
            }
    }

    override suspend fun saveEnv(env: UnifiedEnv): Result<Boolean> {
        ensureAuth()
        if (env.name.isBlank()) {
            return Result.failure(Exception("变量名不能为空"))
        }
        val isNew = env.id.isEmpty() || QinglongApiHelpers.toId(env.id) == null
        return (if (isNew) {
            api.createEnvs(getAuthHeader(), listOf(QlCreateEnvReq(env.name.trim(), env.value, env.remarks ?: "")))
                .unwrap("创建环境变量失败")
        } else {
            val id: Any = QinglongApiHelpers.toId(env.id) ?: env.id
            api.updateEnv(getAuthHeader(), QlUpdateEnvReq(id, env.name.trim(), env.value, env.remarks ?: ""))
                .unwrap("更新环境变量失败")
        }).map { true }
    }

    override suspend fun toggleEnv(envId: String, enable: Boolean): Result<Boolean> {
        ensureAuth()
        val id = QinglongApiHelpers.toId(envId) ?: return Result.failure(Exception("环境变量 ID 无效"))
        return (if (enable) api.enableEnvs(getAuthHeader(), listOf(id))
        else api.disableEnvs(getAuthHeader(), listOf(id)))
            .unwrap("切换变量状态失败").map { true }
    }

    override suspend fun deleteEnv(envIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(envIds)
        if (ids.isEmpty()) return Result.failure(Exception("环境变量 ID 无效"))
        return api.deleteEnvs(getAuthHeader(), ids).unwrap("删除环境变量失败").map { true }
    }

    override suspend fun pinEnv(envIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(envIds)
        if (ids.isEmpty()) return Result.failure(Exception("环境变量 ID 无效"))
        return api.pinEnvs(getAuthHeader(), ids).unwrap("置顶失败").map { true }
    }

    override suspend fun unpinEnv(envIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(envIds)
        if (ids.isEmpty()) return Result.failure(Exception("环境变量 ID 无效"))
        return api.unpinEnvs(getAuthHeader(), ids).unwrap("取消置顶失败").map { true }
    }

    override suspend fun moveEnv(envId: String, fromIndex: Int, toIndex: Int): Result<Boolean> {
        ensureAuth()
        val id = QinglongApiHelpers.toId(envId) ?: return Result.failure(Exception("环境变量 ID 无效"))
        return api.moveEnv(getAuthHeader(), id.toString(), QlEnvMoveReq(fromIndex.toLong(), toIndex.toLong()))
            .unwrap("移动位置失败").map { true }
    }

    override suspend fun batchEnableEnvs(envIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(envIds)
        if (ids.isEmpty()) return Result.failure(Exception("环境变量 ID 无效"))
        return api.enableEnvs(getAuthHeader(), ids).unwrap("批量启用失败").map { true }
    }

    override suspend fun batchDisableEnvs(envIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(envIds)
        if (ids.isEmpty()) return Result.failure(Exception("环境变量 ID 无效"))
        return api.disableEnvs(getAuthHeader(), ids).unwrap("批量禁用失败").map { true }
    }

    /**
     * 高保真恢复任务：创建时带 labels；第二轮按名称回查 ID，
     * 用批量接口恢复 isDisabled / isPinned。
     */
    override suspend fun restoreTasks(tasks: List<BackupTask>): Result<RestoreReport> {
        ensureAuth()
        val errors = mutableListOf<String>()
        var ok = 0
        var skipped = 0
        val wantDisabled = mutableListOf<String>()
        val wantPinned = mutableListOf<String>()

        for (t in tasks) {
            if (t.name.isBlank() || t.command.isBlank() || t.schedule.isBlank()) {
                skipped++
                continue
            }
            val res = api.createCron(
                getAuthHeader(),
                QlCreateCronReq(name = t.name, command = t.command, schedule = t.schedule, labels = t.labels)
            ).unwrap("创建任务失败")
            if (res.isFailure) {
                val errMsg = res.exceptionOrNull()?.message ?: ""
                // 任务已存在时跳过，而不是报错
                if ("已存在".contains(errMsg) || "exist".equals(errMsg, ignoreCase = true) ||
                    "duplicate".equals(errMsg, ignoreCase = true) || errMsg.contains("重复")) {
                    skipped++
                    continue
                }
                errors.add("${t.name}: ${res.exceptionOrNull()?.message}")
                continue
            }
            ok++
            if (t.isDisabled) wantDisabled.add(t.name)
            if (t.isPinned) wantPinned.add(t.name)
        }

        if (wantDisabled.isNotEmpty() || wantPinned.isNotEmpty()) {
            val current = api.getCrons(getAuthHeader()).unwrap("回查任务列表失败").getOrNull()?.data
                ?.let { parseCronArray(it) }.orEmpty()
            val byName = current.filter { it.name != null }.groupBy { it.name!! }
            fun idsOf(names: List<String>): List<Long> =
                names.mapNotNull { n -> byName[n]?.firstOrNull()?.id?.let { QinglongApiHelpers.cleanId(it).toLongOrNull() } }
            val disabledIds = idsOf(wantDisabled)
            val pinnedIds = idsOf(wantPinned)
            if (disabledIds.isNotEmpty()) api.disableCrons(getAuthHeader(), disabledIds).unwrap("恢复禁用状态失败")
            if (pinnedIds.isNotEmpty()) api.pinCrons(getAuthHeader(), pinnedIds).unwrap("恢复置顶状态失败")
        }

        return Result.success(RestoreReport("任务", tasks.size, ok, skipped, errors))
    }

    /** 高保真恢复环境变量：一次 POST 数组，第二轮批量恢复禁用状态。重复变量自动跳过 */
    override suspend fun restoreEnvs(envs: List<BackupEnv>): Result<RestoreReport> {
        ensureAuth()
        val valid = envs.filter { it.name.isNotBlank() }
        val skipped = envs.size - valid.size
        if (valid.isEmpty()) return Result.success(RestoreReport("环境变量", envs.size, 0, skipped, emptyList()))

        val invalid = valid.filter { !Regex(QinglongApiHelpers.ENV_NAME_REGEX).matches(it.name) }
        if (invalid.isNotEmpty()) {
            return Result.success(
                RestoreReport(
                    "环境变量", envs.size, 0, skipped + invalid.size,
                    listOf("以下变量名不合法：${invalid.joinToString("、") { it.name }}")
                )
            )
        }

        val created = api.createEnvs(getAuthHeader(), valid.map { QlCreateEnvReq(it.name, it.value, it.remarks) })
            .unwrap("导入环境变量失败")
        if (created.isFailure) {
            val errMsg = created.exceptionOrNull()?.message ?: ""
            // 部分变量已存在时，改用逐条创建模式
            if ("已存在".contains(errMsg) || "exist".equals(errMsg, ignoreCase = true) ||
                "duplicate".equals(errMsg, ignoreCase = true) || errMsg.contains("重复")) {
                var ok = 0
                var dupSkipped = 0
                val errors = mutableListOf<String>()
                for (e in valid) {
                    val res = api.createEnvs(getAuthHeader(), listOf(QlCreateEnvReq(e.name, e.value, e.remarks)))
                        .unwrap("导入环境变量失败")
                    if (res.isSuccess) {
                        ok++
                    } else {
                        val eMsg = res.exceptionOrNull()?.message ?: ""
                        if ("已存在".contains(eMsg) || "exist".equals(eMsg, ignoreCase = true) ||
                            "duplicate".equals(eMsg, ignoreCase = true) || eMsg.contains("重复")) {
                            dupSkipped++
                        } else {
                            errors.add("${e.name}: ${res.exceptionOrNull()?.message}")
                        }
                    }
                }
                // 恢复禁用状态
                val wantDisabled = valid.filter { !it.enabled }.map { it.name }
                if (wantDisabled.isNotEmpty()) {
                    val current = api.getEnvs(getAuthHeader()).unwrap("回查变量列表失败").getOrNull()?.data.orEmpty()
                    val ids = current.filter { wantDisabled.contains(it.name) }.mapNotNull { QinglongApiHelpers.cleanId(it.id).toLongOrNull() }
                    if (ids.isNotEmpty()) api.disableEnvs(getAuthHeader(), ids).unwrap("恢复禁用状态失败")
                }
                return Result.success(RestoreReport("环境变量", envs.size, ok, skipped + dupSkipped, errors))
            }
            return Result.failure(created.exceptionOrNull() ?: Exception("导入失败"))
        }

        val wantDisabled = valid.filter { !it.enabled }.map { it.name }
        if (wantDisabled.isNotEmpty()) {
            val current = api.getEnvs(getAuthHeader()).unwrap("回查变量列表失败").getOrNull()?.data.orEmpty()
            val ids = current.filter { wantDisabled.contains(it.name) }.mapNotNull { QinglongApiHelpers.cleanId(it.id).toLongOrNull() }
            if (ids.isNotEmpty()) api.disableEnvs(getAuthHeader(), ids).unwrap("恢复禁用状态失败")
        }

        return Result.success(RestoreReport("环境变量", envs.size, valid.size, skipped, emptyList()))
    }

    /**
     * 批量导入：POST /api/envs 本身就接收数组，一次请求搞定。
     * 提前校验变量名，避免拿到一个逐条都失败的模糊报错。
     */
    override suspend fun importEnvs(envs: List<UnifiedEnv>): Result<Int> {
        ensureAuth()
        if (envs.isEmpty()) return Result.failure(Exception("没有可导入的环境变量"))
        val invalid = envs.filter { !Regex(QinglongApiHelpers.ENV_NAME_REGEX).matches(it.name) }
        if (invalid.isNotEmpty()) {
            return Result.failure(
                Exception(
                    "以下变量名不合法（仅限字母/数字/下划线，且不能以数字开头）：${invalid.joinToString("、") { it.name }}"
                )
            )
        }
        return api.createEnvs(getAuthHeader(), envs.map { QlCreateEnvReq(it.name, it.value, it.remarks) })
            .unwrap("导入环境变量失败").map { envs.size }
    }

    // ---------------------------------------------------------------- 4. 配置文件

    override suspend fun getConfigFiles(): Result<List<String>> {
        ensureAuth()
        // 后端已经排除了黑名单文件，这里不再用后缀二次过滤，
        // 否则 .txt / 无扩展名等合法配置文件会被静默隐藏
        return api.getConfigFiles(getAuthHeader())
            .unwrapTo("获取配置文件列表失败") { env ->
                env.data.orEmpty().map { it.value }
            }
    }

    override suspend fun readConfig(path: String): Result<String> {
        ensureAuth()
        return api.getConfigDetail(getAuthHeader(), path)
            .unwrapTo("读取配置文件失败") { it.data ?: "" }
    }

    override suspend fun saveConfig(path: String, content: String): Result<Boolean> {
        ensureAuth()
        return api.saveConfig(getAuthHeader(), QlSaveConfigReq(path, content))
            .unwrap("保存配置文件失败").map { true }
    }

    // ---------------------------------------------------------------- 5. 脚本

    private fun mapScriptNode(item: QlScriptNodeItem, parentPath: String = ""): ScriptNode {
        val nodeName = item.title ?: item.name ?: item.key?.substringAfterLast('/')
            ?: item.value?.substringAfterLast('/') ?: "未命名"
        val rawPath = item.key ?: item.value ?: item.title ?: nodeName
        // 部分青龙版本的子目录接口只回传文件名（key 不含父目录），直接使用会导致
        // 打开子目录脚本时 path 为空、detail 接口返回空内容。这里补齐父目录前缀。
        val nodePath = when {
            parentPath.isBlank() -> rawPath
            rawPath.startsWith("$parentPath/") -> rawPath
            rawPath.startsWith("/") -> rawPath.trimStart('/')
            // 子目录接口可能只回传 "sub/file.js" 这类相对路径，补齐请求的父目录
            else -> "$parentPath/$rawPath"
        }
        val isDirectory = item.type?.equals("directory", ignoreCase = true)
            ?: (!item.children.isNullOrEmpty() || item.isLeaf == false)
        return ScriptNode(
            name = nodeName,
            path = nodePath,
            isDir = isDirectory,
            size = if (isDirectory) null else QinglongApiHelpers.formatBytes(item.size),
            mtime = item.mtime,
            children = item.children?.map { mapScriptNode(it, nodePath) }
        )
    }

    override suspend fun getScriptTree(): Result<List<ScriptNode>> {
        ensureAuth()
        return api.getScripts(getAuthHeader())
            .unwrapTo("获取青龙脚本列表失败") { env ->
                val roots = env.data.orEmpty().map { mapScriptNode(it) }
                // 顶层目录不会自带 children，需要按 path 再拉一层。
                // 这里并发补拉：**不能改成懒加载**，因为脚本搜索（filterScriptTree）依赖完整树，
                // 未展开的目录若没有子节点数据会导致搜不到文件。
                // 并发化可在保持搜索能力的前提下，把 N 次串行请求压成一次 RTT 的耗时。
                coroutineScope {
                    roots.map { node ->
                        async {
                            if (!node.isDir || !node.children.isNullOrEmpty()) return@async node
                            runCatching {
                                api.getScripts(getAuthHeader(), path = node.path)
                                    .unwrap("获取脚本目录失败").getOrNull()?.data
                                    ?.map { mapScriptNode(it, node.path) }
                            }.getOrNull()?.let { node.copy(children = it) } ?: node
                        }
                    }.awaitAll()
                }
            }
    }

    /** 目录懒加载：青龙脚本接口原生支持 path 参数（与 getScriptTree 顶层补拉同源） */
    override suspend fun listDirectory(path: String): Result<List<ScriptNode>> {
        ensureAuth()
        return api.getScripts(getAuthHeader(), path = path)
            .unwrapTo("获取目录内容失败") { env ->
                env.data.orEmpty().map { mapScriptNode(it, path) }
            }
    }

    override suspend fun readScript(path: String): Result<String> {
        ensureAuth()
        val normalized = path.replace('\\', '/').trimStart('/')
        val fileName = normalized.substringAfterLast("/")
        val dirPath = normalized.substringBeforeLast("/").takeIf { normalized.contains("/") }.orEmpty()
        val errors = mutableListOf<Throwable>()

        suspend fun legacyContent(): String? {
            val res = runCatching {
                api.getScriptFileLegacy(getAuthHeader(), file = fileName, path = dirPath)
            }.getOrElse { errors.add(it); return null }
            if (!res.isSuccessful) {
                res.unwrap("读取脚本内容失败").exceptionOrNull()?.let { errors.add(it) }
                return null
            }
            if (res.body()?.code.let { it != null && it != 200 }) return null
            return res.unwrapTo("读取脚本内容失败") { it.data ?: "" }
                .getOrNull()?.takeIf { it.isNotEmpty() }
        }

        suspend fun detailContent(file: String, dir: String): String? {
            val res = runCatching {
                api.getScriptDetail(getAuthHeader(), file = file, path = dir)
            }.getOrElse { errors.add(it); return null }
            if (!res.isSuccessful) {
                val err = res.unwrap("读取脚本内容失败").exceptionOrNull()
                // 老版本面板没有该端点（SPA 兜底页/404/500）→ 永久降级，不再重复探测
                if (isSpaFallbackError(err) || (err as? ApiError)?.code.let { it == 404 || it == 500 }) {
                    scriptDetailUnsupported = true
                }
                err?.let { errors.add(it) }
                return null
            }
            if (res.body()?.code.let { it != null && it != 200 }) return null
            return res.unwrapTo("读取脚本内容失败") { it.data ?: "" }
                .getOrNull()?.takeIf { it.isNotEmpty() }
        }

        // 旧接口在多数青龙版本可用（实测中文/小写文件名都走这里且能读到内容）。
        // 不再按文件名大小写预判跳过：IQOO.js 这类大写文件曾因此只走 detail，
        // 而 detail 在部分版本返回 200 + 空 data。个别面板的大小写中间件会 400，
        // 失败后自然会落到 detail/下载兜底。
        legacyContent()?.let { return Result.success(it) }

        if (!scriptDetailUnsupported) {
            detailContent(fileName, dirPath)?.let { return Result.success(it) }
        }

        // 兜底：部分服务端变体要求 file 传完整相对路径
        if (normalized != fileName) {
            detailContent(normalized, "")?.let { return Result.success(it) }
        }

        // 最后兜底：先确认文件是否存在，再走下载接口读取原文。
        // 部分版本 /detail 对含大写字母的文件名会返回 200 + 空字符串。
        val listed = runCatching {
            api.getScripts(getAuthHeader(), path = dirPath)
                .unwrap("确认脚本状态失败").getOrNull()?.data
                ?.firstOrNull {
                    (it.title ?: it.name) == fileName &&
                        !it.type.equals("directory", ignoreCase = true)
                }
        }.getOrNull()

        if (listed != null) {
            val downloaded = runCatching {
                api.downloadScript(getAuthHeader(), QlScriptDownloadReq(fileName, dirPath))
                    .takeIf { it.isSuccessful }
                    ?.body()?.use { body -> body.string() }
                    ?.takeIf { it.isNotEmpty() }
            }.getOrNull()
            if (!downloaded.isNullOrEmpty()) return Result.success(downloaded)
            // 列表里明确是 0 字节：确实是空文件，按空内容打开（由编辑页提示可编辑）
            if (listed.size == 0L) return Result.success("")
        }

        // 401/登录过期优先透传，避免被“文件不存在”误导
        errors.firstOrNull { isAuthError(it) }?.let { return Result.failure(it) }

        return Result.failure(
            errors.lastOrNull()?.takeIf { it !is ApiError }
                ?: Exception(
                    if (listed == null) "读取脚本内容失败：文件不存在或已被移动（$path）"
                    else "读取脚本内容失败：文件存在但面板未返回内容（$path）"
                )
        )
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
        // 后端 POST /scripts 校验要求 filename 必填，directory 字段才会触发 mkdir 逻辑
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
        // 针对青龙 EISDIR: illegal operation on a directory, unlink 缺陷做智能降级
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

    /**
     * 重命名脚本/目录：PUT /api/scripts/rename
     * 后端校验禁止跨目录，newPath 必须与原路径同目录。
     */
    override suspend fun renameScript(path: String, newPath: String): Result<Boolean> {
        ensureAuth()
        val fileName = path.substringAfterLast("/")
        val dirPath = if (path.contains("/")) path.substringBeforeLast("/") else ""
        val newFileName = newPath.substringAfterLast("/")
        val newDirPath = if (newPath.contains("/")) newPath.substringBeforeLast("/") else ""
        if (newDirPath != dirPath) {
            return Result.failure(Exception("重命名不允许跨目录，请先移动"))
        }
        return api.renameScript(getAuthHeader(), QlRenameScriptReq(fileName, dirPath, newFileName))
            .unwrap("重命名失败").map { true }
    }

    /** 调试运行脚本 */
    suspend fun runScript(path: String, content: String?): Result<Boolean> {
        ensureAuth()
        val fileName = path.substringAfterLast("/")
        val dirPath = path.substringBeforeLast("/").takeIf { path.contains("/") }
        return api.runScript(getAuthHeader(), QlRunScriptReq(fileName, content, dirPath))
            .unwrap("运行脚本失败").map { true }
    }

    // ---------------------------------------------------------------- 6. 依赖

    override suspend fun getDeps(query: String?): Result<List<UnifiedDep>> {
        ensureAuth()
        // 真机取证（2026-10-25 日志）：2.15.20 fork 服务端不带 type 时
        // Sequelize 抛 "WHERE parameter \"type\" has invalid \"undefined\" value"（type="" 同样炸）；
        // 2.16+ 允许不带参数（type 为空即全量）。按三种类型并发拉取合并，两类服务端都兼容；
        // 三轮全失败才整体报错。
        val results = coroutineScope {
            listOf("nodejs", "python3", "linux").map { type ->
                async {
                    api.getDependencies(getAuthHeader(), type = type)
                        .unwrapTo("获取依赖失败") { env -> parseDepArray(env.data) }
                }
            }.awaitAll()
        }
        val successes = results.mapNotNull { it.getOrNull() }
        if (successes.isEmpty()) {
            return Result.failure(
                results.firstOrNull()?.exceptionOrNull() ?: Exception("获取依赖失败")
            )
        }
        return Result.success(
            successes.flatten().distinctBy { it.id to it.name }.map { it.toUnifiedDep() }
        )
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

    private fun parseInstanceArray(data: com.google.gson.JsonElement?): List<QlCronInstanceItem> {
        if (data == null) return emptyList()
        val type = com.google.gson.reflect.TypeToken.getParameterized(List::class.java, QlCronInstanceItem::class.java).type
        return when {
            data.isJsonArray -> com.google.gson.Gson().fromJson(data, type) ?: emptyList()
            data.isJsonObject && data.asJsonObject.get("data")?.isJsonArray == true ->
                com.google.gson.Gson().fromJson(data.asJsonObject.get("data"), type) ?: emptyList()
            else -> emptyList()
        }
    }

    private fun QlDepItem.toUnifiedDep(): UnifiedDep = UnifiedDep(
        id = QinglongApiHelpers.cleanId(id),
        name = name,
        version = "",
        type = depTypeToString(type),
        remarks = remark,
        // DependenceStatus: 0=installing,1=installed,2=installFailed,3=removing,4=removed,5=removeFailed,6=queued,7=cancelled
        // 服务端返回 null 表示状态未知（不应默认为1"已安装"，否则安装失败的包会一直显示为已安装）
        status = status,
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
        val ids = QinglongApiHelpers.toIds(depIds)
        if (ids.isEmpty()) return Result.failure(Exception("依赖 ID 列表为空或无效"))
        val normal = api.deleteDependencies(getAuthHeader(), ids).unwrap("删除依赖失败")
        if (normal.isSuccess) return Result.success(true)
        // 普通删除失败时再试强制删除（记录残留场景）
        return api.forceDeleteDependencies(getAuthHeader(), ids)
            .unwrap("删除依赖失败").map { true }
    }

    override suspend fun forceDeleteDeps(depIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(depIds)
        if (ids.isEmpty()) return Result.failure(Exception("依赖 ID 列表为空或无效"))
        return api.forceDeleteDependencies(getAuthHeader(), ids)
            .unwrap("强制清除记录失败").map { true }
    }

    /** 重新安装依赖：PUT /api/dependencies/reinstall */
    override suspend fun reinstallDeps(depIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(depIds)
        if (ids.isEmpty()) return Result.failure(Exception("依赖 ID 无效"))
        return api.reinstallDependencies(getAuthHeader(), ids)
            .unwrap("重新安装依赖失败").map { true }
    }

    /** 取消正在进行的安装：PUT /api/dependencies/cancel */
    override suspend fun cancelDeps(depIds: List<String>): Result<Boolean> {
        ensureAuth()
        val ids = QinglongApiHelpers.toIds(depIds)
        if (ids.isEmpty()) return Result.failure(Exception("依赖 ID 无效"))
        return api.cancelDependencies(getAuthHeader(), ids)
            .unwrap("取消安装失败").map { true }
    }

    override suspend fun getDepLog(depId: String): Result<String> {
        ensureAuth()
        return try {
            api.getDependencies(getAuthHeader())
                .unwrapTo("获取依赖日志失败") { env ->
                    val items = parseDepArray(env.data)
                    items.firstOrNull { QinglongApiHelpers.cleanId(it.id) == QinglongApiHelpers.cleanId(depId) }
                        ?.log?.joinToString("\n")?.takeIf { it.isNotBlank() }
                        ?: "暂无日志输出"
                }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---------------------------------------------------------------- 7. 日志流

    /** 轮询任务实时日志，任务结束后自动停止。
     * 与前端 logModal.tsx 完全一致：
     *   - 首次 GET /api/crons/{id}/log?limit=256KB&tail=true
     *   * 后续 GET /api/crons/{id}/log?limit=256KB&offset={nextOffset}
     *   - 始终维护完整累积内容：log = isFirst ? chunk : prevLog + chunk
     *   - 每次 emit 完整累积内容（不 emit 增量片段）
     *   - 使用 callbackFlow + try/catch 保证异常不泄漏到收集器
     */
    override fun streamLog(logId: String): Flow<String> = callbackFlow {
        val cronId = QinglongApiHelpers.toId(logId)?.toString() ?: logId.substringBefore('.')
        android.util.Log.d("QLStream", "流启动: 入参=$logId cronId=$cronId")
        var offset: Long? = null
        var accumulated = ""
        val ctx = currentCoroutineContext()
        val startAt = System.currentTimeMillis()
        // 自适应退避：有增量回到 1.5s，空转逐步拉长到 5s，平稳轮询服务端
        val backoffSteps = longArrayOf(1500L, 2000L, 3000L, 5000L)
        var idleStep = 0
        try {
            while (ctx.isActive) {
                // 硬性时长上限，避免任务卡死时无限轮询
                if (System.currentTimeMillis() - startAt > MAX_LOG_STREAM_DURATION_MS) {
                    trySend(accumulated + "\n[INFO] 日志流已达 10 分钟上限，已自动停止。")
                    break
                }
                val isFirst = offset == null
                var res = api.getCronLog(
                    getAuthHeader(), cronId,
                    offset = offset,
                    limit = 256 * 1024,
                    tail = isFirst
                ).unwrap("读取日志失败")
                if (res.isFailure && isFirst) {
                    res = api.getCronLog(
                        getAuthHeader(), cronId,
                        offset = null,
                        limit = null,
                        tail = null
                    ).unwrap("读取日志失败")
                }
                if (res.isFailure) {
                    trySend("[ERROR] ${res.exceptionOrNull()?.message ?: "请求失败"}")
                    break
                }
                val chunk = res.getOrNull()
                val newChunk = chunk?.data?.takeIf { it.isNotEmpty() } ?: ""
                // 与前端一致：首次替换，后续追加；超 1MB 截尾保留尾部，防长任务内存膨胀
                accumulated = if (isFirst) newChunk else accumulated + newChunk
                if (accumulated.length > 1024 * 1024) accumulated = accumulated.takeLast(1024 * 1024)
                if (accumulated.isNotEmpty()) {
                    trySend(accumulated)
                } else if (isFirst) {
                    trySend("暂无运行日志输出")
                }
                // 标准青龙 /api/crons/:id/log 响应不含 logStatus 字段（恒为 null），
                // 不能直接用 null 判定"未运行"——否则首轮就退出，日志永远不更新。
                // 回退方案：查任务自身状态（CrontabStatus 0=运行中 3=排队中，见 toUnifiedTask 注释）。
                val logStatus = chunk?.logStatus
                val stillRunning = when (logStatus) {
                    "running", "queued" -> true
                    null -> isCronRunning(cronId)
                    else -> false
                }
                android.util.Log.d(
                    "QLStream",
                    "轮询: isNullChunk=${chunk == null} logStatus=$logStatus nextOffset=${chunk?.nextOffset} " +
                        "newChunkLen=${newChunk.length} accLen=${accumulated.length} stillRunning=$stillRunning idleStep=$idleStep"
                )
                if (!stillRunning) {
                    // 非运行中状态，如果是首次获取或已读取完成则退出
                    android.util.Log.d("QLStream", "退出轮询: logStatus=$logStatus 任务不再运行")
                    break
                }
                offset = chunk?.nextOffset ?: offset
                idleStep = if (newChunk.isNotEmpty()) 0 else minOf(idleStep + 1, backoffSteps.lastIndex)
                delay(backoffSteps[idleStep])
            }
        } catch (e: Exception) {
            android.util.Log.w("QLStream", "流异常退出", e)
            trySend("[ERROR] ${e.message ?: "日志流异常"}")
        } finally {
            android.util.Log.d("QLStream", "flow close")
            close()
        }
    }

    /**
     * 查询任务自身是否运行中（CrontabStatus: 0=运行中, 3=排队中）。
     * 仅用于 log 接口未返回 logStatus 时（官方原版青龙）的回退判断。
     * 优先走 /api/crons/detail?id=（魔改版青龙支持）；官方版无此接口（404），
     * 打点实测会失败，此时回退 GET /api/crons 列表匹配 id。
     * 两条路径都失败按"未运行"处理。
     */
    private suspend fun isCronRunning(cronId: String): Boolean {
        // 10s 节流：官方版回退走全量任务列表，代价较高，避免每轮轮询都拉
        val now = System.currentTimeMillis()
        statusCache.get(cronId)?.let { (at, running) ->
            if (now - at < 10_000L) return running
        }
        val running = queryCronRunning(cronId)
        statusCache.put(cronId, now to running)
        return running
    }

    // cronId → (检查时间, 是否运行中)；流结束后随 adapter 生命周期存活，容量极小
    private val statusCache = object : LinkedHashMap<String, Pair<Long, Boolean>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Boolean>>?) =
            size > 8
    }

    // detail 接口异常标记（接口存在但服务端报错，如实测 500 的版本）→ 查持久化能力表
    private var cronDetailBroken: Boolean
        get() = capsFor(instance.baseUrl).broken.contains(DETAIL_EP)
        set(value) { if (value) markBroken(instance.baseUrl, DETAIL_EP) }

    // 多实例接口缺失标记（青龙新版才有，老版本返回 SPA 兜底 HTML）→ 查持久化能力表
    private var instancesUnsupported: Boolean
        get() = capsFor(instance.baseUrl).missing.contains(INSTANCES_EP)
        set(value) { if (value) markMissing(instance.baseUrl, INSTANCES_EP) }

    // 脚本内容 detail 端点缺失标记（2.15.x 没有该接口）→ 查持久化能力表
    private var scriptDetailUnsupported: Boolean
        get() = capsFor(instance.baseUrl).missing.contains(SCRIPT_DETAIL_EP)
        set(value) { if (value) markMissing(instance.baseUrl, SCRIPT_DETAIL_EP) }

    /** NetworkClient 把 SPA 兜底页原始响应塞进 message（以 <!DOCTYPE 开头），据此识别"端点不存在" */
    private fun isSpaFallbackError(t: Throwable?): Boolean =
        t?.message?.trimStart()?.startsWith("<!DOCTYPE", ignoreCase = true) == true

    /** 端点不存在：SPA 兜底页，或老版本直接返回 HTTP 404 */
    private fun isEndpointMissing(t: Throwable?): Boolean =
        isSpaFallbackError(t) ||
            (t as? ApiError)?.code == 404 ||
            t?.message?.contains("HTTP 404") == true

    // ---------------------------------------------------------------- 版本能力统计（供后续适配参考）
    // 缺失=接口不存在（SPA 兜底），异常=接口存在但服务端报错。持久化在 companion 能力表，
    // 并按天输出到开发者控制台（TAG=QL_CAPS，key 按面板区分）。
    private val capsMutex = Mutex()

    /** 端点缺失标记只记录一次，避免并发请求同时探测版本号产生额外请求 */
    private val endpointProbeMutex = Mutex()

    private suspend fun recordCapability(kind: String, endpoint: String) {
        capsMutex.withLock {
            val baseUrl = instance.baseUrl
            // 惰性探测一次版本号（GET /api/system，任何青龙版本都有，仪表盘本来也会调用）
            val probedVersion = runCatching {
                api.getSystemInfo(getAuthHeader()).unwrap("获取版本失败").getOrNull()?.data
                    ?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("version")?.takeIf { it.isJsonPrimitive }?.asString
            }.getOrNull()
            var changed = false
            val summary = synchronized(capsLock) {
                val caps = capsFor(baseUrl)
                // 面板升级（版本号变化）→ 清空该面板能力表，重新学习
                if (probedVersion != null && caps.version != null && caps.version != probedVersion) {
                    caps.missing.clear(); caps.broken.clear(); changed = true
                }
                if (probedVersion != null && caps.version != probedVersion) { caps.version = probedVersion; changed = true }
                if (kind == "缺失") changed = caps.missing.add(endpoint) || changed
                else changed = caps.broken.add(endpoint) || changed
                if (changed) persistCapsTable()
                buildString {
                    if (caps.missing.isNotEmpty()) append("缺失[").append(caps.missing.joinToString(", ")).append("]")
                    if (caps.broken.isNotEmpty()) {
                        if (isNotEmpty()) append(" ")
                        append("异常[").append(caps.broken.joinToString(", ")).append("]")
                    }
                }
            }
            com.panel.app.data.logger.AppLogger.logOncePerDay(
                com.panel.app.data.logger.LogLevel.INFO,
                "QL_CAPS",
                "ql_caps_${panelKey(baseUrl)}",
                "面板=${instance.name} 青龙版本=${probedVersion ?: "未知"} 端点能力 → $summary"
            )
        }
    }

    private suspend fun queryCronRunning(cronId: String): Boolean {
        // 路径 1：魔改版 detail 接口。部分青龙版本该接口存在但服务端有 bug
        // （实测 500: WHERE parameter "log_path" has invalid "undefined" value），
        // 失败一次后永久跳过，避免每轮状态检查都打一次 500 错误日志。
        if (!cronDetailBroken) {
            val detailStatus = runCatching {
                val raw = api.getCronDetail(getAuthHeader(), cronId)
                    .unwrap("查询任务状态失败").getOrNull()?.data
                raw?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("status")?.takeIf { it.isJsonPrimitive }?.asInt
            }.getOrNull()
            android.util.Log.d("QLStream", "isCronRunning: detail 接口 status=$detailStatus")
            if (detailStatus != null) return detailStatus == 0 || detailStatus == 3
            cronDetailBroken = true
            recordCapability("异常", "api/crons/detail")
        }

        // 路径 2：官方版列表接口匹配（data 可能是数组或分页对象 {data:[...]}）
        val listStatus = runCatching {
            val root = api.getCrons(getAuthHeader(), null)
                .unwrap("查询任务列表失败").getOrNull()?.data
            val arr = when {
                root?.isJsonArray == true -> root.asJsonArray
                root?.isJsonObject == true -> root.asJsonObject.getAsJsonArray("data")
                else -> null
            }
            arr?.firstOrNull { el ->
                el.takeIf { it.isJsonObject }?.asJsonObject?.get("id")?.let { idEl ->
                    (idEl.isJsonPrimitive && (idEl.asString == cronId || idEl.asJsonPrimitive.tryAsLong() == cronId.toLongOrNull()))
                } == true
            }?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("status")?.takeIf { it.isJsonPrimitive }?.asInt
        }.getOrNull()
        android.util.Log.d("QLStream", "isCronRunning: 列表匹配 status=$listStatus")
        return listStatus == 0 || listStatus == 3
    }

    private fun com.google.gson.JsonPrimitive.tryAsLong(): Long? =
        runCatching { if (isNumber) asLong else null }.getOrNull()

    // ---------------------------------------------------------------- 8. 监控

    /**
     * 这里必须整体 try/catch + 空安全取值。
     *
     * 白虎的 [BaihuPanelAdapter.getMetrics] 全程包在 try/catch 里，
     * 而这里原先既没包 try/catch，又直接对 `loadAvg` 数组元素调 `asDouble()` ——
     * 元素若是 JsonNull（青龙部分版本/降级响应会出现）会抛
     * UnsupportedOperationException，**不是 IOException**，
     * OkHttp 的 AsyncCall 会先回调 onFailure 再把它重抛到调度线程 → 进程崩溃。
     * 这是"青龙崩、白虎不崩"的典型差异点之一。
     */
    override suspend fun getMetrics(): Result<Pair<String, String>> {
        ensureAuth()
        return runCatching {
            // 2.15.x 无 /api/dashboard/*，已探测到 404 时直接走 /api/system，不再发探测请求
            val dashResp = if (dashboardEndpointsMissing) null
            else runCatching { api.getDashboardSystem(getAuthHeader()) }.getOrNull()
            val dashObj = dashResp?.takeIf { it.isSuccessful }?.body()?.data?.takeIf { it.isJsonObject }?.asJsonObject
            if (dashResp != null && !dashResp.isSuccessful) {
                dashboardEndpointsMissing = true
            }
            if (dashObj != null) {
                val ram = dashObj.get("memUsagePercent")?.asString ?: "--"
                val load1 = dashObj.getAsJsonArray("loadAvg")?.firstOrNull()?.asDouble ?: 0.0
                val cpus = dashObj.get("cpus")?.asInt ?: 1
                val cpu = String.format(java.util.Locale.US, "%.1f%%", (load1 / cpus.coerceAtLeast(1)) * 100.0)
                return@runCatching cpu to ram
            }

            // 回退到 /api/system
            val sysResp = runCatching { api.getSystemInfo(getAuthHeader()) }.getOrNull()
            val sysObj = sysResp?.takeIf { it.isSuccessful }?.body()?.data?.takeIf { it.isJsonObject }?.asJsonObject
            if (sysObj != null) {
                val ram = sysObj.get("memUsagePercent")?.asString ?: "--"
                val load1 = sysObj.getAsJsonArray("loadAvg")?.firstOrNull()?.asDouble ?: 0.0
                val cpus = sysObj.get("cpus")?.asInt ?: 1
                val cpu = if (load1 > 0) String.format(java.util.Locale.US, "%.1f%%", (load1 / cpus.coerceAtLeast(1)) * 100.0) else "--"
                return@runCatching cpu to ram
            }

            "--" to "--"
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.success("--" to "--") }
        )
    }

    // 青龙官方无论 2.15 还是 2.20 均未提供 /api/dashboard/* 模块（只有特定三方分支支持）
    // 默认关闭，避免每次刷新/加载历史产生大量 404
    private var isRuntimeApiSupported: Boolean = false

    /**
     * 仪表盘运行态：包含运行中的实例（instanceId + logPath）、排队任务、闲置任务。
     * 这是"停止指定实例"和"查看实时日志"的数据来源。
     */
    suspend fun getRuntimeOverview(): Result<com.google.gson.JsonElement?> {
        ensureAuth()
        if (!isRuntimeApiSupported) return Result.success(null)
        return api.getDashboardRuntime(getAuthHeader())
            .unwrapTo("获取运行态失败") { it.data }
    }

    /** GET /api/dashboard/runtime 的 running[] 直接带 instanceId 与 logPath */
    override suspend fun getRunningTasks(): Result<List<RunningTaskInfo>> {
        ensureAuth()
        if (!isRuntimeApiSupported) {
            return getRunningTasksFromCrons()
        }
        return try {
            val resp = api.getDashboardRuntime(getAuthHeader())
            if (resp.code() == 404) {
                isRuntimeApiSupported = false
                return getRunningTasksFromCrons()
            }
            resp.unwrapTo("获取运行中任务失败") { env ->
                val obj = env.data?.takeIf { it.isJsonObject }?.asJsonObject
                val running = obj?.get("running")?.takeIf { it.isJsonArray }?.asJsonArray
                running?.mapNotNull { elem ->
                    if (!elem.isJsonObject) return@mapNotNull null
                    val item = elem.asJsonObject
                    val taskId = item.strOrNull("id")
                        ?: item.longOrNull("id")?.toString()
                        ?: return@mapNotNull null
                    RunningTaskInfo(
                        taskId = taskId,
                        name = item.strOrNull("name") ?: "任务 #$taskId",
                        instanceId = item.strOrNull("instanceId")
                            ?: item.longOrNull("instanceId")?.toString(),
                        pid = item.intOrNull("pid"),
                        elapsedSeconds = item.longOrNull("elapsed"),
                        logPath = item.strOrNull("logPath")
                    )
                } ?: emptyList()
            }
        } catch (e: Exception) {
            isRuntimeApiSupported = false
            getRunningTasksFromCrons()
        }
    }

    private suspend fun getRunningTasksFromCrons(): Result<List<RunningTaskInfo>> {
        return runCatching {
            val cronsResp = api.getCrons(getAuthHeader(), null).unwrap("获取任务列表失败").getOrNull()
            val crons = parseCronArray(cronsResp?.data)
            crons.filter { it.status == 0 || it.status == 3 }.map { cron ->
                val cid = QinglongApiHelpers.cleanId(cron.id)
                val pidInt = when (val p = cron.pid) {
                    is Number -> p.toInt()
                    is String -> p.toIntOrNull()
                    else -> null
                }
                RunningTaskInfo(
                    taskId = cid,
                    name = cron.name ?: "任务 #$cid",
                    instanceId = cid,
                    pid = pidInt,
                    elapsedSeconds = QinglongApiHelpers.parseSeconds(cron.last_running_time),
                    logPath = cron.log_path
                )
            }
        }
    }

    /** 青龙支持按实例精确停止：POST /api/crons/{id}/instances/{instanceId}/stop（新版才有） */
    override suspend fun stopRunningTask(taskId: String, instanceId: String?): Result<Boolean> {
        ensureAuth()
        val instance = instanceId ?: return stopTask(listOf(taskId))
        // 老版本没有多实例接口（已探测到 SPA 兜底），退回整体停止任务
        if (instancesUnsupported) return stopTask(listOf(taskId))
        val cronId = QinglongApiHelpers.toId(taskId)?.toString() ?: taskId.substringBefore('.')
        return api.stopCronInstance(getAuthHeader(), cronId, instance)
            .unwrap("停止运行实例失败").map { true }
    }

    // ---------------------------------------------------------------- 9. 审计日志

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

    /**
     * data 为 JsonNull 时必须降级成空数组。
     * 原先 `it.data ?: JsonArray()` 拦不住 JsonNull（它不是 null，是个对象实例），
     * 返回 JsonNull 后 UI 侧再调 `asJsonArray` 就会抛 UnsupportedOperationException 直接崩。
     */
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

    /** 日志路径规范化：去掉青龙宿主机绝对前缀，拆成 (相对目录, 文件名) */
    private fun normalizeLogPath(path: String, file: String): Pair<String, String> {
        val normalized = file.replace('\\', '/')
        val full = if (path.isNotBlank()) "${path.trimEnd('/')}/${normalized.trimStart('/')}" else normalized
        val cleaned = full
            .removePrefix("/ql/data/log/")
            .removePrefix("ql/data/log/")
            .removePrefix("/ql/log/")
            .removePrefix("ql/log/")
            .trim('/')
        val finalFile = cleaned.substringAfterLast('/')
        val cleanedPath = if (cleaned.contains('/')) cleaned.substringBeforeLast('/') else ""
        return cleanedPath to finalFile
    }

    override suspend fun getLogDetail(path: String, file: String): Result<String> {
        ensureAuth()
        val (cleanedPath, finalFile) = normalizeLogPath(path, file)

        // 1. 尝试标准 /api/logs/detail 接口（先带 tail = true）
        var result = runCatching {
            api.getLogDetail(
                auth = getAuthHeader(),
                file = finalFile,
                path = cleanedPath.ifEmpty { null },
                tail = true
            ).unwrapTo("读取日志失败") { formatLogChunk(it) }
        }.getOrElse { Result.failure(it) }

        // 2. 若失败或返回为空，降级不带 tail 参数请求 /api/logs/detail
        if (result.isFailure || result.getOrNull().isNullOrBlank()) {
            val noTailRes = runCatching {
                api.getLogDetail(
                    auth = getAuthHeader(),
                    file = finalFile,
                    path = cleanedPath.ifEmpty { null },
                    tail = null
                ).unwrapTo("读取日志失败") { formatLogChunk(it) }
            }.getOrNull()
            if (noTailRes?.isSuccess == true && !noTailRes.getOrNull().isNullOrBlank()) {
                result = noTailRes
            }
        }

        // 3. 兼容青龙 2.15.x 及更早版本：老版青龙日志端点为 GET /api/logs/:file?path=...
        if (result.isFailure || result.getOrNull().isNullOrBlank()) {
            val legacyRes = runCatching {
                api.getLogDetailLegacy(
                    auth = getAuthHeader(),
                    file = finalFile,
                    path = cleanedPath.ifEmpty { null }
                ).unwrapTo("读取历史日志失败") { formatLogChunk(it) }
            }.getOrNull()
            if (legacyRes?.isSuccess == true && !legacyRes.getOrNull().isNullOrBlank()) {
                result = legacyRes
            }
        }

        // 4. 若 cleanedPath 不为空但仍失败，尝试将完整相对路径传给 file (部分青龙版本以 file=sub/xxx.log 查询)
        if ((result.isFailure || result.getOrNull().isNullOrBlank()) && cleanedPath.isNotEmpty()) {
            val comboRes = runCatching {
                api.getLogDetailLegacy(
                    auth = getAuthHeader(),
                    file = "$cleanedPath/$finalFile",
                    path = null
                ).unwrapTo("读取历史日志失败") { formatLogChunk(it) }
            }.getOrNull()
            if (comboRes?.isSuccess == true && !comboRes.getOrNull().isNullOrBlank()) {
                result = comboRes
            }
        }

        if (result.isSuccess && !result.getOrNull().isNullOrBlank()) {
            return result
        }

        // 5. 兜底：如果传入的是纯数字 ID（如任务 ID 或历史实例 ID），尝试通过 /api/crons/{id}/log 获取
        val numericId = QinglongApiHelpers.toId(finalFile) ?: QinglongApiHelpers.toId(file)
        if (numericId != null) {
            val cronLogResult = runCatching {
                api.getCronLog(getAuthHeader(), numericId.toString(), tail = null)
                    .unwrapTo("读取任务日志失败") { formatLogChunk(it) }
            }.getOrNull()
            if (cronLogResult?.isSuccess == true && !cronLogResult.getOrNull().isNullOrBlank()) {
                return cronLogResult
            }
        }

        return result
    }

    /**
     * 导出用：读取完整日志文件。
     * 标准 /api/logs/detail 支持 offset/limit 分页，从 0 开始逐页读全；
     * 老版本面板没有分页字段或接口下线时，再走旧端点/普通读取兜底。
     */
    override suspend fun getFullLogDetail(path: String, file: String): Result<String> {
        ensureAuth()
        val (cleanedPath, finalFile) = normalizeLogPath(path, file)

        // 1. 标准接口分页读全（不传 tail，避免只拿末尾）
        val paged = readFullLogByPages { offset, limit ->
            runCatching {
                api.getLogDetail(
                    auth = getAuthHeader(),
                    file = finalFile,
                    path = cleanedPath.ifEmpty { null },
                    offset = offset,
                    limit = limit,
                    tail = false
                ).unwrap("读取日志失败")
            }.getOrElse { Result.failure(it) }
        }
        val pagedContent = paged.getOrNull()
        if (paged.isSuccess && !pagedContent.isNullOrBlank()) return Result.success(pagedContent)

        // 2. 老版本端点 GET /api/logs/{file}：一次性返回全文
        val legacy = runCatching {
            api.getLogDetailLegacy(
                auth = getAuthHeader(),
                file = finalFile,
                path = cleanedPath.ifEmpty { null }
            ).unwrapTo("读取历史日志失败") { it.data.orEmpty() }
        }.getOrElse { Result.failure(it) }
        val legacyContent = legacy.getOrNull()
        if (legacy.isSuccess && !legacyContent.isNullOrBlank()) return Result.success(legacyContent)

        // 3. 部分版本要求把相对目录一起放进 file
        if (cleanedPath.isNotEmpty()) {
            val combo = runCatching {
                api.getLogDetailLegacy(
                    auth = getAuthHeader(),
                    file = "$cleanedPath/$finalFile",
                    path = null
                ).unwrapTo("读取历史日志失败") { it.data.orEmpty() }
            }.getOrElse { Result.failure(it) }
            val comboContent = combo.getOrNull()
            if (combo.isSuccess && !comboContent.isNullOrBlank()) return Result.success(comboContent)
        }

        // 4. 纯数字（任务/实例 ID）走完整任务日志
        val numericId = QinglongApiHelpers.toId(finalFile) ?: QinglongApiHelpers.toId(file)
        if (numericId != null) {
            val cronRes = readFullLogByPages { offset, limit ->
                runCatching {
                    api.getCronLog(getAuthHeader(), numericId.toString(), offset = offset, limit = limit, tail = false)
                        .unwrap("读取任务日志失败")
                }.getOrElse { Result.failure(it) }
            }
            val cronContent = cronRes.getOrNull()
            if (cronRes.isSuccess && !cronContent.isNullOrBlank()) return Result.success(cronContent)
        }

        // 5. 兜底：沿用原读取逻辑（老面板上通常仍是全文）
        return getLogDetail(path, file)
    }

    // ---------------------------------------------------------------- 9.5 仪表盘

    // 真机取证（2026-10-26 log.log）：青龙官方（含 2.20.2）根本没有 /api/dashboard/* 模块。
    // 未知 API 路径会被青龙前端 SPA 兜底返回 index.html —— HTTP 200 + HTML，
    // 每次冷启动都白打 6 个请求再逐个失败。因此青龙侧直接跳过探测，
    // 永远走 /api/crons + /api/system 本地聚合，不再请求 dashboard 端点。
    private var dashboardEndpointsMissing = true

    /**
     * 聚合仪表盘数据。
     * 青龙的 overview/trend/top/labels 都是独立接口，这里并行拉取后合并；
     * 单个接口失败只丢掉那块数据，不让整页变空白。
     */
    override suspend fun getDashboard(): Result<PanelDashboard> = coroutineScope {
        ensureAuth()
        try {
            val overviewDef = if (dashboardEndpointsMissing) null else async {
                runCatching {
                    api.getDashboardOverview(getAuthHeader()).unwrap("获取概览失败").getOrNull()?.data
                }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            }
            val trendDef = if (dashboardEndpointsMissing) null else async {
                runCatching {
                    api.getDashboardTrend(getAuthHeader(), days = 14).unwrap("获取趋势失败").getOrNull()?.data
                }.getOrNull()
            }
            val topCountDef = if (dashboardEndpointsMissing) null else async {
                runCatching {
                    api.getDashboardTopCount(getAuthHeader()).unwrap("获取次数排行失败").getOrNull()?.data
                }.getOrNull()
            }
            val topTimeDef = if (dashboardEndpointsMissing) null else async {
                runCatching {
                    api.getDashboardTopTime(getAuthHeader()).unwrap("获取耗时排行失败").getOrNull()?.data
                }.getOrNull()
            }
            val labelsDef = if (dashboardEndpointsMissing) null else async {
                runCatching {
                    api.getDashboardLabels(getAuthHeader()).unwrap("获取标签统计失败").getOrNull()?.data
                }.getOrNull()
            }
            val systemDef = if (dashboardEndpointsMissing) null else async {
                runCatching {
                    api.getDashboardSystem(getAuthHeader()).unwrap("获取系统信息失败").getOrNull()?.data
                }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            }

            val overview = overviewDef?.await()
            val trend = trendDef?.await()
            val topCount = topCountDef?.await()
            val topTime = topTimeDef?.await()
            val labels = labelsDef?.await()
            var system = systemDef?.await()

            if (!dashboardEndpointsMissing &&
                overview == null && trend == null && topCount == null &&
                topTime == null && labels == null && system == null
            ) {
                dashboardEndpointsMissing = true
            }

            // 官方标准青龙回退：若 /api/dashboard/* 404（非标版本特性），自动通过 /api/system 与任务列表聚合真实数据
            var fallbackCrons: List<QlCronItem> = emptyList()
            if (overview == null || labels == null || topCount == null) {
                runCatching {
                    val cronsResp = api.getCrons(getAuthHeader()).unwrap("获取任务列表失败").getOrNull()
                    fallbackCrons = parseCronArray(cronsResp?.data)
                }
            }

            if (system == null) {
                runCatching {
                    system = api.getSystemInfo(getAuthHeader()).unwrap("获取系统信息失败").getOrNull()?.data
                        ?.takeIf { it.isJsonObject }?.asJsonObject
                }
            }

            fun com.google.gson.JsonObject?.intOf(key: String): Int? =
                this?.get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asNumber.toInt() }.getOrNull() }

            fun com.google.gson.JsonObject?.longOf(key: String): Long? =
                this?.get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asNumber.toLong() }.getOrNull() }

            fun com.google.gson.JsonObject?.strOf(key: String): String? =
                this?.get(key)?.takeIf { it.isJsonPrimitive }?.asString

            val totalTasks = overview.intOf("total") ?: if (fallbackCrons.isNotEmpty()) fallbackCrons.size else null
            val enabledTasks = overview.intOf("enabled") ?: if (fallbackCrons.isNotEmpty()) fallbackCrons.count { it.isDisabled == 0 } else null
            val disabledTasks = overview.intOf("disabled") ?: if (fallbackCrons.isNotEmpty()) fallbackCrons.count { it.isDisabled == 1 } else null
            val runningCount = if (fallbackCrons.isNotEmpty()) fallbackCrons.count { it.status == 0 } else 0

            val cpu = system?.let { s ->
                val load1 = s.getAsJsonArray("loadAvg")?.firstOrNull { it.isJsonPrimitive }
                    ?.let { runCatching { it.asNumber.toDouble() }.getOrNull() }
                    ?: s.get("cpu")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asNumber.toDouble() }.getOrNull() }
                    ?: 0.0
                val cpus = s.intOrNull("cpus") ?: 1
                if (load1 > 0) String.format(java.util.Locale.US, "%.1f%%", (load1 / cpus.coerceAtLeast(1)) * 100.0) else null
            }

            val fallbackLabelStats = if (labels == null && fallbackCrons.isNotEmpty()) {
                val lMap = mutableMapOf<String, Int>()
                fallbackCrons.forEach { c ->
                    c.labels?.forEach { l -> lMap[l] = (lMap[l] ?: 0) + 1 }
                }
                lMap.map { (k, v) -> LabelStat(k, v) }
            } else QinglongDashboardHelpers.parseLabelArray(labels)

            val parsedTopCount = QinglongDashboardHelpers.parseRankArray(topCount) { obj ->
                TaskRank(
                    rank = obj.get("rank")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                    name = obj.get("name")?.takeIf { !it.isJsonNull }?.asString ?: "未知任务",
                    value = "${obj.get("runCount")?.takeIf { !it.isJsonNull }?.asInt ?: 0} 次",
                    detail = "均耗 ${obj.get("avgTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0}ms · 成功率 ${obj.get("successRate")?.takeIf { !it.isJsonNull }?.asString ?: "-"}%"
                )
            }.ifEmpty {
                if (fallbackCrons.isNotEmpty()) {
                    fallbackCrons.filter { it.lastExecutionTimeLong > 0 }
                        .sortedByDescending { it.lastExecutionTimeLong }
                        .take(5)
                        .mapIndexed { idx, c ->
                            TaskRank(
                                rank = idx + 1,
                                name = c.name ?: "未命名任务",
                                value = if (c.lastRunningTimeLong > 0) "${c.lastRunningTimeLong}s" else "已调度",
                                detail = "规则: ${c.schedule ?: "-"}"
                            )
                        }
                } else emptyList()
            }

            Result.success(
                PanelDashboard(
                    totalTasks = totalTasks,
                    enabledTasks = enabledTasks,
                    disabledTasks = disabledTasks,
                    todayRuns = overview.longOf("todayRuns") ?: if (runningCount > 0) runningCount.toLong() else null,
                    todaySuccess = overview.longOf("todaySuccess"),
                    todayFail = overview.longOf("todayFail"),
                    successRate = overview.strOf("successRate"),
                    avgTimeMs = overview.longOf("avgTime"),
                    trend = QinglongDashboardHelpers.parseTrendArray(trend),
                    topByCount = parsedTopCount,
                    topByTime = QinglongDashboardHelpers.parseRankArray(topTime) { obj ->
                        TaskRank(
                            rank = obj.get("rank")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                            name = obj.get("name")?.takeIf { !it.isJsonNull }?.asString ?: "未知任务",
                            value = "${obj.get("avgTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0}ms",
                            detail = "峰值 ${obj.get("maxTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0}ms"
                        )
                    },
                    labelStats = fallbackLabelStats,
                    cpuUsage = cpu,
                    memUsage = system.strOf("memUsagePercent")?.let { "$it%" },
                    resourceDetail = buildMap {
                        system?.let { s ->
                            s.strOf("version")?.let { put("青龙内核", "v$it") }
                            s.strOf("platform")?.let { put("系统环境", it) }
                            s.intOf("cpus")?.let { put("CPU 核数", "$it") }
                            s.longOf("uptime")?.let { put("运行时长", QinglongApiHelpers.formatSeconds(it)) }
                            s.strOf("memUsagePercent")?.let { put("内存占用", "$it%") }
                        }
                    }
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---------------------------------------------------------------- 系统设置（青龙专有）

    /** 读取系统配置里的常用项。字段随版本变化，只按名字取需要的键。 */
    suspend fun fetchSystemSettings(): Result<Map<String, String>> {
        ensureAuth()
        return api.fetchSystemSettings(getAuthHeader())
    }

    /** 日志保留天数，null 表示不自动清理 */
    suspend fun saveLogRemoveFrequency(days: Int?): Result<Boolean> {
        ensureAuth()
        return api.saveLogRemoveFrequency(getAuthHeader(), days)
    }

    /** 任务并发数，null 表示不限制 */
    suspend fun saveCronConcurrency(count: Int?): Result<Boolean> {
        ensureAuth()
        return api.saveCronConcurrency(getAuthHeader(), count)
    }

    suspend fun sendTestNotify(title: String, content: String): Result<Boolean> {
        ensureAuth()
        return api.sendTestNotify(getAuthHeader(), title, content)
    }

    /** 修改配置后需重载才会对调度器生效 */
    suspend fun reloadSystem(type: String? = null): Result<Boolean> {
        ensureAuth()
        return api.reloadSystem(getAuthHeader(), type)
    }

    // ---------------------------------------------------------------- 工具



    // ---------- JsonObject 空安全取值 ----------
    // Gson 的 JsonNull 不是 null，而是单例对象；在它上面调 asString / asInt /
    // asLong / asDouble / asJsonArray 都会抛 UnsupportedOperationException。
    // 青龙部分版本与降级响应会出现字段为 null 的情况，必须先判 isJsonPrimitive。

    private fun com.google.gson.JsonObject?.strOrNull(key: String): String? =
        this?.get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun com.google.gson.JsonObject?.intOrNull(key: String): Int? =
        this?.get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asNumber.toInt() }.getOrNull() }

    private fun com.google.gson.JsonObject?.longOrNull(key: String): Long? =
        this?.get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asNumber.toLong() }.getOrNull() }

    private fun com.google.gson.JsonObject?.arrayFirstDouble(key: String): Double? =
        this?.get(key)?.takeIf { it.isJsonArray }?.asJsonArray
            ?.firstOrNull { it.isJsonPrimitive }
            ?.let { runCatching { it.asNumber.toDouble() }.getOrNull() }



}
