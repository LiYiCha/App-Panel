package com.panel.app.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.panel.app.data.local.LocalScheduleStore
import com.panel.app.data.local.LocalTaskStore
import com.panel.app.script.LocalScriptFeature
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LocalScheduleEntryPoint {
    fun localScriptFeature(): LocalScriptFeature
}

/**
 * 本地定时任务的触发点：
 *  - 精确闹钟到点：执行脚本并预约下一次；
 *  - 开机 / 应用升级：AlarmManager 中的闹钟会丢失，重新注册全部计划。
 */
class LocalScheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeout(RECEIVER_TIMEOUT_MS) {
                    when (intent.action) {
                        LocalScheduleManager.ACTION_FIRE ->
                            fire(app, intent.getStringExtra(LocalScheduleManager.EXTRA_SCRIPT))

                        LocalTaskScheduler.ACTION_FIRE_TASK ->
                            fireTask(app, intent.getStringExtra(LocalTaskScheduler.EXTRA_TASK_ID))

                        Intent.ACTION_BOOT_COMPLETED,
                        Intent.ACTION_MY_PACKAGE_REPLACED -> {
                            LocalScheduleManager.rescheduleAll(app)
                            LocalTaskScheduler.rescheduleAll(app)
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                android.util.Log.e(TAG, "定时任务接收处理超时", e)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "定时任务接收处理失败", e)
            } finally {
                pending.finish()
            }
        }
    }

    private fun fire(app: Context, scriptName: String?) {
        if (scriptName.isNullOrBlank()) return
        val store = LocalScheduleStore(app)
        val schedule = store.get(scriptName) ?: return
        if (!schedule.enabled) return

        val feature = EntryPointAccessors
            .fromApplication(app, LocalScheduleEntryPoint::class.java)
            .localScriptFeature()

        if (!feature.scriptExists(scriptName)) {
            // 脚本已被删除，清理失效计划
            store.remove(scriptName)
            return
        }

        val result = feature.runScriptInBackground(scriptName)
        if (result.isSuccess) {
            store.markRun(scriptName, System.currentTimeMillis())
        }
        // 无论本次是否成功都预约下一次，避免一次失败后计划永久失效
        store.get(scriptName)?.let { LocalScheduleManager.scheduleNext(app, it) }
    }

    /** 任务定时触发：校验任务与脚本，执行后预约下一次 */
    private fun fireTask(app: Context, taskId: String?) {
        if (taskId.isNullOrBlank()) return
        val store = LocalTaskStore(app)
        val task = store.get(taskId) ?: return
        if (!task.enabled) return

        val feature = EntryPointAccessors
            .fromApplication(app, LocalScheduleEntryPoint::class.java)
            .localScriptFeature()

        if (!feature.taskExists(taskId)) {
            store.delete(taskId)
            return
        }

        feature.runTaskInBackground(taskId)
        store.get(taskId)?.let { LocalTaskScheduler.scheduleNext(app, it) }
    }

    companion object {
        private const val TAG = "LocalScheduleReceiver"
        private const val RECEIVER_TIMEOUT_MS = 8 * 60 * 1000L
    }
}
