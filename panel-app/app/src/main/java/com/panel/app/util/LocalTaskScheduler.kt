package com.panel.app.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.concurrent.ConcurrentHashMap
import android.net.Uri
import com.panel.app.data.local.LocalTask
import com.panel.app.data.local.LocalTaskStore

/**
 * 本地任务定时调度：按任务 ID 注册 AlarmManager 闹钟，
 * 到点唤醒 LocalScheduleReceiver 执行任务并预约下一次。
 */
object LocalTaskScheduler {

    const val ACTION_FIRE_TASK = "com.panel.app.action.LOCAL_TASK_FIRE"
    const val EXTRA_TASK_ID = "task_id"

    private const val REQUEST_OFFSET = 20_000
    private val requestCodes = ConcurrentHashMap<String, Int>()
    private val usedRequestCodes = mutableSetOf<Int>()

    fun scheduleNext(context: Context, task: LocalTask) {
        val app = context.applicationContext
        if (!task.enabled || task.cron.isBlank()) {
            cancel(app, task.id)
            return
        }
        val next = CronNextRun.computeNextMillis(task.cron) ?: run {
            cancel(app, task.id)
            return
        }
        val alarmManager = app.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(app, task.id)
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarmManager.canScheduleExactAlarms()
        if (canExact) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
        }
    }

    fun cancel(context: Context, taskId: String) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java) ?: return
        alarmManager.cancel(pendingIntent(app, taskId))
    }

    /** 开机或应用升级后重新注册全部启用中的任务 */
    fun rescheduleAll(context: Context) {
        val app = context.applicationContext
        LocalTaskStore(app).list().filter { it.enabled }.forEach { scheduleNext(app, it) }
    }

    private fun pendingIntent(context: Context, taskId: String): PendingIntent {
        val intent = Intent(context, LocalScheduleReceiver::class.java).apply {
            action = ACTION_FIRE_TASK
            putExtra(EXTRA_TASK_ID, taskId)
            data = Uri.parse("panelapp://local-task/${Uri.encode(taskId)}")
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode(taskId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    @Synchronized
    private fun requestCode(taskId: String): Int {
        requestCodes[taskId]?.let { return it }
        var candidate = REQUEST_OFFSET + (taskId.hashCode() and 0x3FFF)
        while (candidate in usedRequestCodes) candidate++
        usedRequestCodes += candidate
        requestCodes[taskId] = candidate
        return candidate
    }
}
