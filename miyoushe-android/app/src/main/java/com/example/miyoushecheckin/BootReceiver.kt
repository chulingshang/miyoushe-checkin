package com.example.miyoushecheckin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.miyoushecheckin.core.CredStore
import com.example.miyoushecheckin.core.Scheduler

/**
 * 开机后重排自动签到任务。
 *
 * WorkManager 的任务在大多数机型上能跨重启保留，但省电策略激进的厂商
 * （小米/华为/OPPO/vivo 等）会清掉，这里在开机时补一次排程。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != "android.intent.action.QUICKBOOT_POWERON" &&
            intent.action != "android.intent.action.LOCKED_BOOT_COMPLETED"
        ) {
            return
        }
        val store = CredStore(context)
        if (store.autoCheckin && store.isLoggedIn()) {
            Scheduler.schedule(context, store.signTime)
        }
    }
}
