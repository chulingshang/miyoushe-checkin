package com.example.miyoushecheckin

import android.os.SystemClock
import android.widget.*
import android.view.*
import android.graphics.drawable.GradientDrawable
import androidx.viewpager.widget.ViewPager
import androidx.viewpager.widget.PagerAdapter
import androidx.lifecycle.lifecycleScope
import com.example.miyoushecheckin.core.*
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

internal data class Energy(val current: Int, val limit: Int, val seconds: Long?) {
    fun remaining(elapsed: Long): String {
        if (current >= limit) return "已回满"
        val left = (seconds ?: return "回满时间未知") - elapsed
        if (left <= 0) return "预计已回满，重新打开可核实"
        return String.format(Locale.ROOT, "%02d:%02d:%02d 后回满", left / 3600, left / 60 % 60, left % 60)
    }

    companion object {
        fun parse(key: String, data: JSONObject): Energy {
            val energy = data.optJSONObject("energy")
            val (current, max, seconds) = when (key) {
                "genshin" -> Triple(data.getInt("current_resin"), data.getInt("max_resin"), data.optLong("resin_recovery_time", -1))
                "star_rail" -> Triple(data.getInt("current_stamina"), data.getInt("max_stamina"), data.optLong("stamina_recover_time", -1))
                "zzz" -> {
                    val p = requireNotNull(energy).getJSONObject("progress")
                    Triple(p.getInt("current"), p.getInt("max"), energy.optLong("restore", -1))
                }
                else -> error("unsupported")
            }
            require(current >= 0 && max > 0)
            return Energy(current, max, seconds.takeIf { it in 1..604800L })
        }
    }
}

internal class Stamina(private val screen: MainActivity, private val store: CredStore) {
    private val http = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS).build()
    private var last = -30000L
    private var ticker: Job? = null
    private var query: Job? = null
    private var owner: String? = null
    private val clocks = mutableListOf<() -> Unit>()
    private val records = screen.getSharedPreferences("energy_records", 0)
    private fun editRecord(key: String, title: String, render: () -> Unit) {
        fun number(label: String) = EditText(screen).apply {
            hint = label; inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(5))
        }
        val current = number("当前值")
        val limit = number("上限")
        records.getInt("$key.max",0).takeIf { it > 0 }?.let { limit.setText(it.toString()) }
        val form = column().apply { setPadding(dp(24),dp(8),dp(24),0); addView(current); addView(limit) }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(screen).setTitle("记录$title").setView(form)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).show()
        dialog.getButton(-1).setOnClickListener {
            val n = current.text.toString().toIntOrNull()
            val max = limit.text.toString().toIntOrNull()
            if (max == null || max <= 0) limit.error = "请输入有效上限"
            else if (n == null || n !in 0..max) current.error = "请输入 0 到 $max 之间的数值"
            else { remember(key,n,max,true); render(); dialog.dismiss() }
        }
    }
    private fun remember(key: String,n: Int,max: Int,manual: Boolean) {
        records.edit().putInt(key,n).putInt("$key.max",max).putBoolean("$key.manual",manual)
            .putLong("$key.time",System.currentTimeMillis()).apply()
    }

    private class Rejected(val code: Int) : Exception() {
        override val message: String get() = when (code) {
            -100, 10001, -111 -> "登录已失效，请重新扫码"
            10102, 10104 -> "请在米游社检查实时便笺是否开启及角色权限"
            1034, 10035 -> "请查看米游社验证提示"
            10041 -> "暂未取得便笺数据"
            5003 -> "米游社暂未提供便笺数据"
            403 -> "访问被拒绝"
            429, 10101, -110, 1028 -> "请求频繁，请稍后再试"
            else -> "查询失败（$code）"
        }
    }

    private fun read(url: okhttp3.HttpUrl, session: String, device: String, note: Boolean): JSONObject {
        val t = System.currentTimeMillis() / 1000
        val r = kotlin.random.Random.nextInt(100001, 200001)
        val signature = if (note) {
            val hash = DsSigner.md5("salt=xV8v4Qu54lUKrEYFZkJhB8cuOh9Asafs&t=$t&r=$r&b=&q=${url.encodedQuery}")
            "$t,$r,$hash"
        } else DsSigner.ds1()
        val origin = if (note && !url.encodedPath.contains("zzz")) "https://webstatic.mihoyo.com" else "https://act.mihoyo.com"
        val request = Request.Builder().url(url).header("Cookie", session).header("DS", signature)
            .header("User-Agent", MysClient.UA).header("x-rpc-device_id", device)
            .header("x-rpc-client_type", "5").header("x-rpc-app_version", DsSigner.APP_VERSION)
            .header("x-rpc-platform", "android").header("X-Requested-With", "com.mihoyo.hyperion")
            .header("Origin", origin).header("Referer", "$origin/").build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Rejected(response.code)
            val json = JSONObject(response.body!!.string())
            val code = json.getInt("retcode")
            if (code != 0) throw Rejected(code)
            json.getJSONObject("data")
        }
    }

    private fun dp(n: Int) = (n * screen.resources.displayMetrics.density + .5f).toInt()
    private fun text(s: String, size: Int, color: Int = R.color.text) = TextView(screen).apply {
        text = s; textSize = size.toFloat(); setTextColor(screen.getColor(color))
        if (size >= 16) setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun column() = LinearLayout(screen).apply { orientation = LinearLayout.VERTICAL }
    private fun action(s: String, click: () -> Unit) = text(s, 14, R.color.primary).apply {
        gravity = Gravity.CENTER; minHeight = dp(46); setPadding(dp(12),0,dp(12),0)
        setBackgroundResource(R.drawable.bg_btn_ghost); isFocusable = true; setOnClickListener { click() }
    }
    fun hide() {
        ticker?.cancel(); query?.cancel()
    }
    fun show(root: LinearLayout) {
        if (owner != store.uid || !store.isLoggedIn() || root.childCount == 0) {
            hide()
            if (owner != store.uid || root.childCount == 0) last = -30000L
            owner = store.uid
            refresh(root)
        }
        if (ticker?.isActive != true) ticker = screen.lifecycleScope.launch {
            while (isActive) { clocks.forEach { it() }; delay(5000) }
        }
    }
    private fun refresh(root: LinearLayout) {
        val now = SystemClock.elapsedRealtime()
        android.util.Log.e("MYS","refresh enter active=${query?.isActive} last=$last")
        if (query?.isActive == true) { android.util.Log.e("MYS","refresh skip: query active"); return }
        if (now - last < 30000L) {
            android.util.Log.e("MYS","refresh throttle ${(30999 - (now-last))/1000}s"); Toast.makeText(screen, "请在 ${(30999 - (now-last))/1000} 秒后刷新", Toast.LENGTH_SHORT).show(); return
        }
        clocks.clear(); root.removeAllViews()
        val top = LinearLayout(screen)
        top.addView(text("体力", 25), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(action("便笺") { screen.startActivity(android.content.Intent(screen, NoteWebActivity::class.java)) })
        top.addView(action("刷新") { refresh(root) }); root.addView(top)
        val status = text("正在查询绑定角色…", 13, R.color.text2).apply { setPadding(0,dp(10),0,dp(12)) }
        root.addView(status)
        if (!store.isLoggedIn()) {
            status.text = "请先登录米游社"
            root.addView(action("去登录") { screen.startActivity(android.content.Intent(screen, LoginActivity::class.java)) }); return
        }
        last = now
        val raw = store.cookies
        val session = MysClient().apply { loadCookies(raw) }.cookies.split(';').map { it.trim() }
            .filter { it.substringBefore('=') in setOf("ltuid", "ltuid_v2", "ltmid_v2", "account_id", "account_id_v2", "account_mid_v2", "ltoken", "ltoken_v2", "cookie_token", "cookie_token_v2", "mid") }.joinToString("; ")
        val device = store.deviceId
        query = screen.lifecycleScope.launch {
            var count = 0
            var stage = "角色列表"
            try {
                val groups = mutableListOf<Pair<MysApi.Game,List<JSONObject>>>()
                for (game in MysApi.GAMES.filter { it.key in listOf("genshin", "star_rail", "zzz") }) {
                    stage = "${game.label} · 绑定角色"
                    val binding = "${MysClient.TAKUMI}/binding/api/getUserGameRolesByCookie".toHttpUrl().newBuilder()
                        .addQueryParameter("game_biz", game.biz).build()
                    val arr = try { withContext(Dispatchers.IO) { read(binding, session, device, false) }.optJSONArray("list") }
                        catch (e: Rejected) {
                            // -100 / 10101 表示网页会话（cookie_token）失效：签到不可用，
                            // 但只要还有 App 会话 stoken，实时体力照常能取
                            if (e.code in listOf(-100, 10101)) { null }
                            else if (e.code in listOf(-1002, 1016)) null
                            else throw e
                        }
                    if (arr != null && arr.length() > 0) groups.add(game to (0 until arr.length()).map { arr.getJSONObject(it) })
                }
                if (raw != store.cookies) return@launch
                // aapi/widget/v2 只返回账号级数据，不带角色 UID；多 UID 时不能复制给每张角色卡。
                val genshinRoles = groups.firstOrNull { it.first.key == "genshin" }?.second.orEmpty()
                if (genshinRoles.size > 1) {
                    for (role in genshinRoles) {
                        val key = "${store.uid}/genshin/${role.getString("game_uid")}"
                        if (!records.getBoolean("$key.manual", false)) {
                            records.edit().remove(key).remove("$key.max").remove("$key.manual").remove("$key.time").apply()
                        }
                    }
                }
                // 角色列表拿不到、但有 stoken 时，仍然用便笺接口出一张原神卡：
                // aapi/widget/v2 直接按账号返回，不需要 uid/server
                // aapi/widget/v2 直接按账号返回，不需要 uid/server
                if (store.hasStoken() && groups.none { it.first.key == "genshin" }) {
                    val g = MysApi.GAMES.first { it.key == "genshin" }
                    val stub = JSONObject().put("game_uid", "").put("region", "").put("nickname", "实时便笺")
                    groups.add(0, g to listOf(stub))
                }
                val account = store.uid
                val jobs = mutableListOf<suspend () -> Unit>()
                for ((game,roles) in groups) {
                    val (title,path,color) = when(game.key) {
                        "genshin" -> Triple("原粹树脂", "/game_record/app/genshin/api/dailyNote", R.color.primary)
                        "star_rail" -> Triple("开拓力", "/game_record/app/hkrpg/api/note", R.color.lime)
                        else -> Triple("电量", "/event/game_record_zzz/api/zzz/note", R.color.cyan)
                    }
                    val pages = roles.mapIndexed { i, role ->
                        val uid = role.getString("game_uid")
                        val card = column().apply {
                            setBackgroundResource(R.drawable.bg_card); setPadding(dp(16),dp(10),dp(16),dp(10))
                        }
                        val head = LinearLayout(screen)
                        head.addView(text(game.label, 17), LinearLayout.LayoutParams(0,-2,1f))
                        if (roles.size > 1) head.addView(text("‹  ${i+1} / ${roles.size}  ›", 14, color))
                        card.addView(head)
                        card.addView(text("${role.optString("nickname")}  ·  UID $uid",12,R.color.text2).apply { isSingleLine = true })
                        val value = text(title,22,color); card.addView(value)
                        val bar = ProgressBar(screen,null,android.R.attr.progressBarStyleHorizontal).apply {
                            progressTintList = android.content.res.ColorStateList.valueOf(screen.getColor(color))
                        }
                        card.addView(bar,-1,dp(12))
                        val clock = text("待查询",14); card.addView(clock)
                        val key = "$account/${game.key}/$uid"
                        fun fallback() {
                            val n = records.getInt(key,-1)
                            val max = records.getInt("$key.max",0)
                            if (n >= 0 && max > 0) {
                                value.text = "$title   $n / $max"
                                bar.max = max; bar.progress = n; bar.visibility = View.VISIBLE
                                val source = if (records.getBoolean("$key.manual",false)) "手动记录" else "上次读取"
                                clock.text = source + " · " + SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(Date(records.getLong("$key.time",0)))
                            } else {
                                value.text = "$title   —"; bar.visibility = View.INVISIBLE; clock.text = "暂无数据"
                            }
                        }
                        val record = action("记录") { editRecord(key,title) { fallback() } }
                        head.addView(record)
                        fallback()
                        jobs.add {
                            stage = "${game.label} · 实时便笺"
                            record.isEnabled = false
                            val url = "https://api-takumi-record.mihoyo.com$path".toHttpUrl().newBuilder()
                                .addQueryParameter("role_id", uid).addQueryParameter("server", role.getString("region")).build()
                            try {
                                // 桌面组件接口不带角色 UID，只能用于单角色原神账号。
                                // 多角色时改查带 role_id 的 dailyNote，且只接受角色级响应。
                                val viaWidget = game.key == "genshin" && store.hasStoken() && roles.size == 1
                                val roleSession = if (game.key == "genshin" && store.hasStoken()) {
                                    "$session; mid=${store.stokenMid}; stoken=${store.stoken}"
                                } else session
                                val e = withContext(Dispatchers.IO) {
                                    if (viaWidget) {
                                        val res = MysApi(MysClient())
                                            .genshinWidget(device, store.stokenMid, store.stoken)
                                        val code = res.optInt("retcode", -1)
                                        if (code != 0) throw Rejected(code)
                                        val data = res.optJSONObject("data") ?: throw Rejected(-1)
                                        Energy.parse("genshin", data)
                                    } else {
                                        Energy.parse(game.key, read(url, roleSession, device, true))
                                    }
                                }
                                ensureActive()
                                if (account != store.uid) throw CancellationException()
                                remember(key,e.current,e.limit,false)
                                record.visibility = View.GONE
                                val start = SystemClock.elapsedRealtime()
                                value.text = "$title   ${e.current} / ${e.limit}"
                                bar.max = e.limit; bar.progress = e.current; bar.visibility = View.VISIBLE
                                val update: () -> Unit = { clock.text = e.remaining((SystemClock.elapsedRealtime()-start)/1000) }
                                update(); clocks.add(update); count++
                            } catch (e: Rejected) {
                                fallback()
                                if (e.code !in listOf(5003,10041,10102,10104)) throw e
                            } catch (e: CancellationException) { clock.text = "查询已暂停"; throw e }
                            catch (_: Exception) { fallback() }
                            finally { record.isEnabled = true }
                            Unit
                        }
                        card
                    }
                    stack(root,pages,color)
                }
                if (jobs.isEmpty()) { status.text = "没有绑定支持体力查询的角色"; return@launch }
                for (fetch in jobs) {
                    ensureActive(); if (raw != store.cookies) return@launch
                    status.text = "正在读取实时便笺…"; fetch()
                }
                status.text = "${SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())} 查询  ·  同步 $count / ${jobs.size}"
            } catch (e: CancellationException) { status.text = "查询已暂停，点刷新继续"; throw e }
            catch (e: Rejected) {
                status.text = if (e.code in listOf(-100,10001,-111)) "请重新登录" else "暂时无法同步"
            } catch (_: Exception) { status.text = "$stage：暂时无法读取，请稍后刷新" }

        }
    }

    private fun stack(root: LinearLayout, pages: List<LinearLayout>, color: Int) {
        val frame = FrameLayout(screen)
        val multi = pages.size > 1
        if (multi) frame.addView(View(screen).apply { setBackgroundResource(R.drawable.bg_card_soft) },
            FrameLayout.LayoutParams(-1,-1).apply { setMargins(dp(10),dp(6),0,0) })
        val pager = object : FrameLayout(screen) {
            private var index = 0
            private var downX = 0f
            private var downY = 0f
            private val slop = ViewConfiguration.get(context).scaledTouchSlop
            private var dragging = false
            private var moving = false
            private fun offset(step: Int) = (index + step + pages.size) % pages.size
            init { addView(pages.first(), -1, -1) }
            private fun slide(dx: Float) {
                val next = pages[offset(if (dx < 0) 1 else -1)]
                if (childCount > 1 && getChildAt(1) !== next) removeViewAt(1)
                if (next.parent == null) addView(next, -1, -1)
                pages[index].translationX = dx
                next.translationX = dx + if (dx < 0) width else -width
            }
            fun advance(step: Int, commit: Boolean = true) {
                if (!multi || moving || width == 0) return
                val old = pages[index]
                val next = pages[offset(step)]
                if (childCount == 1) {
                    addView(next, -1, -1)
                    next.translationX = step * width.toFloat()
                }
                moving = true
                next.animate().translationX(if (commit) 0f else step * width.toFloat()).setDuration(180).start()
                old.animate().translationX(if (commit) -step * width.toFloat() else 0f).setDuration(180).withEndAction {
                    if (commit) index = offset(step)
                    removeView(if (commit) old else next)
                    old.translationX = 0f
                    moving = false
                }.start()
            }
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                if (!multi || moving) return false
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; dragging = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = kotlin.math.abs(ev.x - downX)
                        if (dx > slop && dx > kotlin.math.abs(ev.y - downY)) {
                            dragging = true
                            parent.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }
                return dragging
            }
            override fun onTouchEvent(ev: MotionEvent): Boolean {
                if (!multi || moving) return false
                val dx = (ev.x - downX).coerceIn(-width.toFloat(), width.toFloat())
                when (ev.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        if (!dragging) dragging = kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(ev.y - downY)
                        if (dragging) { parent.requestDisallowInterceptTouchEvent(true); slide(dx) }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragging) {
                            slide(dx)
                            advance(if (dx < 0) 1 else -1, ev.actionMasked == MotionEvent.ACTION_UP && kotlin.math.abs(dx) >= width * .16f)
                        }
                        dragging = false
                    }
                }
                return true
            }
        }
        val inset = if (multi) dp(6) else 0
        frame.addView(pager, FrameLayout.LayoutParams(-1,-1).apply { setMargins(0,0,inset,inset) })
        val h = dp(68) + (122 * screen.resources.displayMetrics.scaledDensity).toInt()
        root.addView(frame, LinearLayout.LayoutParams(-1,h+inset).apply { topMargin = dp(12) })
        if (multi) pages.forEachIndexed { i, page ->
            val indicator = (page.getChildAt(0) as LinearLayout).getChildAt(1)
            indicator.contentDescription = "角色 ${i+1}，共 ${pages.size} 个，点击切换下一个"
            indicator.isFocusable = true
            indicator.setOnClickListener { pager.advance(1) }
        }
    }
}
