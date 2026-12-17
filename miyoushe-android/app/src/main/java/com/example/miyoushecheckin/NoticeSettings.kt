package com.example.miyoushecheckin

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.work.*
import com.example.miyoushecheckin.core.CheckinRunner
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val games = linkedMapOf("genshin" to "原神", "star_rail" to "星铁", "zzz" to "绝区零")
internal val Context.options get() = getSharedPreferences("status_notification", Context.MODE_PRIVATE)
internal fun Context.enabled(key: String) = options.getBoolean(key, key == "plan" || key == "enabled")
internal fun Context.saveResult(owner: String, summary: CheckinRunner.Summary?) {
    if (owner.isBlank()) return
    val signed = summary?.results.orEmpty().filter { it.signed }
    val text = when {
        summary?.ok != true -> "签到失败"
        signed.isEmpty() -> "没有已签到角色"
        else -> "已签：" + signed.map { games[it.game] ?: it.label }.distinct().joinToString("、")
    }
    options.edit().putString("result/$owner", SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date()) + "  " + text).apply()
}

class NoticeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main) {
        (applicationContext as CheckinApp).refreshStatus()
        Result.success()
    }
}

class NoticeSettings : AppCompatActivity() {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(30))
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(getColor(R.color.bg)); addView(box) })
        fun label(title: String, size: Int, color: Int = R.color.text2) = TextView(this).apply {
            text = title; textSize = size.toFloat(); setTextColor(getColor(color))
            setPadding(0, dp(12), 0, dp(10)); box.addView(this, -1, -2)
        }
        label("‹  返回首页", 16, R.color.primary).setOnClickListener { finish() }
        label("通知设置", 28, R.color.text).setTypeface(null, android.graphics.Typeface.BOLD)
        fun toggle(key: String, title: String) {
            val row = SwitchCompat(this).apply {
                text = title; textSize = 16f; setTextColor(getColor(R.color.text)); gravity = Gravity.CENTER_VERTICAL
                isChecked = this@NoticeSettings.enabled(key)
                setPadding(dp(14), 0, dp(14), 0); setBackgroundResource(R.drawable.bg_avatar)
                setOnCheckedChangeListener { _, on ->
                    options.edit().putBoolean(key, on).apply()
                    val work = WorkManager.getInstance(this@NoticeSettings)
                    if (this@NoticeSettings.enabled("enabled") && games.keys.any { this@NoticeSettings.enabled(it) }) {
                        work.enqueueUniquePeriodicWork("notice_estimate", ExistingPeriodicWorkPolicy.KEEP,
                            PeriodicWorkRequestBuilder<NoticeWorker>(15, TimeUnit.MINUTES).build())
                    } else work.cancelUniqueWork("notice_estimate")
                    (application as CheckinApp).refreshStatus()
                }
            }
            box.addView(row, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(6) })
        }
        toggle("enabled", "显示常驻通知")
        label("签到信息", 14, R.color.primary)
        toggle("plan", "运行状态与下次签到时间")
        toggle("result", "最近签到时间与已签游戏")
        label("体力估算", 14, R.color.primary)
        toggle("genshin", "原神 · 原粹树脂")
        toggle("star_rail", "星穹铁道 · 开拓力")
        toggle("zzz", "绝区零 · 电量")
        label("修改即时保存。关闭常驻通知不会关闭自动签到。\n\n请先在体力页同步一次。通知按自然恢复估算，后台约每 15 分钟更新，省电模式下可能延迟。游戏内消耗后请手动刷新。", 14)
        label("系统通知权限  ›", 16, R.color.primary).setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
        }
    }
    override fun onResume() { super.onResume(); (application as CheckinApp).refreshStatus() }
}
