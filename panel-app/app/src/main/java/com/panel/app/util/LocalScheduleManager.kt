package com.panel.app.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.concurrent.ConcurrentHashMap
import android.net.Uri
import com.panel.app.data.local.LocalSchedule
import com.panel.app.data.local.LocalScheduleStore

/**
 * 本地脚本定时调度：用 AlarmManager 在 cron 计算出的时刻唤醒 [LocalScheduleReceiver]。
 * 最小精度为分钟级（CronNextRun 会丢弃秒域）。
 */
object LocalScheduleManager {

    const val ACTION_FIRE = "com.panel.app.action.LOCAL_SCHEDULE_FIRE"
    const val EXTRA_SCRIPT = "script_name"

    /** 用同一个 requestCode 覆盖旧的 PendingIntent，保证每个脚本只有一个待触发闹钟 */
    private const val REQUEST_OFFSET = 10_000
    private val requestCodes = ConcurrentHashMap<String, Int>()
    private val usedRequestCodes = mutableSetOf<Int>()

    fun scheduleNext(context: Context, schedule: LocalSchedule) {
        val app = context.applicationContext
        if (!schedule.enabled || schedule.cron.isBlank()) {
            cancel(app, schedule.scriptName)
            return
        }
        val next = CronNextRun.computeNextMillis(schedule.cron) ?: run {
            cancel(app, schedule.scriptName)
            return
        }
        val alarmManager = app.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(app, schedule.scriptName)

        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarmManager.canScheduleExactAlarms()
        if (canExact) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
        } else {
            // 未授予精确闹钟权限时降级：可能被系统延迟数分钟
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
        }
    }

    fun cancel(context: Context, scriptName: String) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java) ?: return
        alarmManager.cancel(pendingIntent(app, scriptName))
    }

    /** 开机或应用升级后重新注册全部启用中的计划（AlarmManager 闹钟在重启后会丢失） */
    fun rescheduleAll(context: Context) {
        val app = context.applicationContext
        val store = LocalScheduleStore(app)
        store.list().filter { it.enabled }.forEach { scheduleNext(app, it) }
    }

    private fun pendingIntent(context: Context, scriptName: String): PendingIntent {
        val intent = Intent(context, LocalScheduleReceiver::class.java).apply {
            action = ACTION_FIRE
            putExtra(EXTRA_SCRIPT, scriptName)
            data = Uri.parse("panelapp://local-script/${Uri.encode(scriptName)}")
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode(scriptName),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    @Synchronized
    private fun requestCode(scriptName: String): Int {
        requestCodes[scriptName]?.let { return it }
        var candidate = REQUEST_OFFSET + (scriptName.hashCode() and 0x3FFF)
        while (candidate in usedRequestCodes) candidate++
        usedRequestCodes += candidate
        requestCodes[scriptName] = candidate
        return candidate
    }
}
