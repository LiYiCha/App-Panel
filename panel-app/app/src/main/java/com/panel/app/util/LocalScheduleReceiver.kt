package com.panel.app.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.panel.app.data.local.LocalScheduleStore
import com.panel.app.script.LocalScriptFeature
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    LocalScheduleManager.ACTION_FIRE ->
                        fire(app, intent.getStringExtra(LocalScheduleManager.EXTRA_SCRIPT))

                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED ->
                        LocalScheduleManager.rescheduleAll(app)
                }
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
}
