package com.example.miyoushecheckin

import android.app.TimePickerDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.miyoushecheckin.core.CheckinRunner
import com.example.miyoushecheckin.core.CredStore
import com.example.miyoushecheckin.core.LogStore
import com.example.miyoushecheckin.core.MysApi
import com.example.miyoushecheckin.core.MysClient
import com.example.miyoushecheckin.core.RewardLogic
import com.example.miyoushecheckin.core.Scheduler
import com.example.miyoushecheckin.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: CredStore
    private lateinit var logStore: LogStore
    private lateinit var client: MysClient
    private lateinit var api: MysApi

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = CredStore(this)
        logStore = LogStore(this)
        client = MysClient().apply { loadCookies(store.cookies) }
        api = MysApi(client)

        setupTabs()
        setupListeners()
        switchTab(0)
        refreshAll()

        // 有新版本时展示更新公告（每个版本只弹一次）
        // 体力页顶部果冻按钮的圆环和粒子会画到按钮外，滚动容器和列表都不能裁剪
        binding.pageEnergy.clipChildren = false
        binding.energyList.clipChildren = false
        binding.root.post { Changelog.show(this) }
    }

    override fun onResume() {
        super.onResume()
        // 从登录页返回后刷新（顺带清理旧存档里的错误 cookie 镜像）
        client.loadCookies(store.cookies)
        refreshAll()
        if (binding.pageEnergy.visibility == View.VISIBLE) board.show(binding.energyList)
        // 每次回到前台校准排程：已登录且开着开关就必须有任务在排队
        if (store.autoCheckin && store.isLoggedIn()) {
            Scheduler.schedule(this, store.signTime, replace = false)
            requestStatusPermission()
        }
        (application as CheckinApp).refreshStatus()
    }

    private val notificationPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { allowed ->
        if (allowed) (application as CheckinApp).refreshStatus()
        else Toast.makeText(this, "自动签到不受影响，允许通知后可查看运行状态", Toast.LENGTH_LONG).show()
    }

    private fun requestStatusPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33 || !store.isLoggedIn()) return
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("status_notification", MODE_PRIVATE)
        if (prefs.getBoolean("requested", false)) return
        prefs.edit().putBoolean("requested", true).apply()
        notificationPermission.launch(permission)
    }

    private fun setupTabs() {
        binding.tabHome.setOnClickListener { switchTab(0) }
        binding.tabLogs.setOnClickListener { switchTab(1) }
        binding.tabEnergy.setOnClickListener { switchTab(2) }
    }

    private val board by lazy { EnergyBoard(this, stamina) }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 811 || requestCode == 812) {
            board.result(requestCode, resultCode)
            if (!binding.tabEnergy.isSelected) switchTab(2)
        }
    }

    override fun onStop() {
        board.hide()
        super.onStop()
    }

    private fun switchTab(index: Int) {
        val isHome = index == 0
        val energy = index == 2
        binding.pageEnergy.visibility = if (energy) View.VISIBLE else View.GONE
        binding.tabEnergy.isSelected = energy
        binding.tabEnergyIcon.setBackgroundResource(if (energy) R.drawable.bg_tab_ico_on else android.R.color.transparent)
        binding.tabEnergyIcon.imageTintList = ColorStateList.valueOf(getColor(if (energy) R.color.on else R.color.text))
        binding.tabEnergyText.setTextColor(getColor(if (energy) R.color.primary else R.color.muted))
        binding.pageHome.visibility = if (isHome) View.VISIBLE else View.GONE
        binding.pageLogs.visibility = if (index == 1) View.VISIBLE else View.GONE
        if (energy) board.show(binding.energyList) else board.hide()

        binding.tabHomeIco.setBackgroundResource(if (isHome) R.drawable.bg_tab_ico_on else android.R.color.transparent)
        binding.tabLogsIco.setBackgroundResource(if (index == 1) R.drawable.bg_tab_ico_on else android.R.color.transparent)
        binding.tabHomeText.setTextColor(getColor(if (isHome) R.color.primary else R.color.muted))
        binding.tabLogsText.setTextColor(getColor(if (index == 1) R.color.primary else R.color.muted))

        // 选中态黄底上用黑图标，未选中黑底上用白图标
        binding.tabHomeIcon.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (isHome) R.color.on else R.color.text)
        )
        binding.tabLogsIcon.imageTintList = ColorStateList.valueOf(
            getColor(if (index == 1) R.color.on else R.color.text)
        )
    }

    private fun setupListeners() {
        binding.btnAddAccount.setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        binding.accActive.setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        binding.btnNotice.setOnClickListener { startActivity(Intent(this, NoticeSettings::class.java)) }
        binding.btnRefresh.setOnClickListener { doCheckin() }
        binding.btnManualCheckin.setOnClickListener { doCheckin() }
binding.btnEditTime.setOnClickListener { pickTime() }
binding.tvAutoState.setOnClickListener { toggleAuto() }
        binding.btnPermGuide.setOnClickListener {
            startActivity(Intent(this, PermGuideActivity::class.java))
        }
    }

    private fun refreshAll() {
        updateAccountRow()
        fetchNickname()
        renderGames()
        updateTimeCard()
        renderLogs()
    }

    private fun updateAccountRow() {
        binding.tvAccName.text = displayName()
        binding.tvAutoSub.text = if (store.uid.isNotBlank())
            "账号ID ${store.uid} · ${MysApi.GAMES.size} 个游戏"
        else "全部账号 · ${MysApi.GAMES.size} 个游戏"
    }

    /** 首页显示账号主人：昵称优先，没有则账号ID，不再写死开发者名字。 */
    private fun displayName(): String = when {
        store.uid.isNotBlank() && store.nickname.isNotBlank() && store.nicknameUid == store.uid -> store.nickname
        store.uid.isNotBlank() -> "账号 ${store.uid}"
        store.isLoggedIn() -> "已登录"
        else -> "未登录"
    }

    private var fetchingNickname = false

    /** 旧登录态没存过昵称：补取一次社区资料；失败就保持账号ID显示。 */
    private fun fetchNickname() {
        val uid = store.uid
        if (uid.isBlank() || !store.isLoggedIn() || fetchingNickname) return
        if (store.nickname.isNotBlank() && store.nicknameUid == uid) return
        fetchingNickname = true
        lifecycleScope.launch {
            val nick = withContext(Dispatchers.IO) {
                runCatching { api.accountNickname(store.deviceId, uid) }.getOrDefault("")
            }
            fetchingNickname = false
            if (nick.isNotBlank() && store.uid == uid) {
                store.nickname = nick
                store.nicknameUid = uid
                updateAccountRow()
                renderLogs()
            }
        }
    }

    /** 渲染 4 个游戏的签到状态。 */
    private val stamina by lazy { Stamina(this, store) }

    private fun renderGames() {
        binding.gameList.removeAllViews()
        val todayEntries = logStore.todayEntries()
        var signedCount = 0

        for (game in MysApi.GAMES) {
            val entry = todayEntries.firstOrNull { it.game == game.label }
            val signed = entry != null
            if (signed) signedCount++

            val item = layoutInflater.inflate(R.layout.item_game, binding.gameList, false)
            val tile = item.findViewById<View>(R.id.tile)
            val ivIcon = item.findViewById<ImageView>(R.id.ivIcon)
            val tvName = item.findViewById<TextView>(R.id.tvName)
            val tvMeta = item.findViewById<TextView>(R.id.tvMeta)
            val tvState = item.findViewById<TextView>(R.id.tvState)

            tvName.text = game.label
            ivIcon.setImageResource(iconFor(game.key))
            tile.setBackgroundResource(tileFor(game.key))

            if (signed) {
                tvMeta.text = "${entry!!.role} · 累计 ${entry.totalDay} 天"
                tvState.text = "已签到"
                tvState.setBackgroundResource(R.drawable.bg_chip_lime)
                tvState.setTextColor(ContextCompat.getColor(this, R.color.on))
            } else {
                tvMeta.text = if (store.isLoggedIn()) "今日未签到" else "请先登录"
                tvState.text = "待签到"
                tvState.setBackgroundResource(R.drawable.bg_chip_ghost)
                tvState.setTextColor(ContextCompat.getColor(this, R.color.muted))
                tvName.alpha = 0.7f
            }

            // 4 个游戏均分卡片高度，避免底部留大片空白
            binding.gameList.addView(
                item,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ),
            )
        }

        binding.tvGameCount.text = "$signedCount / ${MysApi.GAMES.size}"
        binding.tvTodaySummary.text = "$signedCount / ${MysApi.GAMES.size} 个游戏已完成"

        // 主卡上的游戏小标签
        binding.chipRow.removeAllViews()
        for (game in MysApi.GAMES) {
            val signed = todayEntries.any { it.game == game.label }
            if (!signed) continue
            val chip = TextView(this)
            chip.text = shortName(game.key)
            chip.textSize = 12f
            chip.setTextColor(ContextCompat.getColor(this, R.color.primary))
            chip.setBackgroundResource(R.drawable.bg_chip)
            chip.setPadding(dp(8), dp(3), dp(8), dp(3))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(5)
            chip.layoutParams = lp
            binding.chipRow.addView(chip)
        }
    }

    private fun updateTimeCard() {
        binding.tvSignTime.text = store.signTime
        val on = store.autoCheckin
        binding.tvAutoState.text = if (on) "已开启" else "开启"
        binding.tvAutoState.setBackgroundResource(
            if (on) R.drawable.bg_chip_yellow else R.drawable.bg_chip_ghost
        )
        binding.tvAutoState.setTextColor(
            ContextCompat.getColor(this, if (on) R.color.on else R.color.muted)
        )
    }

    /** 点击「修改」选择签到时间。 */
    /** 切换自动签到开关。 */
    private fun toggleAuto() {
        if (!store.isLoggedIn()) {
            Toast.makeText(this, "请先登录米游社", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, LoginActivity::class.java))
            return
        }
        val next = !store.autoCheckin
        store.autoCheckin = next
        if (next) {
            requestStatusPermission()
            Scheduler.schedule(this, store.signTime)
            Toast.makeText(this, "已开启，每天 ${store.signTime} 自动签到", Toast.LENGTH_SHORT).show()
        } else {
            Scheduler.cancel(this)
            Toast.makeText(this, "已关闭自动签到", Toast.LENGTH_SHORT).show()
        }
        updateTimeCard()
    }
    private fun pickTime() {
        val parts = store.signTime.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: 8
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 5
        TimePickerDialog(this, { _, h, m ->
            val t = String.format("%02d:%02d", h, m)
            store.signTime = t
            store.autoCheckin = true
            requestStatusPermission()
            Scheduler.schedule(this, t)
            updateTimeCard()
            Toast.makeText(this, "已设置每天 $t 自动签到", Toast.LENGTH_SHORT).show()
        }, hour, minute, true).show()
    }

    /** 执行签到并写入日志。 */
    private fun doCheckin() {
        if (!store.isLoggedIn()) {
            Toast.makeText(this, "请先登录米游社", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, LoginActivity::class.java))
            return
        }
        lifecycleScope.launch {
            binding.btnRefresh.isEnabled = false
            binding.btnManualCheckin.isEnabled = false
            val owner = store.uid
            val result = withContext(Dispatchers.IO) {
                runCatching { CheckinRunner(api, store).run() }
            }
            if (owner == store.uid) {
                saveResult(owner, result.getOrNull())
                (application as CheckinApp).refreshStatus()
            }
            binding.btnRefresh.isEnabled = true
            binding.btnManualCheckin.isEnabled = true

            result.onSuccess { summary ->
                if (!summary.ok) {
                    showResultDialog(summary)
                    return@onSuccess
                }
                // 写入日志：真实响应奖励优先，查表推算不覆盖已确认的奖励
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
                renderGames()
                renderLogs()
                showResultDialog(summary)
            }.onFailure { e ->
                Toast.makeText(this@MainActivity, "签到异常：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 渲染日志（按日期分组）。 */
    private fun renderLogs() {
        binding.logList.removeAllViews()
        val entries = logStore.all()

        binding.tvMonthCount.text = logStore.monthCount().toString()
        binding.tvMonthTitle.text = "本月已领 ${logStore.monthCount()} 次"
        val byGame = logStore.monthByGame()
        binding.tvMonthSub.text = if (byGame.isEmpty()) "暂无记录"
        else byGame.entries.joinToString(" · ") { "${shortName2(it.key)} ${it.value} 次" }
        binding.tvStreak.text = "连续 ${logStore.streak()} 天"
        binding.tvLogMonth.text =
            "${displayName()} · ${java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1} 月"

        binding.tvLogEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        val grouped = entries.groupBy { it.date }
        for ((date, list) in grouped) {
            val dayView = layoutInflater.inflate(R.layout.item_log_day, binding.logList, false)
            val tvDay = dayView.findViewById<TextView>(R.id.tvDay)
            val tvDate = dayView.findViewById<TextView>(R.id.tvDate)
            val tvTodayTag = dayView.findViewById<TextView>(R.id.tvTodayTag)
            val items = dayView.findViewById<LinearLayout>(R.id.items)

            tvDay.text = LogStore.dayLabel(date)
            tvDate.text = LogStore.prettyDate(date)
            tvTodayTag.visibility = if (date == LogStore.today()) View.VISIBLE else View.GONE

            for ((idx, e) in list.withIndex()) {
                val row = layoutInflater.inflate(R.layout.item_log, items, false)
                row.findViewById<ImageView>(R.id.ivIcon).setImageResource(iconForLabel(e.game))
                row.findViewById<View>(R.id.tile).setBackgroundResource(tileForLabel(e.game))
                row.findViewById<TextView>(R.id.tvGame).text = e.game
                row.findViewById<TextView>(R.id.tvTime).text = "${e.role} · ${e.time}"
                row.findViewById<TextView>(R.id.tvGain).text = e.reward
                row.findViewById<TextView>(R.id.tvTotal).text =
                    if (e.totalDay > 0) "累计 ${e.totalDay} 天" else "已领取"
                if (idx > 0) {
                    val divider = View(this)
                    divider.setBackgroundColor(ContextCompat.getColor(this, R.color.line2))
                    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                    divider.layoutParams = lp
                    items.addView(divider)
                }
                items.addView(row)
            }

            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = dp(16)
            dayView.layoutParams = lp
            binding.logList.addView(dayView)
        }
    }

    // --- 资源映射 ---

    private fun iconFor(key: String): Int = when (key) {
        "genshin" -> R.drawable.ic_genshin
        "star_rail" -> R.drawable.ic_starrail
        "zzz" -> R.drawable.ic_zzz
        else -> R.drawable.ic_honkai
    }

    private fun tileFor(key: String): Int = when (key) {
        "genshin" -> R.drawable.bg_tile_yellow
        "star_rail" -> R.drawable.bg_tile_violet
        "zzz" -> R.drawable.bg_tile_cyan
        else -> R.drawable.bg_tile
    }

    private fun iconForLabel(label: String): Int = when {
        label.contains("原神") -> R.drawable.ic_genshin
        label.contains("星穹") || label.contains("星铁") -> R.drawable.ic_starrail
        label.contains("绝区零") -> R.drawable.ic_zzz
        else -> R.drawable.ic_honkai
    }

    private fun tileForLabel(label: String): Int = when {
        label.contains("原神") -> R.drawable.bg_tile_yellow
        label.contains("星穹") || label.contains("星铁") -> R.drawable.bg_tile_violet
        label.contains("绝区零") -> R.drawable.bg_tile_cyan
        else -> R.drawable.bg_tile
    }

    private fun shortName(key: String): String = when (key) {
        "genshin" -> "原神"
        "star_rail" -> "星铁"
        "zzz" -> "绝区零"
        else -> "崩坏3"
    }

    private fun shortName2(label: String): String = when {
        label.contains("原神") -> "原神"
        label.contains("星穹") -> "星铁"
        label.contains("绝区零") -> "绝区零"
        else -> "崩坏3"
    }

    /** 显示签到结果详情（每个游戏一条，失败原因也列出来）。 */
    private fun showResultDialog(summary: CheckinRunner.Summary) {
        val signed = summary.results.count { it.signed }
        val total = summary.results.size
        val text = buildString {
            if (!summary.ok) {
                append(summary.error ?: "签到失败")
            } else {
                append("已签到 $signed / $total\n\n")
                for (r in summary.results) {
                    append("· ").append(r.label)
                    if (r.role.isNotBlank()) append("（").append(r.role).append("）")
                    append("\n    ").append(r.message)
                    if (r.signed && r.reward.isNotBlank()) append(" · ").append(r.reward)
                    if (r.signed && r.totalSignDay > 0) append(" · 累计 ").append(r.totalSignDay).append(" 天")
                    append("\n")
                }
                // 全部失败时附上 cookie 诊断
                if (signed == 0) {
                    val raw = store.cookies
                    val names = raw.split(";")
                        .map { it.substringBefore("=").trim() }
                        .filter { it.isNotBlank() }
                    append("\n———— 诊断 ————\n")
                    append("cookie：")
                    if (names.isEmpty()) {
                        append("空（请重新扫码登录）")
                    } else {
                        append("${names.size} 项 / ${raw.length} 字符\n")
                        append(names.joinToString(", "))
                    }
                    append("\n关键字段：")
                    append("cookie_token=").append(if (raw.contains("cookie_token=")) "有" else "无")
                    append(" v2=").append(if (raw.contains("cookie_token_v2=")) "有" else "无")
                    append(" ltoken=").append(if (raw.contains("ltoken=")) "有" else "无")
                    append("\n账号ID：").append(store.uid.ifBlank { "空" })
                }
            }
        }
        AlertDialog.Builder(this)
            .setTitle("签到结果")
            .setMessage(text.trimEnd())
            .setPositiveButton("好", null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
