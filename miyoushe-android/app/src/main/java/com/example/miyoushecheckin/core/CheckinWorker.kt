package com.example.miyoushecheckin.core

import com.example.miyoushecheckin.saveResult
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * 后台签到任务：由 Scheduler 安排的一次性任务，执行完自己排下一次。
 */
class CheckinWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = CredStore(ctx)

        // 关掉开关或没登录就不签，但仍然不打断排程（下面统一重排）
        val owner = store.uid
        val enabled = store.autoCheckin && store.isLoggedIn()
        var summary: CheckinRunner.Summary? = null

        if (enabled) {
            try {
                val client = MysClient().apply { loadCookies(store.cookies) }
                val api = MysApi(client)
                summary = CheckinRunner(api, store).run()

                // 写入签到日志，供日志页展示
                if (summary.ok) {
                    val logStore = LogStore(ctx)
                    logStore.repairCurrentMonth(summary.awardsByLabel)
                    val now = LogStore.nowTime()
                    val today = LogStore.today()
                    for (r in summary.results) {
                        if (r.signed) {
                            logStore.add(
                                LogStore.Entry(
                                    date = today,
                                    game = r.label,
                                    role = r.role.ifBlank { "未绑定" },
                                    reward = r.reward.ifBlank { RewardLogic.PENDING },
                                    time = now,
                                    totalDay = r.totalSignDay,
                                    source = r.rewardSource,
                                )
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                summary = CheckinRunner.Summary(false, emptyList(), "执行异常：${e.message}")
            }
        }

        // 关键：无论成功失败，只要开关还开着就排下一次，避免一次失败就永久停摆
        if (enabled && owner == store.uid) ctx.saveResult(owner, summary)
        if (store.autoCheckin) {
            Scheduler.schedule(ctx, store.signTime)
        }

        summary?.let { showNotification(ctx, it) }
        return Result.success()
    }

    private fun showNotification(ctx: Context, summary: CheckinRunner.Summary) {
        val channelId = "mys_checkin"
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "米游社签到", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }

        val signed = summary.results.count { it.signed }
        val title = when {
            !summary.ok -> "米游社签到失败"
            signed == 0 -> "米游社签到：无角色可签"
            else -> "米游社签到完成（$signed 个角色）"
        }
        val text = CheckinRunner.toText(summary).take(500)

        if (android.os.Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            val notif = NotificationCompat.Builder(ctx, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(ctx).notify(1, notif)
        }
    }
}
