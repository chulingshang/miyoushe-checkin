package com.example.miyoushecheckin.core

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import org.json.JSONObject
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 米游社接口客户端。
 *
 * Cookie 收集用 NetworkInterceptor 直接读原始 `Set-Cookie` 头：
 * 1. 能看到重定向中间跳转的响应（凭据可能在那里）
 * 2. 不经过 OkHttp 的 Cookie.parse，值里有特殊字符也不会被丢弃
 */
class MysClient {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /** 当前会话的 cookie（发送用，格式 name1=v1; name2=v2）。 */
    @Volatile
    var cookies: String = ""

    /** 最近一次请求的原始响应（诊断用）。 */
    @Volatile
    var lastRaw: String = ""

    /** 手机验证码登录拿到的 App 会话 stoken（token_type=1），供实时便笺使用。 */
    @Volatile
    var lastStoken: String = ""

    /** 与 [lastStoken] 配对的 mid。 */
    @Volatile
    var lastMid: String = ""

    /** 登录返回的账号昵称（user_info.nickname），首页显示账号主人用。 */
    @Volatile
    var lastNickname: String = ""

    /** 收集到的 cookie。 */
    private val jar = ConcurrentHashMap<String, String>()

    /** 从响应里收集原始 Set-Cookie。 */
    private fun collectCookies(resp: Response) {
        var changed = false
        for (sc in resp.headers("Set-Cookie")) {
            val pair = sc.substringBefore(';').trim()
            if (pair.isEmpty()) continue
            val name = pair.substringBefore('=').trim()
            val value = pair.substringAfter('=', "").trim()
            if (name.isEmpty() || value.isEmpty()) continue
            if (name == "aliyungf_tc" || name == "uni_web_token") continue
            jar[name] = decode(value)
            changed = true
        }
        if (changed) syncCookies()
    }

    private fun syncCookies() {
        if (jar.isEmpty()) return
        // 只镜像 **ID**，绝不镜像 token：
        //   v1 token（cookie_token/ltoken）用 ltuid/account_id 配对
        //   v2 token（*_v2）用 ltmid_v2/account_mid_v2 配对
        // 把 v2 的 token 值填进 v1 名字会被服务端按 v1 格式解析而判为无效（-100）。
        jar["account_id_v2"]?.let { jar.putIfAbsent("account_id", it) }
        jar["ltuid_v2"]?.let { jar.putIfAbsent("ltuid", it) }
        jar["account_mid_v2"]?.let { jar.putIfAbsent("mid", it) }
        jar["ltmid_v2"]?.let { jar.putIfAbsent("stmid", it) }
        cookies = jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        // 网络拦截器：每一跳（含重定向）的响应都能看到
        .addNetworkInterceptor { chain ->
            val resp = chain.proceed(chain.request())
            collectCookies(resp)
            resp
        }
        .build()

    /**
     * 通用请求头。
     * @param passport passport 接口（扫码登录）需要 app_id / verify_key，
     *                 签到等业务接口**不能带**，否则会走另一套鉴权导致 -100。
     */
    private fun headers(
        deviceId: String,
        referer: String,
        signgame: String? = null,
        passport: Boolean = false,
        cookieOverride: String? = null,
        clientTypeOverride: String? = null,
    ): Map<String, String> {
        val m = HashMap<String, String>()
        m["User-Agent"] = UA
        m["Accept"] = "application/json, text/plain, */*"
        m["Accept-Language"] = "zh-CN,zh;q=0.9,en;q=0.8"
        m["Origin"] = referer.trimEnd('/')
        m["Referer"] = referer
        m["X-Requested-With"] = "com.mihoyo.hyperion"
        m["x-rpc-app_version"] = DsSigner.APP_VERSION
        if (passport) {
            m["x-rpc-app_id"] = DsSigner.APP_ID
            m["x-rpc-verify_key"] = DsSigner.APP_ID
        }
        // passport 用 client_type=4，业务接口（签到）用 5
        m["x-rpc-client_type"] = if (passport) "4" else (clientTypeOverride ?: DsSigner.CLIENT_TYPE)
        m["x-rpc-platform"] = "android"
        m["x-rpc-device_id"] = deviceId
        m["x-rpc-device_name"] = "Xiaomi 22011211C"
        m["x-rpc-device_model"] = "22011211C"
        m["x-rpc-sys_version"] = "13"
        m["x-rpc-channel"] = "miyousheluodi"
        m["DS"] = DsSigner.ds1()
        if (signgame != null) m["x-rpc-signgame"] = signgame
        val ck = cookieOverride ?: cookies
        if (ck.isNotEmpty()) m["Cookie"] = ck
        return m
    }

    /**
     * 用**指定 Cookie** 发 GET，不使用当前会话 cookie。
     *
     * 实时便笺（`aapi/widget/v2`）只认 App 会话的 `mid` + `stoken`，
     * 而签到用的是网页会话的 ltoken/cookie_token —— 两套凭据必须分开送，
     * 混在一起会被服务端按 ltoken 解析而报 10001。
     */
    fun getWithCookie(
        url: String,
        deviceId: String,
        cookie: String,
        referer: String,
        signgame: String? = null,
        clientType: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject {
        val req = Request.Builder()
            .url(url)
            .get()
            .apply {
                headers(deviceId, referer, signgame, false, cookie, clientType)
                    .forEach { (k, v) -> header(k, v) }
                extraHeaders.forEach { (k, v) -> header(k, v) }
            }
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: "{}"
            lastRaw = body
            return JSONObject(body)
        }
    }

    /**
     * 星穹铁道 widget：走 DS2（salt t0qE...，q/b 为空）+ 旧版 app 头，按社区可行配方单独发，
     * 不复用签到那套 DS1 头。实测 1.2.22 及之前 DS1 头会被 -10001 拒绝。
     */
    fun getWidgetDs2(url: String, deviceId: String, cookie: String): JSONObject {
        val rnd = java.util.Random()
        fun randomText(n: Int): String {
            val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
            val sb = StringBuilder()
            repeat(n) { sb.append(chars[rnd.nextInt(chars.length)]) }
            return sb.toString()
        }
        val req = Request.Builder()
            .url(url)
            .get()
            .apply {
                header("User-Agent", "okhttp/4.9.3")
                header("Accept", "*/*")
                header("x-rpc-app_version", "2.68.1")
                header("x-rpc-channel", "miyousheluodi")
                header("x-rpc-client_type", "2")
                header("x-rpc-device_id", randomText(32).uppercase())
                header("x-rpc-device_model", "Mi 10")
                header("x-rpc-device_name", randomText(8))
                header("x-rpc-device_fp", "38d7f0aac0ab7")
                header("x-rpc-sys_version", "12")
                header("x-rpc-verify_key", "bll8iq97cem8")
                header("Referer", REFERER_APP)
                header("DS", DsSigner.ds2())
                header("Cookie", cookie)
            }
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: "{}"
            lastRaw = body
            return JSONObject(body)
        }
    }
    fun get(
        url: String,
        deviceId: String,
        referer: String,
        signgame: String? = null,
        passport: Boolean = false,
    ): JSONObject {
        val req = Request.Builder()
            .url(url)
            .get()
            .apply { headers(deviceId, referer, signgame, passport).forEach { (k, v) -> header(k, v) } }
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: "{}"
            lastRaw = body
            return JSONObject(body)
        }
    }

    fun post(
        url: String,
        deviceId: String,
        referer: String,
        body: JSONObject,
        signgame: String? = null,
        passport: Boolean = false,
    ): JSONObject {
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(jsonMedia))
            .apply { headers(deviceId, referer, signgame, passport).forEach { (k, v) -> header(k, v) } }
            .build()
        http.newCall(req).execute().use { resp ->
            collectCookies(resp)
            val bodyStr = resp.body?.string() ?: "{}"
            lastRaw = bodyStr
            return JSONObject(bodyStr)
        }
    }

    private fun decode(value: String): String =
        if (value.contains("%")) {
            try { URLDecoder.decode(value, "UTF-8") } catch (e: Exception) { value }
        } else value

    /** 发送登录验证码到手机号。 */
    fun sendPhoneCode(deviceId: String, phone: String): JSONObject {
        val body = JSONObject()
            .put("area_code", RsaSigner.encrypt("+86"))
            .put("mobile", RsaSigner.encrypt(phone))
        return post(
            "$PASSPORT_MOBILE/account/ma-cn-verifier/verifier/createLoginCaptcha",
            deviceId, REFERER_PASSPORT, body, passport = true,
        )
    }

    /** 用短信验证码登录，返回原始响应。 */
    fun loginByPhoneCode(deviceId: String, phone: String, code: String): JSONObject {
        val body = JSONObject()
            .put("area_code", RsaSigner.encrypt("+86"))
            .put("mobile", RsaSigner.encrypt(phone))
            .put("action_type", "login_by_mobile_captcha")
            .put("captcha", code)
        return post(
            "$PASSPORT_MOBILE/account/ma-cn-passport/app/loginByMobileCaptcha",
            deviceId, REFERER_PASSPORT, body, passport = true,
        )
    }

    /** 完整手机号登录：验证码 → stoken → cookie_token。 */
    fun completePhoneLogin(deviceId: String, phone: String, code: String): JSONObject {
        val login = loginByPhoneCode(deviceId, phone, code)
        if (login.optInt("retcode") != 0) {
            return JSONObject()
                .put("retcode", login.optInt("retcode"))
                .put("message", "验证码校验失败：${login.optString("message")}")
                .put("step", 1)
        }

        val data = login.optJSONObject("data")
        val stoken = data?.optJSONObject("token")?.optString("token") ?: ""
        val mid = data?.optJSONObject("user_info")?.optString("mid") ?: ""
        val aid = data?.optJSONObject("user_info")?.optString("aid") ?: ""
        lastNickname = data?.optJSONObject("user_info")?.optString("nickname") ?: ""

        if (stoken.isEmpty() || mid.isEmpty()) {
            return JSONObject().put("retcode", -1)
                .put("message", "登录成功但未返回 token").put("step", 2)
        }
        // App 会话票据：实时便笺只认这一对，必须留出去给调用方落盘
        lastStoken = stoken
        lastMid = mid

        // 关键：手机验证码登录返回的是 App 会话（stoken），签到要的是网页会话
        // （cookie_token / ltoken）。login_ticket 就是这两者之间的桥：
        // getMultiTokenByLoginTicket 能把同一张票换成网页会话，不换就永远签不了到。
        val loginTicket = data?.optString("login_ticket").orEmpty()
        val uidHint = aid.ifBlank { mid }
        if (loginTicket.isNotEmpty()) {
            val multi = get(
                "$TAKUMI/auth/api/getMultiTokenByLoginTicket?login_ticket=$loginTicket&uid=$uidHint&token_types=4",
                deviceId, REFERER_APP,
            )
            val list = multi.optJSONObject("data")?.optJSONArray("list")
            var ck = ""
            var lt = ""
            if (multi.optInt("retcode") == 0 && list != null) {
                for (i in 0 until list.length()) {
                    val o = list.optJSONObject(i) ?: continue
                    when (o.optString("name")) {
                        "cookie_token" -> ck = o.optString("token")
                        "ltoken" -> lt = o.optString("token")
                    }
                }
            }
            if (ck.isNotEmpty()) {
                jar["account_mid_v2"] = mid
                jar["mid"] = mid
                jar["account_id_v2"] = uidHint
                jar["account_id"] = uidHint
                jar["cookie_token_v2"] = ck
                jar["cookie_token"] = ck
                if (lt.isNotEmpty()) jar["ltoken"] = lt
                jar["stoken"] = stoken
                syncCookies()
                return JSONObject().put("retcode", 0).put("message", "OK").put("uid", uidHint)
            }
        }

        if (jar.containsKey("cookie_token") || jar.containsKey("cookie_token_v2")) {
            jar["mid"] = mid
            syncCookies()
            return JSONObject().put("retcode", 0).put("message", "OK").put("uid", aid.ifBlank { mid })
        }

        jar["mid"] = mid
        jar["stoken"] = stoken
        syncCookies()
        val info = get("$TAKUMI/auth/api/getCookieAccountInfoBySToken", deviceId, REFERER_APP)
        val cookieToken = info.optJSONObject("data")?.optString("cookie_token") ?: ""
        val uid = info.optJSONObject("data")?.optString("uid") ?: aid

        if (info.optInt("retcode") != 0 || cookieToken.isEmpty()) {
            if (stoken.isNotEmpty() && mid.isNotEmpty()) {
                jar["account_mid_v2"] = mid
                jar["mid"] = mid
                if (uid.isNotBlank()) {
                    jar["account_id_v2"] = uid
                    jar["account_id"] = uid
                }
                jar["stoken"] = stoken
                syncCookies()
                return JSONObject().put("retcode", 0).put("message", "OK（仅 stoken）")
                    .put("uid", uid.ifBlank { mid }).put("degraded", true)
            }
            return JSONObject().put("retcode", info.optInt("retcode"))
                .put("message", "换取 cookie_token 失败：${info.optString("message")}").put("step", 3)
        }

        jar["account_mid_v2"] = mid
        jar["mid"] = mid
        jar["account_id_v2"] = uid
        jar["account_id"] = uid
        jar["cookie_token_v2"] = cookieToken
        jar["cookie_token"] = cookieToken
        jar["stoken"] = stoken
        syncCookies()
        return JSONObject().put("retcode", 0).put("message", "OK").put("uid", uid)
    }

    /** 直接设置整串 Cookie（手动粘贴用）。 */
    fun setRawCookies(raw: String) {
        jar.clear()
        mergeRawCookies(raw)
    }

    /**
     * 把一串 Cookie **合并**进现有会话（同名的以新值为准）。
     *
     * 用途：补 `mid` + `stoken` 这对 App 会话票据去开实时体力，
     * 同时保留扫码拿到的 `cookie_token` / `ltoken`（签到要靠它们）。
     */
    fun mergeRawCookies(raw: String) {
        val cleaned = raw.trim().replace("\n", "").replace("\r", "")
        for (part in cleaned.split(";")) {
            val p = part.trim()
            if (p.isEmpty()) continue
            val name = p.substringBefore("=").trim()
            val value = p.substringAfter("=", "").trim()
            if (name.isEmpty() || value.isEmpty()) continue
            if (name == "aliyungf_tc" || name == "uni_web_token") continue
            jar[name] = decode(value)
        }
        syncCookies()
    }

    /**
     * 从存档字符串加载 cookie，并顺手清掉历史版本留下的错误镜像。
     *
     * 旧版本把 `cookie_token_v2` / `ltoken_v2` 的值复制到了 v1 名字上，
     * v1 名字里带着 `v2_` 前缀的 token 会被服务端按 v1 格式解析而判为无效，
     * 导致签到恒返回 -100。这里直接剔除这类条目。
     */
    fun loadCookies(raw: String) {
        setRawCookies(raw)
        var changed = false
        for (v1 in listOf("cookie_token", "ltoken")) {
            val v = jar[v1]
            if (v != null && v.startsWith("v2_")) {
                jar.remove(v1)
                changed = true
            }
        }
        if (changed) syncCookies()
    }

    fun clearCookies() {
        jar.clear()
        cookies = ""
    }

    /** 当前已收集的 cookie 名（诊断用）。 */
    fun cookieNames(): List<String> = jar.keys.toList()

    /** 当前 cookie 是否包含登录凭据。 */
    fun hasLoginCookie(): Boolean =
        jar.containsKey("cookie_token") || jar.containsKey("cookie_token_v2") ||
            jar.containsKey("ltoken") || jar.containsKey("ltoken_v2")

    companion object {
        val UA = "Mozilla/5.0 (Linux; Android 12; Unspecified Device) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/103.0.5060.129 Mobile Safari/537.36 " +
            "miHoYoBBS/${DsSigner.APP_VERSION}"

        val REFERER_PASSPORT = "https://user.mihoyo.com/"
        val REFERER_APP = "https://app.mihoyo.com"
        val REFERER_ACT = "https://act.mihoyo.com/"

        val TAKUMI = "https://api-takumi.mihoyo.com"
        val NAP = "https://act-nap-api.mihoyo.com"

        val PASSPORT = "https://passport-api.miyoushe.com"
        val PASSPORT_MOBILE = "https://passport-api.mihoyo.com"
        val BBS = "https://bbs-api.miyoushe.com"
        val REFERER_BBS = "https://www.miyoushe.com/"

        fun newDeviceId(): String = UUID.randomUUID().toString()
    }
}
