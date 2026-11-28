package com.panel.app.data.local

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** 单个本地脚本的定时计划；每个脚本至多一条 */
data class LocalSchedule(
    val scriptName: String,
    val cron: String,
    val enabled: Boolean = false,
    val lastRunAt: Long = 0L
)

/**
 * 本地脚本定时计划的持久化（SharedPreferences + JSON）。
 * 计划数据不含敏感信息，量级很小，同步读写足够。
 */
class LocalScheduleStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("local_schedules", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val listType = object : TypeToken<List<LocalSchedule>>() {}.type

    fun list(): List<LocalSchedule> = synchronized(LOCK) {
        runCatching {
            prefs.getString(KEY, null)?.let { gson.fromJson<List<LocalSchedule>>(it, listType) }
        }.getOrNull().orEmpty()
    }

    fun get(scriptName: String): LocalSchedule? = list().firstOrNull { it.scriptName == scriptName }

    fun save(schedule: LocalSchedule) = synchronized(LOCK) {
        val updated = readLocked().filterNot { it.scriptName == schedule.scriptName } + schedule
        writeLocked(updated)
    }

    fun remove(scriptName: String) = synchronized(LOCK) {
        writeLocked(readLocked().filterNot { it.scriptName == scriptName })
    }

    fun markRun(scriptName: String, at: Long) = synchronized(LOCK) {
        writeLocked(readLocked().map {
            if (it.scriptName == scriptName) it.copy(lastRunAt = at) else it
        })
    }

    private fun readLocked(): List<LocalSchedule> = runCatching {
        prefs.getString(KEY, null)?.let { gson.fromJson<List<LocalSchedule>>(it, listType) }
    }.getOrNull().orEmpty()

    private fun writeLocked(list: List<LocalSchedule>) {
        prefs.edit().putString(KEY, gson.toJson(list)).apply()
    }

    companion object {
        private const val KEY = "schedules_v1"
        private val LOCK = Any()
    }
}
