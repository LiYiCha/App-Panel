package com.panel.app.data.logger

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 调试事件分类：与调试控制台一级筛选一一对应 */
enum class DebugCategory {
    /** HTTP 请求/响应 */
    NETWORK,
    /** 应用事件：页面进入/离开、按钮操作、配置变更等 */
    APP_EVENT,
    /** 业务异常、运行错误 */
    ERROR,
    /** 未捕获崩溃（始终记录，不受任何开关影响） */
    CRASH
}

enum class DebugLevel { INFO, WARN, ERROR }

/**
 * 调试控制台的统一事件模型。
 *
 * 一次用户操作由 [traceId] 串成操作链路：操作本身、它触发的网络请求、
 * 页面变化与异常共享同一个 traceId；找不到来源操作的请求 traceId 为 null，
 * 控制台会明确标记为「未关联操作」。脚本 print/console.log 属于任务日志，
 * 不进入本模型。
 */
data class DebugEvent(
    val id: Long,
    val sessionId: String,
    val traceId: String?,
    val category: DebugCategory,
    val level: DebugLevel,
    val timeMs: Long,
    val screen: String? = null,
    val action: String? = null,
    val tag: String = "",
    val message: String = "",

    // 网络专用
    val method: String? = null,
    val url: String? = null,
    val code: Int? = null,
    val durationMs: Long? = null,
    val requestBody: String? = null,
    val responseBody: String? = null,
    val requestChars: Int = 0,
    val responseChars: Int = 0,

    // 异常专用
    val error: String? = null,
    val stackTrace: String? = null,

    val meta: Map<String, String> = emptyMap(),

    /** 相同错误短时间重复出现时的聚合次数（仅 UI 展示） */
    val repeatCount: Int = 1
) {
    val isError: Boolean
        get() = level == DebugLevel.ERROR || category == DebugCategory.ERROR || category == DebugCategory.CRASH

    /** 列表用的一行摘要 */
    fun summaryLine(): String {
        if (category == DebugCategory.NETWORK) {
            val path = url?.substringAfter("://")?.substringAfter('/') ?: message
            val codeText = code?.takeIf { it > 0 }?.let { " $it" } ?: ""
            val timeText = durationMs?.let { " ${it}ms" } ?: ""
            return "${method ?: "HTTP"}$codeText$timeText · $path"
        }
        return message.replace('\n', ' ').ifBlank { error?.replace('\n', ' ') ?: tag }
    }
}

/** 控制台展示用的时间格式（DateTimeFormatter 本身线程安全） */
object DebugFormat {
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    fun time(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(timeFormatter)

    fun dateTime(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(dateTimeFormatter)
}
