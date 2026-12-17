package com.example.miyoushecheckin.core

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * 自动签到调度器。
 *
 * 用「一次性任务 + 执行完再排下一次」代替 PeriodicWork：
 * - PeriodicWork 的最小周期是 15 分钟，且受 Doze/省电策略影响会累积偏移，
 *   一次延迟之后所有后续执行都会永久错位。
 * - 一次性任务按绝对时间点计算下一次，
 *   即使这次延迟，下次仍会重新对齐到设定时刻。
 */
object Scheduler {

    internal const val WORK_NAME = "miyoushe_checkin_once"

    /** 排下一次签到。 */
    fun schedule(context: Context, time: String, replace: Boolean = true) {
        val target = nextRunAt(time)
        val delayMs = maxOf(0L, target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            - System.currentTimeMillis())

        val request = OneTimeWorkRequestBuilder<CheckinWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(WORK_NAME)
            .build()

        // REPLACE：重复调用不会堆积多个任务
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            // 点通知回到首页时不打断正在执行或延迟中的任务。
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request,
        )
    }

    /** 取消定时。 */
    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    /**
     * 计算下一次执行的绝对时间。
     * 今天该时刻还没到就是今天，否则明天。
     */
    fun nextRunAt(time: String): LocalDateTime {
        val parts = time.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 0
        val minute = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 5

        val now = LocalDateTime.now()
        val today = LocalDateTime.of(LocalDate.now(), LocalTime.of(hour, minute))
        return if (today.isAfter(now)) today else today.plusDays(1)
    }
}
