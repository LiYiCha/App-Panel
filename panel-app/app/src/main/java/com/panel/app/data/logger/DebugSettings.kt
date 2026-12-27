package com.panel.app.data.logger

import android.content.Context
import android.content.SharedPreferences

/**
 * 调试记录开关（全部持久化，各自独立生效）。
 *
 * 「调试记录总开关」沿用开发者模式（MainViewModel 的 is_dev_mode），
 * 这里只管理分类级开关与容量参数；崩溃不受任何开关影响。
 */
object DebugSettings {
    private const val PREFS_NAME = "panel_debug_prefs"
    private const val KEY_NETWORK = "record_network"
    private const val KEY_BODIES = "record_bodies"
    private const val KEY_APP_EVENTS = "record_app_events"
    private const val KEY_ERRORS = "record_errors"
    private const val KEY_SLOW_MS = "slow_threshold_ms"
    private const val KEY_MEMORY_LIMIT = "memory_limit"
    private const val KEY_CONFIRM_DELETE = "confirm_delete_log"
    private const val KEY_VIEW_MODE = "log_view_mode"
    private const val KEY_REDACT_SCRIPT_SECRETS = "redact_script_secrets"

    const val DEFAULT_SLOW_MS = 1000L
    const val DEFAULT_MEMORY_LIMIT = 2000

    const val VIEW_TIMELINE = "TIMELINE"
    const val VIEW_CHAIN = "CHAIN"

    @Volatile
    var networkEnabled: Boolean = true
        private set

    /** 关闭后网络事件只记方法与状态码，不保存请求/响应体 */
    @Volatile
    var bodiesEnabled: Boolean = true
        private set

    @Volatile
    var appEventsEnabled: Boolean = true
        private set

    @Volatile
    var errorsEnabled: Boolean = true
        private set

    @Volatile
    var slowThresholdMs: Long = DEFAULT_SLOW_MS
        private set

    @Volatile
    var memoryLimit: Int = DEFAULT_MEMORY_LIMIT
        private set

    /** 右滑删除日志前是否二次确认（可在删除弹窗勾选“不再询问”关闭） */
    @Volatile
    var confirmDeleteEnabled: Boolean = true
        private set

    /** 日志列表视图：时间线 / 操作链路 */
    @Volatile
    var viewMode: String = VIEW_TIMELINE
        private set

    @Volatile
    var redactScriptSecrets: Boolean = true
        private set

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val p = prefs ?: return
        networkEnabled = p.getBoolean(KEY_NETWORK, true)
        bodiesEnabled = p.getBoolean(KEY_BODIES, true)
        appEventsEnabled = p.getBoolean(KEY_APP_EVENTS, true)
        errorsEnabled = p.getBoolean(KEY_ERRORS, true)
        slowThresholdMs = p.getLong(KEY_SLOW_MS, DEFAULT_SLOW_MS)
        memoryLimit = p.getInt(KEY_MEMORY_LIMIT, DEFAULT_MEMORY_LIMIT)
        confirmDeleteEnabled = p.getBoolean(KEY_CONFIRM_DELETE, true)
        viewMode = p.getString(KEY_VIEW_MODE, VIEW_TIMELINE) ?: VIEW_TIMELINE
        redactScriptSecrets = p.getBoolean(KEY_REDACT_SCRIPT_SECRETS, true)
    }

    fun setNetworkEnabled(value: Boolean) {
        networkEnabled = value
        prefs?.edit()?.putBoolean(KEY_NETWORK, value)?.apply()
    }

    fun setBodiesEnabled(value: Boolean) {
        bodiesEnabled = value
        prefs?.edit()?.putBoolean(KEY_BODIES, value)?.apply()
    }

    fun setAppEventsEnabled(value: Boolean) {
        appEventsEnabled = value
        prefs?.edit()?.putBoolean(KEY_APP_EVENTS, value)?.apply()
    }

    fun setErrorsEnabled(value: Boolean) {
        errorsEnabled = value
        prefs?.edit()?.putBoolean(KEY_ERRORS, value)?.apply()
    }

    fun setSlowThresholdMs(value: Long) {
        slowThresholdMs = value
        prefs?.edit()?.putLong(KEY_SLOW_MS, value)?.apply()
    }

    fun setMemoryLimit(value: Int) {
        memoryLimit = value.coerceIn(200, 5000)
        prefs?.edit()?.putInt(KEY_MEMORY_LIMIT, memoryLimit)?.apply()
    }

    fun setConfirmDeleteEnabled(value: Boolean) {
        confirmDeleteEnabled = value
        prefs?.edit()?.putBoolean(KEY_CONFIRM_DELETE, value)?.apply()
    }

    fun setViewMode(value: String) {
        viewMode = if (value == VIEW_CHAIN) VIEW_CHAIN else VIEW_TIMELINE
        prefs?.edit()?.putString(KEY_VIEW_MODE, viewMode)?.apply()
    }

    fun setRedactScriptSecrets(value: Boolean) {
        redactScriptSecrets = value
        prefs?.edit()?.putBoolean(KEY_REDACT_SCRIPT_SECRETS, value)?.apply()
    }

    fun scriptSecretRedactionNotice(): String =
        if (redactScriptSecrets) "脚本输出中的 Secret 默认脱敏" else "已关闭脚本 Secret 脱敏，日志可能包含敏感值"
}
