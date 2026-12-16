package com.example.miyoushecheckin

import android.os.Build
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
    private fun remember(key: String,n: Int,max: Int,manual: Boolean, roleRegion: String? = null, recovery: Long? = null) {
        records.edit().putLong("$key.recovery",recovery ?: -1L).putString("$key.roleRegion", roleRegion).putInt(key,n).putInt("$key.max",max).putBoolean("$key.manual",manual)
            .putLong("$key.time",System.currentTimeMillis()).apply()
    }

    private class Rejected(val code: Int, val detail: String = "") : Exception() {
        override val message: String get() = when (code) {
            -100, 10001, -111 -> "登录已失效，请重新扫码"
            10102, 10104 -> "请在米游社检查实时便笺是否开启及角色权限"
            1034, 10035, 10041, 5003 -> "本次请求未通过校验，可在官方便笺查看"
            403 -> "访问被拒绝"
            429, 10101, -110, 1028 -> "请求频繁，请稍后再试"
            else -> "查询失败（$code）"
        } + (if (detail.isBlank()) "" else "〔$detail〕")
    }

    private fun read(url: okhttp3.HttpUrl, session: String, device: String, note: Boolean, deviceFp: String? = null): JSONObject {
        val t = System.currentTimeMillis() / 1000
        val r = kotlin.random.Random.nextInt(100001, 200001)
        val signature = if (note) {
            val hash = DsSigner.md5("salt=xV8v4Qu54lUKrEYFZkJhB8cuOh9Asafs&t=$t&r=$r&b=&q=${url.encodedQuery}")
            "$t,$r,$hash"
        } else DsSigner.ds1()
        val path = url.encodedPath
        val isGenshin = path.contains("genshin")
        val isStarRail = path.contains("hkrpg")
        val isZzz = path.contains("game_record_zzz")
        val origin = if (note && !isZzz) "https://webstatic.mihoyo.com" else "https://act.mihoyo.com"
        val strict = note && isGenshin
        val appVersion = when {
            strict -> DeviceFingerprint.APP_VERSION
            note -> "2.117.0"
            else -> DsSigner.APP_VERSION
        }
        val userAgent = when {
            strict -> "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}) Mobile miHoYoBBS/$appVersion"
            note -> "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; ${Build.MODEL}) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Version/4.0 Chrome/126.0.6478.133 Mobile Safari/537.36 miHoYoBBS/$appVersion"
            else -> MysClient.UA
        }
        val requestBuilder = Request.Builder().url(url).header("Cookie", session).header("DS", signature)
            .header("User-Agent", userAgent).header("x-rpc-device_id", device)
            .header("x-rpc-client_type", "5").header("x-rpc-app_version", appVersion)
            .header("Origin", origin).header("Referer", "$origin/")
        if (strict) {
            // 原神便笺对齐公开 Android 客户端的完整头契约：不带设备画像头与 X-Requested-With。
            requestBuilder.header("x-rpc-app_id", "bll8iq97cem8")
                .header("x-rpc-language", "zh-cn").header("x-rpc-lang", "zh-cn")
                .header("x-rpc-sdk_version", "2.16.0")
                .header("x-rpc-channel", "")
                .header("x-rpc-tool_verison", "v7.0.4-gr-cn")
        } else {
            requestBuilder.header("x-rpc-platform", "2").header("x-rpc-device_name", "${Build.BRAND} ${Build.MODEL}")
                .header("x-rpc-device_model", Build.MODEL).header("x-rpc-sys_version", Build.VERSION.RELEASE)
                .header("x-rpc-channel", "miyousheluodi")
                .header("X-Requested-With", "com.mihoyo.hyperion")
            if (note) {
                val (challengeGame, page, toolVersion) = when {
                    isStarRail -> Triple("6", "v1.4.1-rpg_#/rpg", "v1.4.1-rpg")
                    isZzz -> Triple("8", "v1.0.14_#/zzz", "v1.0.14-zzz")
                    else -> Triple("2", "v5.0.1-ys_#/ys", "v5.0.1-ys")
                }
                requestBuilder.header("x-rpc-challenge_game", challengeGame)
                    .header("x-rpc-page", page)
                    .header("x-rpc-tool-verison", toolVersion)
            }
        }
        if (isZzz) requestBuilder.header("x-rpc-game_biz", "nap_cn").header("x-rpc-signgame", "zzz")
        if (note && !deviceFp.isNullOrBlank()) requestBuilder.header("x-rpc-device_fp", deviceFp)
        val request = requestBuilder.build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Rejected(response.code)
            val json = JSONObject(response.body!!.string())
            val code = json.getInt("retcode")
            if (code != 0) {
                // 只记录是否要求人机验证与官方返回文案，不保留任何响应里的凭据。
                val proof = response.header("x-rpc-aigis") != null || response.header("x-rpc-challenge") != null
                val text = json.optString("message").take(40)
                throw Rejected(code, (if (proof) "需人机验证 " else "无验证头 ") + text)
            }
            json.getJSONObject("data")
        }
    }

    /** 合并 cookie，同名后者覆盖前者。 */
    private fun cookieString(pairs: List<Pair<String, String>>): String {
        val map = LinkedHashMap<String, String>()
        for ((k, v) in pairs) if (k.isNotBlank() && v.isNotBlank()) map[k] = v
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun noteSessionFromStoken(device: String, fallback: String): String {
        if (!store.hasStoken()) return fallback
        return try {
            val res = MysClient().getWithCookie(
                "https://api-takumi.mihoyo.com/auth/api/getCookieAccountInfoBySToken",
                device,
                "mid=${store.stokenMid}; stoken=${store.stoken}",
                MysClient.REFERER_ACT,
            )
            if (res.optInt("retcode", -1) != 0) return fallback
            val data = res.optJSONObject("data") ?: return fallback
            val uid = data.optString("uid")
            val token = data.optString("cookie_token")
            if (uid.isBlank() || token.isBlank()) fallback else "account_id=$uid; cookie_token=$token"
        } catch (_: Exception) { fallback }
    }

    private fun dp(n: Int) = (n * screen.resources.displayMetrics.density + .5f).toInt()

    /** 体力卡高度：16:9，按列表的可用宽度算。root 已在外层扣掉 16dp 内边距，这里不能再按屏幕宽算。 */
    private fun cardHeight(root: LinearLayout): Int {
        val w = if (root.width > 0) root.width else screen.resources.displayMetrics.widthPixels - dp(32)
        return w * 9 / 16
    }

    private fun text(s: String, size: Int, color: Int = R.color.text) = TextView(screen).apply {
        text = s; textSize = size.toFloat(); setTextColor(screen.getColor(color))
        if (size >= 16) setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun column() = LinearLayout(screen).apply { orientation = LinearLayout.VERTICAL }
    /** 顶部操作键：果冻按钮（按下压扁、松手弹回并炸开一圈）；圆环和粒子会画到按钮外，父容器需 clipChildren = false。 */
    private fun action(s: String, click: () -> Unit) = JellyButton(screen, s, click)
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
        // 卡片比一屏略高时，滚动容器会跟着新加的控件滚走标题；切回体力页时回到顶部。
        root.postDelayed({ (root.parent as? ScrollView)?.scrollTo(0, 0) }, 400)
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
        // 果冻按钮的圆环和粒子要画到按钮外，整条链上的容器都不能裁剪
        top.clipChildren = false; root.clipChildren = false
        top.addView(text("体力", 25), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(action("便笺") { screen.startActivity(android.content.Intent(screen, NoteWebActivity::class.java)) },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        // 刷新会整页重建，等果冻按钮的圆环和粒子放完（松手后约 650ms）再查，否则炸开到一半按钮就没了
        top.addView(action("刷新") { root.postDelayed({ refresh(root) }, 450) }, LinearLayout.LayoutParams(-2, -2))
        root.addView(top)
        val status = text("正在查询绑定角色…", 13, R.color.text2).apply { setPadding(0,dp(10),0,dp(12)) }
        root.addView(status)
        if (!store.isLoggedIn()) {
            status.text = "请先登录米游社"
            root.addView(action("去登录") { screen.startActivity(android.content.Intent(screen, LoginActivity::class.java)) }); return
        }
        last = now
        val raw = store.cookies
        val sessionPairs = MysClient().apply { loadCookies(raw) }.cookies.split(';').map { it.trim() }
            .filter { it.isNotEmpty() && it.substringBefore('=') in setOf("ltuid", "ltuid_v2", "ltmid_v2", "account_id", "account_id_v2", "account_mid_v2", "ltoken", "ltoken_v2", "cookie_token", "cookie_token_v2", "mid") }
            .map { it.substringBefore('=') to it.substringAfter('=') }
        val session = cookieString(sessionPairs)
        // 原神便笺按公开客户端的契约发送完整 v2 认证 cookie，并带上 App 会话 stoken/mid。
        val fullPairs = sessionPairs + listOf("stoken" to store.stoken, "mid" to store.stokenMid)
        val device = store.deviceId
        query = screen.lifecycleScope.launch {
            var count = 0
            val failures = mutableListOf<String>()
            var stage = "角色列表"
            try {
                val groups = mutableListOf<Pair<MysApi.Game,List<JSONObject>>>()
                val ownerId = store.uid
                val rosterKey = "$ownerId/genshin/roster"
                var cachedOnly = false
                fun restoreRoster(game: MysApi.Game) {
                    if (game.key != "genshin" || ownerId.isBlank() || ownerId != store.uid) return
                    val cached = runCatching {
                        val list = org.json.JSONArray(records.getString(rosterKey, "[]") ?: "[]")
                        (0 until list.length()).map { list.getJSONObject(it) }
                    }.getOrDefault(emptyList())
                    if (cached.isNotEmpty()) {
                        groups.add(game to cached)
                        cachedOnly = true
                    }
                }
                for (game in MysApi.GAMES.filter { it.key in listOf("genshin", "star_rail", "zzz") }) {
                    stage = "${game.label} · 绑定角色"
                    val binding = "${MysClient.TAKUMI}/binding/api/getUserGameRolesByCookie".toHttpUrl().newBuilder()
                        .addQueryParameter("game_biz", game.biz).build()
                    val roles = try {
                        val arr = withContext(Dispatchers.IO) { read(binding, session, device, false) }
                            .getJSONArray("list")
                        (0 until arr.length()).map { index ->
                            arr.getJSONObject(index).also {
                                require(it.getString("game_uid").matches(Regex("[0-9]+")) && it.getString("region").isNotBlank())
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Rejected) {
                        failures += "${game.label}绑定角色 (${e.code}) ${e.message}"
                        continue
                    } catch (e: Exception) {
                        failures += "${game.label}绑定角色读取失败 (${e.javaClass.simpleName})"
                        if (e is java.io.IOException) restoreRoster(game)
                        continue
                    }
                    if (game.key == "genshin" && ownerId.isNotBlank() && ownerId == store.uid && raw == store.cookies) {
                        val ids = org.json.JSONArray()
                        for (r in roles) ids.put(JSONObject().put("game_uid",r.getString("game_uid")).put("region",r.getString("region")))
                        records.edit().putString(rosterKey,ids.toString()).apply()
                    }
                    if (roles.isNotEmpty()) groups.add(game to roles)
                }
                if (raw != store.cookies) return@launch
                // 原神多角色：官方只按账号返回一份便笺，role_id 不生效；按用户确认，只显示这一份，不猜角色归属。
                val genshinRoles = groups.firstOrNull { it.first.key == "genshin" }?.second.orEmpty()
                val genshinAccountMode = !cachedOnly && genshinRoles.size > 1 && store.hasStoken()
                if (groups.isEmpty()) {
                    status.text = failures.joinToString("\n").ifEmpty { "没有绑定支持体力查询的角色" }
                    return@launch
                }
                if (ownerId != store.uid || raw != store.cookies) return@launch
                val noteSession = if (cachedOnly && groups.size == 1) session else withContext(Dispatchers.IO) { noteSessionFromStoken(device, session) }
                if (ownerId != store.uid || raw != store.cookies) return@launch
                val account = ownerId
                val jobs = mutableListOf<suspend () -> Unit>()
                if (cachedOnly) root.addView(text("原神 · 离线角色列表，估算未计入后续消耗", 13, R.color.text2))
                for ((game,roles) in groups) {
                    val (title,path,color) = when(game.key) {
                        "genshin" -> Triple("原粹树脂", "/game_record/app/genshin/api/dailyNote", R.color.primary)
                        "star_rail" -> Triple("开拓力", "/game_record/app/hkrpg/api/note", R.color.lime)
                        else -> Triple("电量", "/event/game_record_zzz/api/zzz/widget", R.color.cyan)
                    }
                    if (game.key == "genshin" && genshinAccountMode) {
                        val key = "$account/genshin/account"
                        lateinit var card: StaminaCard
                        var estimate: (() -> Unit)? = null
                        clocks.add { estimate?.invoke() }
                        fun fallback() {
                            estimate = null
                            val n = records.getInt(key,-1)
                            val max = records.getInt("$key.max",0)
                            if (n in 0..max && max > 0) {
                                card.show(n, max)
                                card.setLive(false)
                                val source = if (records.getBoolean("$key.manual",false)) "手动记录" else "上次读取"
                                val saved = records.getLong("$key.time",0)
                                val stamp = source + " · " + SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(Date(saved))
                                card.clock.text = stamp
                                val recovery = records.getLong("$key.recovery",-1L)
                                if (saved > 0 && max == 200) {
                                    estimate = {
                                        val ms = System.currentTimeMillis() - saved
                                        val left = ResinCache.remaining(n,max,recovery,if (ms < 0) -1L else ms/1000)
                                        if (left < 0) {
                                            card.show(n, max)
                                            card.clock.text = "$stamp · 请核对时间"
                                        } else {
                                            val current = ResinCache.estimated(max,left)
                                            card.showEstimate(current, max)
                                            val eta = if (left == 0L) "预计已回满" else String.format(Locale.ROOT,"预计 %02d:%02d:%02d 后回满",left/3600,left/60%60,left%60)
                                            card.clock.text = "$stamp · $n 点\n$eta，未计消耗"
                                        }
                                    }
                                    estimate?.invoke()
                                }
                            } else {
                                card.showEmpty(); card.clock.text = "暂无读数，可点记录开始估算"
                            }
                        }
                        card = StaminaCard(screen, game.key, game.label, title, screen.getColor(color), null,
                            { editRecord(key,title) { fallback() } })
                        fallback()
                        root.addView(card, LinearLayout.LayoutParams(-1, cardHeight(root)))
                        jobs.add {
                            stage = "原神 · 账号便笺"
                            card.record.isEnabled = false
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    MysApi(MysClient()).gameRecordWidget("genshin", device, store.stokenMid, store.stoken)
                                }
                                if (account != store.uid || raw != store.cookies) throw CancellationException()
                                val code = result.optInt("retcode", -1)
                                if (code != 0) throw Rejected(code)
                                val data = result.optJSONObject("data") ?: throw Rejected(-1)
                                val e = Energy.parse("genshin", data)
                                remember(key,e.current,e.limit,false,"account",e.seconds)
                                estimate = null
                                card.record.visibility = View.GONE
                                card.setLive(true)
                                val start = SystemClock.elapsedRealtime()
                                card.show(e.current, e.limit)
                                val update: () -> Unit = { card.clock.text = e.remaining((SystemClock.elapsedRealtime()-start)/1000) }
                                update(); clocks.add(update); count++
                            } catch (e: Rejected) {
                                fallback(); failures += "原神账号便笺 (${e.code})：${e.message}"
                            } catch (e: CancellationException) { card.clock.text = "查询已暂停"; throw e }
                            catch (e: Exception) { fallback(); failures += "原神账号便笺 网络/数据错误 (${e.javaClass.simpleName})" }
                            finally { card.record.isEnabled = true }
                            Unit
                        }
                        continue
                    }
                    val pages = roles.mapIndexed { i, role ->
                        val uid = role.getString("game_uid")
                        val region = role.getString("region")
                        val key = "$account/${game.key}/$uid"
                        val resin = game.key == "genshin"
                        val compatible = !resin || ResinCache.compatible(uid,region)
                        val serverName = when (region) {
                            "cn_gf01" -> "天空岛"
                            "cn_qd01" -> "世界树"
                            else -> role.optString("region_name",region)
                        }
                        val label = if (resin) "$serverName · UID $uid · ${role.optString("nickname")}" else "${role.optString("nickname")}  ·  UID $uid"
                        lateinit var card: StaminaCard
                        var estimate: (() -> Unit)? = null
                        if (resin) clocks.add { estimate?.invoke() }
                        fun fallback() {
                            estimate = null
                            val n = records.getInt(key,-1)
                            val max = records.getInt("$key.max",0)
                            val trusted = game.key != "genshin" || ResinCache.visible(
                                records.getBoolean("$key.manual",false), records.getString("$key.roleRegion",null), role.getString("region"))
                            if (trusted && n in 0..max && max > 0) {
                                card.show(n, max)
                                card.setLive(false)
                                val source = if (records.getBoolean("$key.manual",false)) "手动记录" else "上次读取"
                                val saved = records.getLong("$key.time",0)
                                val stamp = source + " · " + SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(Date(saved))
                                card.clock.text = stamp
                                if (resin && saved > 0 && max == 200) {
                                    val recovery = records.getLong("$key.recovery",-1L)
                                    estimate = {
                                        val ms = System.currentTimeMillis() - saved
                                        val left = ResinCache.remaining(n,max,recovery,if (ms < 0) -1L else ms/1000)
                                        if (left < 0) {
                                            card.show(n, max)
                                            card.clock.text = "$stamp · 请核对时间"
                                        } else {
                                            val current = ResinCache.estimated(max,left)
                                            card.showEstimate(current, max)
                                            val eta = if (left == 0L) "预计已回满" else String.format(Locale.ROOT,"预计 %02d:%02d:%02d 后回满",left/3600,left/60%60,left%60)
                                            card.clock.text = "$stamp · $n 点\n$eta，未计消耗"
                                        }
                                    }
                                    estimate?.invoke()
                                }
                            } else {
                                card.showEmpty(); card.clock.text = if (resin) "暂无读数，可点记录开始估算" else "暂无数据"
                            }
                        }
                        card = StaminaCard(screen, game.key, game.label, title, screen.getColor(color), label,
                            { editRecord(key,title) { fallback() } })
                        if (roles.size > 1) card.setIndicator(i + 1, roles.size)
                        if (!compatible) {
                            failures += "原神尾号 ${uid.takeLast(4)} 区服不符"
                            card.clock.text = "UID 与区服不符，暂停查询"
                            card.showEmpty()
                            return@mapIndexed card
                        }
                        fallback()
                        if (resin && cachedOnly) return@mapIndexed card
                        jobs.add {
                            stage = "${game.label} · 实时便笺"
                            card.record.isEnabled = false
                            val url = "https://api-takumi-record.mihoyo.com$path".toHttpUrl().newBuilder()
                                .addQueryParameter("role_id", uid).addQueryParameter("server", role.getString("region")).build()
                            val roleLabel = if (roles.size > 1) "${game.label}角色${i + 1}" else game.label
                            try {
                                // widget 是账号级数据；只有游戏角色 UID 唯一时才映射到角色卡。
                                val viaWidget = store.hasStoken() && roles.size == 1 &&
                                    game.key in listOf("genshin", "star_rail", "zzz")
                                if (game.key == "zzz" && !viaWidget) {
                                    failures += "$roleLabel 需要 stoken 和唯一绑定 UID 才能安全查询 widget"
                                    return@add
                                }
                                val fpResult = if (viaWidget) null else withContext(Dispatchers.IO) {
                                    DeviceFingerprint.obtain(screen, device, account, game.key, uid)
                                }
                                if (!viaWidget && fpResult?.value == null) {
                                    failures += "$roleLabel 设备指纹获取失败 (${fpResult?.retcode ?: -1})"
                                    return@add
                                }
                                val e = if (viaWidget) {
                                    withContext(Dispatchers.IO) {
                                        val res = MysApi(MysClient())
                                            .gameRecordWidget(game.key, device, store.stokenMid, store.stoken)
                                        val code = res.optInt("retcode", -1)
                                        if (code != 0) throw Rejected(code)
                                        val data = res.optJSONObject("data") ?: throw Rejected(-1)
                                        val returnedUid = data.optString("game_uid").ifBlank { data.optString("uid") }
                                        if (uid.isNotBlank() && returnedUid.isNotBlank() && returnedUid != uid) throw Rejected(1008)
                                        Energy.parse(game.key, data)
                                    }
                                } else {
                                    val fp = requireNotNull(fpResult)
                                    val cookie = if (resin) cookieString(fullPairs + listOf(
                                        "DEVICEFP" to (fp.value ?: ""),
                                        "DEVICEFP_SEED_ID" to fp.seedId,
                                        "DEVICEFP_SEED_TIME" to fp.seedTime,
                                    )) else noteSession
                                    val data = withContext(Dispatchers.IO) { read(url, cookie, fp.deviceId, true, fp.value) }
                                    if (game.key == "genshin" && !ResinCache.matches(uid, role.getString("region"),
                                            data.optString("game_uid"), data.optString("role_id"), data.optString("server"))) throw Rejected(1008)
                                    Energy.parse(game.key, data)
                                }
                                ensureActive()
                                if (account != store.uid || raw != store.cookies) throw CancellationException()
                                if (game.key != "genshin") remember(key,e.current,e.limit,false)
                                else if (!viaWidget) remember(key,e.current,e.limit,false,role.getString("region"),e.seconds)
                                estimate = null
                                card.record.visibility = View.GONE
                                card.setLive(true)
                                val start = SystemClock.elapsedRealtime()
                                card.show(e.current, e.limit)
                                val update: () -> Unit = { card.clock.text = e.remaining((SystemClock.elapsedRealtime()-start)/1000) }
                                update(); clocks.add(update); count++
                            } catch (e: Rejected) {
                                fallback()
                                failures += "$roleLabel (尾号 ${uid.takeLast(4)}) ${e.code}：${e.message}"
                            } catch (e: CancellationException) { card.clock.text = "查询已暂停"; throw e }
                            catch (e: Exception) { fallback(); failures += "${game.label}${if (roles.size > 1) "角色${i + 1}" else ""} 网络/数据错误 (${e.javaClass.simpleName})" }
                            finally { card.record.isEnabled = true }
                            Unit
                        }
                        card
                    }
                    stack(root,pages)
                }
                if (jobs.isEmpty()) {
                    status.text = if (failures.isEmpty()) "没有绑定支持体力查询的角色" else failures.joinToString("、")
                    return@launch
                }
                for (fetch in jobs) {
                    ensureActive(); if (raw != store.cookies) return@launch
                    status.text = "正在读取实时便笺…"; fetch()
                }
                status.text = buildString {
                    append("${SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())} 查询  ·  同步 $count / ${jobs.size}")
                    if (failures.isNotEmpty()) append("\n失败：${failures.joinToString("、")}")
                }
            } catch (e: CancellationException) { status.text = "查询已暂停，点刷新继续"; throw e }
            catch (e: Rejected) {
                status.text = if (e.code in listOf(-100,10001,-111)) "请重新登录（${e.code}）" else "暂时无法同步（${e.code}）"
            } catch (e: Exception) { status.text = "$stage：暂时无法读取 (${e.javaClass.simpleName})，请稍后刷新" }

        }
    }

    private fun stack(root: LinearLayout, pages: List<StaminaCard>) {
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
        root.addView(frame, LinearLayout.LayoutParams(-1, cardHeight(root) + inset).apply { topMargin = dp(12) })
        if (multi) pages.forEachIndexed { i, page ->
            val indicator = page.indicator
            indicator.contentDescription = "角色 ${i+1}，共 ${pages.size} 个，点击切换下一个"
            indicator.isFocusable = true
            indicator.setOnClickListener { pager.advance(1) }
        }
    }
}
