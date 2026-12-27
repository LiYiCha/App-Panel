package com.panel.app.data.logger

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.File
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 调试事件的落盘存储（按天 JSONL）。
 *
 * - 每行一个完整 [DebugEvent]（Gson 序列化），响应体等大字段**不截断**；
 * - 崩溃同步写（进程死前最后机会），普通事件异步写；
 * - 目录沿用 `/sdcard/Android/media/<包名>/files/logs`，方便文件管理器直接浏览；
 * - 保留策略 7/30/90 天或永久，启动与修改设置时自动清理；
 * - 导出从磁盘完整读取，不依赖内存列表（内存里的大 body 会截断）。
 */
object LogStorage {

    private const val DIR_NAME = "logs"
    private const val FILE_PREFIX = "panel-debug-"
    private const val LEGACY_PREFIX = "panel-log-"
    private const val FILE_EXT = ".jsonl"
    private const val LEGACY_EXT = ".log"
    private const val MAX_TOTAL_BYTES = 100L * 1024 * 1024
    private const val PREFS_NAME = "panel_log_prefs"
    private const val KEY_RETENTION = "log_retention_days"

    /** 永久保留（不自动清理） */
    const val KEEP_FOREVER = -1

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PanelLogWriter").apply { isDaemon = true }
    }

    private val writeLock = Any()
    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val fullFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    private val gson: Gson = GsonBuilder().create()
    private val prettyGson: Gson = GsonBuilder().setPrettyPrinting().create()

    private var appContext: Context? = null

    /** 在 Application.onCreate 里调用一次 */
    fun init(context: Context) {
        appContext = context.applicationContext
        pruneExpired()
    }

    // ---------------------------------------------------------- 目录与文件

    fun logDir(): File {
        val ctx = appContext ?: return File(DIR_NAME)
        // 首选 App 自己的 media 目录：Android 11+ 上 Android/data 被隔离，
        // Android/media 无需授权即可被第三方文件管理器直接浏览
        @Suppress("DEPRECATION")
        val media = ctx.getExternalMediaDirs()?.firstOrNull()?.let { File(it, DIR_NAME) }
        if (media != null) return media
        val external = ctx.getExternalFilesDir(null)?.let { File(it, DIR_NAME) }
        return external ?: File(ctx.filesDir, DIR_NAME)
    }

    fun logDirPath(): String = logDir().absolutePath

    /** 今天这份日志的文件名，供"用文件管理器打开"兜底使用 */
    fun currentFileName(): String = FILE_PREFIX + today() + FILE_EXT

    private fun todayFile(): File = File(logDir(), currentFileName())

    private fun allLogFiles(): List<File> =
        logDir().listFiles()
            ?.filter {
                (it.name.startsWith(FILE_PREFIX) && it.name.endsWith(FILE_EXT)) ||
                    (it.name.startsWith(LEGACY_PREFIX) && it.name.endsWith(LEGACY_EXT))
            }
            ?.sortedByDescending { it.name } ?: emptyList()

    private fun pruneToSizeLimit() {
        var total = allLogFiles().sumOf { it.length() }
        if (total <= MAX_TOTAL_BYTES) return
        allLogFiles().sortedBy { it.name }.forEach { file ->
            if (total <= MAX_TOTAL_BYTES) return
            val length = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) total -= length
        }
    }

    // ---------------------------------------------------------- 保留天数

    fun retentionDays(): Int = prefs().getInt(KEY_RETENTION, 7)

    fun setRetentionDays(days: Int) {
        prefs().edit().putInt(KEY_RETENTION, days).apply()
        pruneExpired()
    }

    private fun prefs(): SharedPreferences =
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?: throw IllegalStateException("LogStorage 未初始化，请先调用 init(context)")

    /** 启动与修改保留天数时调用：删除超出保留期的日志文件 */
    fun pruneExpired() {
        val days = retentionDays()
        if (days == KEEP_FOREVER) {
            pruneToSizeLimit()
            return
        }
        val cutoff = System.currentTimeMillis() - days.toLong() * 24L * 3600L * 1000L
        allLogFiles().forEach { file ->
            val fileTime = parseFileDate(file.name) ?: file.lastModified()
            if (fileTime < cutoff) {
                runCatching { file.delete() }
            }
        }
        pruneToSizeLimit()
    }

    private fun parseFileDate(name: String): Long? = try {
        val raw = name
            .removePrefix(FILE_PREFIX).removePrefix(LEGACY_PREFIX)
            .removeSuffix(FILE_EXT).removeSuffix(LEGACY_EXT)
        synchronized(writeLock) { dayFormat.parse(raw)?.time }
    } catch (_: ParseException) {
        null
    } catch (_: Exception) {
        null
    }

    // ---------------------------------------------------------- 写入

    /** 普通事件：异步写，不阻塞调用线程 */
    fun appendAsync(event: DebugEvent) {
        ioExecutor.execute { appendSync(event) }
    }

    /**
     * 同步写盘。**崩溃处理器必须用这个**——进程随时会死，不能依赖异步队列。
     * 内部加锁，允许与 IO 线程并发调用。
     */
    fun appendSync(event: DebugEvent) {
        val file = todayFile()
        try {
            val line = gson.toJson(event)
            synchronized(writeLock) {
                file.parentFile?.let { if (!it.exists()) it.mkdirs() }
                file.appendText(line + "\n", Charsets.UTF_8)
            }
            if (file.length() > MAX_TOTAL_BYTES / 2) pruneToSizeLimit()
        } catch (_: Exception) {
            // 日志写失败绝不能反过来把 App 打崩
        }
    }

    private fun today(): String = synchronized(writeLock) { dayFormat.format(Date()) }

    fun now(): String = synchronized(writeLock) { fullFormat.format(Date()) }

    // ---------------------------------------------------------- 读取 / 导出

    /**
     * 冷启动回灌：只读最近一个日志文件尾部（默认 1MB / [maxEvents] 条），
     * 让控制台仍能看到上次会话末尾，尤其是崩溃记录。
     */
    fun readLatestEvents(maxEvents: Int = 30, maxBytes: Long = 1024 * 1024): List<DebugEvent> {
        val files = allLogFiles().filter { it.name.endsWith(FILE_EXT) }
        for (file in files) {
            if (!file.exists() || file.length() == 0L) continue
            try {
                val lines = ArrayDeque<String>(maxEvents)
                file.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
                    val skipBytes = (file.length() - maxBytes).coerceAtLeast(0)
                    if (skipBytes > 0) {
                        // 逐字符跳过，避免 InputStreamReader.skip 按字符数跳字节导致错位
                        var remaining = skipBytes
                        while (remaining > 0) {
                            val skipped = reader.skip(remaining)
                            if (skipped <= 0) break
                            remaining -= skipped
                        }
                        reader.readLine() // 丢弃可能被截断的第一行
                    }
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (line!!.isNotBlank()) {
                            if (lines.size >= maxEvents) lines.removeFirst()
                            lines.addLast(line!!)
                        }
                    }
                }
                val events = lines.mapNotNull { parseLine(it) }.sortedBy { it.timeMs }
                if (events.isNotEmpty()) return events
            } catch (_: Exception) {
                continue
            }
        }
        return emptyList()
    }

    /** 从磁盘读取全部日志（按时间升序），导出与完整查看使用 */
    fun readAllEvents(): List<DebugEvent> {
        val result = ArrayList<DebugEvent>()
        val files = allLogFiles()
            .filter { it.name.endsWith(FILE_EXT) }
            .sortedBy { it.name }
        for (file in files) {
            try {
                file.forEachLine(Charsets.UTF_8) { line ->
                    if (line.isNotBlank()) parseLine(line)?.let { result.add(it) }
                }
            } catch (_: Exception) {
                // 单个文件损坏不影响其它文件导出
            }
        }
        return result.sortedBy { it.timeMs }
    }

    private fun parseLine(line: String): DebugEvent? = try {
        val event = gson.fromJson(line, DebugEvent::class.java)
        @Suppress("SENSELESS_COMPARISON")
        if (event == null || event.category == null || event.timeMs <= 0L ||
            event.sessionId.isNullOrBlank()
        ) {
            null
        } else {
            event
        }
    } catch (_: Exception) {
        null
    }

    /** 文本导出格式（包含完整请求/响应体与堆栈） */
    fun exportAsText(events: List<DebugEvent>): String = buildString {
        append("Panel 调试日志导出 · ").append(now()).append('\n')
        append("共 ").append(events.size).append(" 条事件\n")
        append("============================================================\n")
        for (e in events) {
            append('\n')
            append(DebugFormat.dateTime(e.timeMs))
            append("  [").append(categoryLabel(e.category)).append(']')
            append("  [").append(e.level).append("]")
            if (e.tag.isNotBlank()) append("  [").append(e.tag).append(']')
            append('\n')
            append("会话: ").append(e.sessionId)
            append("  链路: ").append(e.traceId ?: "未关联操作")
            if (!e.screen.isNullOrBlank()) append("  页面: ").append(e.screen)
            if (!e.action.isNullOrBlank()) append("  操作: ").append(e.action)
            append('\n')
            if (e.category == DebugCategory.NETWORK) {
                append(e.method ?: "HTTP").append(' ').append(e.url ?: "")
                e.code?.let { append("\n状态码: ").append(it) }
                e.durationMs?.let { append("\n耗时: ").append(it).append("ms") }
                if (!e.requestBody.isNullOrBlank()) append("\n请求体:\n").append(e.requestBody)
                if (!e.responseBody.isNullOrBlank()) append("\n响应体:\n").append(e.responseBody)
            }
            if (e.message.isNotBlank()) append("\n消息: ").append(e.message)
            if (!e.error.isNullOrBlank()) append("\n异常: ").append(e.error)
            if (!e.stackTrace.isNullOrBlank()) append("\n堆栈:\n").append(e.stackTrace)
            if (e.meta.isNotEmpty()) {
                append("\n附加: ").append(e.meta.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
            append("\n------------------------------------------------------------\n")
        }
    }

    /** JSON 导出（完整事件结构） */
    fun exportAsJson(events: List<DebugEvent>): String = prettyGson.toJson(events)

    // ---------------------------------------------------------- 清理

    /** 清除全部日志：所有日志文件（含旧格式） */
    fun clearAll() {
        allLogFiles().forEach { runCatching { it.delete() } }
    }

    /**
     * 删除指定事件：按事件发生日期定位当天 JSONL，过滤对应 id 后原子重写。
     * 调用方需在 IO 线程执行。返回是否全部成功。
     */
    fun deleteEvents(events: List<DebugEvent>): Boolean {
        if (events.isEmpty()) return true
        var success = true
        val byFile = events.groupBy { File(logDir(), FILE_PREFIX + dayOf(it.timeMs) + FILE_EXT) }
        byFile.forEach { (file, list) ->
            if (!file.isFile) return@forEach
            try {
                val ids = list.map { it.id }.toSet()
                val kept = ArrayList<String>()
                file.forEachLine(Charsets.UTF_8) { line ->
                    if (line.isNotBlank()) {
                        val parsed = parseLine(line)
                        if (parsed == null || parsed.id !in ids) kept.add(line)
                    }
                }
                val content = buildString {
                    kept.forEach { append(it).append('\n') }
                }
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(content, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(content, Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (_: Exception) {
                success = false
            }
        }
        return success
    }

    private fun dayOf(timeMs: Long): String =
        synchronized(writeLock) { dayFormat.format(Date(timeMs)) }

    fun categoryLabel(category: DebugCategory): String = when (category) {
        DebugCategory.NETWORK -> "网络"
        DebugCategory.APP_EVENT -> "应用事件"
        DebugCategory.ERROR -> "异常"
        DebugCategory.CRASH -> "崩溃"
    }
}
