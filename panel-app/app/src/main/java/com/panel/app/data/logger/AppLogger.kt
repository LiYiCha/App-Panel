package com.panel.app.data.logger

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * 兼容旧调用方的等级枚举。新代码请直接使用 [DebugLevel]。
 */
enum class LogLevel {
    INFO,
    HTTP_OK,
    HTTP_ERR,
    WARN,
    ERROR
}

/**
 * 调试控制台的事件总线。
 *
 * 核心概念是「操作链路」：用户操作开始时创建 traceId，该操作触发的
 * 网络请求、应用事件、异常都携带同一个 traceId，控制台按链路聚合展示。
 * 找不到来源操作的请求 traceId 为空，UI 标记「未关联操作」。
 *
 * ### 线程安全（曾经的直接闪退根因，不能改）
 * [events] 是 Compose 的 `mutableStateListOf`，**只能在主线程修改**；
 * 网络拦截器跑在 OkHttp 线程且可能并发，所以列表写入一律 post 回主线程，
 * 自增 [idSequence] 保证 LazyColumn key 唯一。时间格式化只在 IO 线程的
 * SimpleDateFormat 上同步调用。
 */
object AppLogger {
    /** 单条事件内存版的正文/大字段上限，超出截断；磁盘保存完整内容 */
    private const val MAX_MESSAGE_CHARS = 2000
    private const val MAX_BODY_CHARS = 4000
    private const val MAX_STACK_CHARS = 12000

    /** 操作链路活跃窗口：期间发起的请求归入该链路，超过后请求标记未关联 */
    private const val TRACE_WINDOW_MS = 15_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val idSequence = AtomicLong(0)

    /** 调试记录总开关（沿用开发者模式）；关闭后只记录崩溃 */
    @Volatile
    var isDevModeEnabled: Boolean = false

    /** UI 只读；写入全部经 [appendOnMain] 收敛到主线程 */
    val events = mutableStateListOf<DebugEvent>()

    /**
     * 事件列表版本号：每次追加/清空都自增。
     * 内存满额后覆盖旧事件时列表 size 不变，UI 的 remember 必须以它作为 key
     * 才能感知内容变化。
     */
    val revision = androidx.compose.runtime.mutableIntStateOf(0)

    /** 本次 App 会话标识与启动时间（概览统计当前会话） */
    @Volatile
    var sessionId: String = ""
        private set

    @Volatile
    var sessionStartMs: Long = 0L
        private set

    /** 当前页面（由导航监听维护），供操作与网络事件补充上下文 */
    @Volatile
    var currentScreen: String? = null
        private set

    @Volatile
    private var activeTraceId: String? = null

    @Volatile
    private var activeTraceAt: Long = 0L

    private var prefs: android.content.SharedPreferences? = null

    /** Application.onCreate 里调用一次：初始化开关/落盘，并回灌上次会话尾部 */
    fun init(context: Context) {
        prefs = context.getSharedPreferences("app_logger_caps", Context.MODE_PRIVATE)
        DebugSettings.init(context)
        LogStorage.init(context)
        sessionStartMs = System.currentTimeMillis()
        sessionId = "s-" + SimpleDateFormat("yyMMdd-HHmmss", Locale.US).format(Date(sessionStartMs))
        // 回灌上次会话日志尾部（尤其崩溃），不再重复落盘
        val tail = runCatching { LogStorage.readLatestEvents() }.getOrNull() ?: return
        val restored = tail.mapNotNull { ev ->
            runCatching {
                val withId = ev.copy(id = idSequence.incrementAndGet())
                events.add(withId.toMemoryEntry())
                withId
            }.getOrNull()
        }
        // 给控制台一个提示：上次会话的末尾仍在
        if (restored.isNotEmpty()) {
            revision.intValue++
            appendOnMain(
                newEvent(
                    category = DebugCategory.APP_EVENT,
                    level = DebugLevel.INFO,
                    tag = "Session",
                    message = "已恢复上次会话最后 ${restored.size} 条记录（含崩溃）"
                ),
                persist = false
            )
        }
    }

    // ---------------------------------------------------------- 会话 / 链路

    /**
     * 开始一次用户操作链路并返回 traceId。
     * 页面操作埋点统一调用它；即使应用事件开关关闭，traceId 仍会生效，
     * 保证网络请求能追溯到操作（只是看不到操作标题事件）。
     */
    fun beginTrace(action: String, meta: Map<String, String> = emptyMap()): String {
        val traceId = "t-" + idSequence.incrementAndGet()
        activeTraceId = traceId
        activeTraceAt = System.currentTimeMillis()
        if (shouldRecord(DebugCategory.APP_EVENT)) {
            append(
                newEvent(
                    category = DebugCategory.APP_EVENT,
                    level = DebugLevel.INFO,
                    traceId = traceId,
                    action = action,
                    tag = "操作",
                    message = action,
                    meta = meta
                )
            )
        }
        return traceId
    }

    /** 当前活跃链路的 traceId；过期或不存在时返回 null（UI 显示未关联操作） */
    fun currentTraceId(): String? {
        val id = activeTraceId ?: return null
        if (System.currentTimeMillis() - activeTraceAt > TRACE_WINDOW_MS) {
            activeTraceId = null
            return null
        }
        return id
    }

    /** 导航监听调用：页面变化时创建「进入页面」链路，并更新后续事件上下文 */
    fun onScreenChanged(screenLabel: String, routeKey: String) {
        if (currentScreen == screenLabel && activeTraceId != null) return
        currentScreen = screenLabel
        beginTrace("进入 $screenLabel", mapOf("route" to routeKey))
    }

    // ---------------------------------------------------------- 对外记录 API

    /** 旧 API：按 [LogLevel] 记录应用事件/异常，保持既有调用方无需改动 */
    fun log(level: LogLevel, tag: String, message: String, error: String? = null) {
        when (level) {
            LogLevel.ERROR -> error(tag, message, error)
            LogLevel.WARN -> {
                if (shouldRecord(DebugCategory.APP_EVENT)) {
                    append(
                        newEvent(
                            category = DebugCategory.APP_EVENT,
                            level = DebugLevel.WARN,
                            tag = tag,
                            message = message,
                            error = error
                        )
                    )
                }
            }
            else -> {
                if (shouldRecord(DebugCategory.APP_EVENT)) {
                    append(
                        newEvent(
                            category = DebugCategory.APP_EVENT,
                            level = DebugLevel.INFO,
                            tag = tag,
                            message = message
                        )
                    )
                }
            }
        }
    }

    /** 应用事件：页面、按钮、配置变更、导入导出等 */
    fun appEvent(
        tag: String,
        message: String,
        level: DebugLevel = DebugLevel.INFO,
        action: String? = null,
        traceId: String? = currentTraceId(),
        meta: Map<String, String> = emptyMap()
    ) {
        if (!shouldRecord(DebugCategory.APP_EVENT)) return
        append(
            newEvent(
                category = DebugCategory.APP_EVENT,
                level = level,
                traceId = traceId,
                action = action,
                tag = tag,
                message = message,
                meta = meta
            )
        )
    }

    /** 业务异常/运行错误（非崩溃） */
    fun error(
        tag: String,
        message: String,
        error: String? = null,
        stackTrace: String? = null,
        traceId: String? = currentTraceId()
    ) {
        if (!shouldRecord(DebugCategory.ERROR)) return
        append(
            newEvent(
                category = DebugCategory.ERROR,
                level = DebugLevel.ERROR,
                traceId = traceId,
                tag = tag,
                message = message,
                error = error,
                stackTrace = stackTrace
            )
        )
    }

    fun httpDetailed(
        method: String,
        url: String,
        code: Int,
        durationMs: Long,
        requestBody: String? = null,
        responseBody: String? = null,
        error: String? = null,
        forceError: Boolean = false,
        traceId: String? = currentTraceId(),
        requestChars: Int = requestBody?.length ?: 0,
        responseChars: Int = responseBody?.length ?: 0
    ) {
        if (!shouldRecord(DebugCategory.NETWORK)) return
        // 200 但响应体是 HTML 兜底页（如老版本青龙对未实现接口返回 SPA）也判为错误
        val isFailure = error != null || forceError || code !in 200..299
        val summary = "[$method] $code (${durationMs}ms) $url"
        append(
            newEvent(
                category = DebugCategory.NETWORK,
                level = if (isFailure) DebugLevel.ERROR else DebugLevel.INFO,
                traceId = traceId,
                tag = "HTTP",
                message = summary,
                method = method,
                url = url,
                code = code,
                durationMs = durationMs,
                requestBody = if (DebugSettings.bodiesEnabled) requestBody else null,
                responseBody = if (DebugSettings.bodiesEnabled) responseBody else null,
                requestChars = if (DebugSettings.bodiesEnabled) requestChars else 0,
                responseChars = if (DebugSettings.bodiesEnabled) responseChars else 0,
                error = error
            )
        )
    }

    /**
     * 崩溃专用：**不走总开关、不走主线程队列，同步落盘**。
     * 崩溃线程不是主线程时，post 到主线程的任务根本来不及执行进程就没了。
     */
    fun recordCrash(thread: Thread, throwable: Throwable) {
        val event = newEvent(
            category = DebugCategory.CRASH,
            level = DebugLevel.ERROR,
            traceId = currentTraceId(),
            tag = "CRASH_GUARD",
            message = "未捕获异常 线程[${thread.name}]: ${throwable.message ?: throwable.javaClass.simpleName}",
            error = throwable.message,
            stackTrace = android.util.Log.getStackTraceString(throwable)
        )
        // 第一优先级：同步写文件（完整内容），进程死前必须落盘
        runCatching { LogStorage.appendSync(event) }
        // 第二优先级：如果主线程还活着（后台线程崩溃），让控制台立刻可见
        if (isMainThread()) {
            appendOnMain(event, persist = false)
        } else {
            mainHandler.post { appendOnMain(event, persist = false) }
        }
    }

    /**
     * 周期性统计专用：同 key 同内容**每个自然日只记录一条**，内容变化当天允许更新，
     * 跨天后重新记录。用于 QL_CAPS 等能力统计，避免每次进页面/重启都刷一条。
     */
    fun logOncePerDay(level: LogLevel, tag: String, key: String, message: String) {
        val p = prefs ?: return
        if (!shouldRecord(DebugCategory.APP_EVENT) && level != LogLevel.ERROR) return
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val sig = "$today|$message"
        if ((p.getString("once_$key", null)) == sig) return
        log(level, tag, message)
        p.edit().putString("once_$key", sig).apply()
    }

    fun clear() {
        if (isMainThread()) {
            events.clear()
            revision.intValue++
        } else {
            mainHandler.post {
                events.clear()
                revision.intValue++
            }
        }
    }

    /** 删除指定事件（调试控制台右滑删除）：仅内存；磁盘由 [LogStorage.deleteEvents] 同步处理 */
    fun removeEvents(ids: Set<Long>) {
        if (ids.isEmpty()) return
        if (isMainThread()) {
            removeEventsOnMain(ids)
        } else {
            mainHandler.post { removeEventsOnMain(ids) }
        }
    }

    private fun removeEventsOnMain(ids: Set<Long>) {
        if (events.removeAll { it.id in ids }) {
            revision.intValue++
        }
    }

    // ---------------------------------------------------------- 内部实现

    private fun shouldRecord(category: DebugCategory): Boolean {
        if (category == DebugCategory.CRASH) return true
        if (!isDevModeEnabled) return false
        return when (category) {
            DebugCategory.NETWORK -> DebugSettings.networkEnabled
            DebugCategory.APP_EVENT -> DebugSettings.appEventsEnabled
            DebugCategory.ERROR -> DebugSettings.errorsEnabled
            DebugCategory.CRASH -> true
        }
    }

    private fun newEvent(
        category: DebugCategory,
        level: DebugLevel,
        traceId: String? = currentTraceId(),
        action: String? = null,
        tag: String,
        message: String,
        error: String? = null,
        stackTrace: String? = null,
        method: String? = null,
        url: String? = null,
        code: Int? = null,
        durationMs: Long? = null,
        requestBody: String? = null,
        responseBody: String? = null,
        requestChars: Int = 0,
        responseChars: Int = 0,
        meta: Map<String, String> = emptyMap()
    ): DebugEvent = DebugEvent(
        id = idSequence.incrementAndGet(),
        sessionId = sessionId,
        traceId = traceId,
        category = category,
        level = level,
        timeMs = System.currentTimeMillis(),
        screen = currentScreen,
        action = action,
        tag = tag,
        message = message,
        method = method,
        url = url,
        code = code,
        durationMs = durationMs,
        requestBody = requestBody,
        responseBody = responseBody,
        requestChars = requestChars,
        responseChars = responseChars,
        error = error,
        stackTrace = stackTrace,
        meta = meta
    )

    private fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    private fun append(entry: DebugEvent) {
        if (isMainThread()) {
            appendOnMain(entry)
        } else {
            // 后台线程（OkHttp 调度线程）只负责投递，绝不直接改快照状态
            mainHandler.post { appendOnMain(entry) }
        }
    }

    private fun appendOnMain(entry: DebugEvent, persist: Boolean = true) {
        // 普通异常去重：无链路的相同错误短时间重复出现时聚合，避免刷屏。
        // 网络事件与崩溃不聚合，保证链路完整。
        if (entry.category == DebugCategory.ERROR && entry.traceId == null && events.isNotEmpty()) {
            val existingIndex = events.indexOfLast {
                it.category == DebugCategory.ERROR &&
                    it.traceId == null &&
                    it.tag == entry.tag &&
                    it.message == entry.message &&
                    it.error == entry.error
            }
            if (existingIndex != -1) {
                val existing = events[existingIndex]
                events[existingIndex] = existing.copy(
                    timeMs = entry.timeMs,
                    repeatCount = existing.repeatCount + 1
                )
                revision.intValue++
                return
            }
        }

        // 1. 完整内容写文件（不截断，保证可追溯）
        if (persist) LogStorage.appendAsync(entry)
        // 2. 截断后加入内存列表（防止 OOM，UI 只看摘要）
        val memoryEntry = entry.toMemoryEntry()
        val limit = DebugSettings.memoryLimit
        while (events.size >= limit) {
            events.removeAt(0)
        }
        events.add(memoryEntry)
        revision.intValue++
    }

    /**
     * 生成内存版条目：超长字段截断，避免内存里 2000 条大响应吃光内存。
     * 完整内容仍保留在 [LogStorage] 的文件中。
     */
    private fun DebugEvent.toMemoryEntry(): DebugEvent = copy(
        message = message.truncate(MAX_MESSAGE_CHARS),
        requestBody = requestBody?.truncate(MAX_BODY_CHARS),
        responseBody = responseBody?.truncate(MAX_BODY_CHARS),
        error = error?.truncate(MAX_BODY_CHARS),
        stackTrace = stackTrace?.truncate(MAX_STACK_CHARS)
    )

    /** 超长文本截断，避免单条事件吃掉太多内存 */
    private fun String.truncate(max: Int): String =
        if (length <= max) this else substring(0, max) + "…(完整内容见日志文件)"
}
