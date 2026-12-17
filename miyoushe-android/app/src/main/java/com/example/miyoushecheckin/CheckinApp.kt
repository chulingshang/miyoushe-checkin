package com.example.miyoushecheckin

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.miyoushecheckin.core.CredStore
import com.example.miyoushecheckin.core.Scheduler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 只观察系统任务，不启动保活服务。进程被系统唤醒时重新订阅。 */
class CheckinApp : Application() {
    private val channel = "auto_checkin_status"
    private val statusId = 2
    private val tasks by lazy {
        WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData(Scheduler.WORK_NAME)
    }

    override fun onCreate() {
        super.onCreate()
        tasks.observeForever { refreshStatus() }
    }

    fun refreshStatus() {
        val notifications = NotificationManagerCompat.from(this)
        val store = CredStore(this)
        val selected = games.filterKeys { enabled(it) }
        val plan = enabled("plan") && store.autoCheckin
        if (!enabled("enabled") || !store.isLoggedIn() || (!plan && !enabled("result") && selected.isEmpty())) {
            notifications.cancel(statusId)
            return
        }
        if (!notifications.areNotificationsEnabled()) return
        val work = tasks.value ?: return
        val running = work.any { it.state == WorkInfo.State.RUNNING }
        val next = work.filter { it.state == WorkInfo.State.ENQUEUED }
            .minOfOrNull { it.nextScheduleTimeMillis }
        val now = System.currentTimeMillis()
        val (state, detail) = when {
            running -> "正在签到" to "本次任务已开始，完成后将更新状态"
            next == null -> "未排程" to "点按打开应用，检查自动签到设置"
            next <= now -> "等待系统执行" to "已到计划时间，系统可能延迟执行"
            else -> "已排程" to "下次计划：${SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINA).format(Date(next))}"
        }
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (Build.VERSION.SDK_INT >= 26) {
            notifications.createNotificationChannel(NotificationChannel(channel, "自动签到状态", NotificationManager.IMPORTANCE_LOW))
        }
        val lines = mutableListOf<String>()
        if (plan) lines += detail
        val owner = store.uid
        if (enabled("result")) lines += options.getString("result/$owner", null) ?: "暂无签到结果"
        val records = getSharedPreferences("energy_records", MODE_PRIVATE)
        val clock = SimpleDateFormat("HH:mm", Locale.CHINA)
        for ((game, label) in selected) {
            val ids = records.getStringSet("$owner/$game/active", emptySet()).orEmpty().sorted()
            val values = ids.mapNotNull { id ->
                val key = "$owner/$game/$id"
                val saved = records.getLong("$key.time", 0)
                val n = records.getInt(key, -1)
                val cap = records.getInt("$key.max", 0)
                if (owner.isBlank() || saved <= 0 || n < 0 || cap <= 0) return@mapNotNull null
                val r = Recovery.at(game, n, cap, records.getLong("$key.recovery", -1), (now - saved) / 1000)
                val role = if (ids.size > 1) "尾号${id.takeLast(4)} " else ""
                val eta = if (r.left == 0L) "已满" else clock.format(Date(saved + ((now - saved) / 1000 + r.left) * 1000)) + " 回满"
                "$role${r.value}/$cap · $eta"
            }
            lines += "$label  " + values.joinToString("、").ifEmpty { "请先刷新体力页" }
        }
        val title = if (plan) "自动签到 · $state" else if (selected.isNotEmpty()) "体力估算" else "最近签到"
        val builder = NotificationCompat.Builder(this, channel)
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setSubText(if (selected.isEmpty()) null else "估算于 ${clock.format(Date(now))}")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(title).setContentText(lines.joinToString("  ·  "))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setSilent(true).setShowWhen(false).setPriority(NotificationCompat.PRIORITY_LOW)
        // 避免进程意外退出后长期显示“正在签到”。
        if (running) builder.setTimeoutAfter(10 * 60_000L)
        try {
            notifications.notify(statusId, builder.build())
        } catch (_: SecurityException) {
            // 发布前用户可能已撤销权限；不影响签到本身。
        }
    }
}
