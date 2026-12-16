package com.example.miyoushecheckin.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 凭据与设备信息存储（SharedPreferences）。
 * 存 v2 cookie 全文 + 登录 uid + deviceId。
 */
class CredStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("mys_checkin", Context.MODE_PRIVATE)

    var cookies: String
        get() = prefs.getString("cookies", "") ?: ""
        set(value) = prefs.edit().putString("cookies", value).apply()

    var uid: String
        get() = prefs.getString("uid", "") ?: ""
        set(value) = prefs.edit().putString("uid", value).apply()

    var deviceId: String
        get() {
            val v = prefs.getString("device_id", "")
            if (!v.isNullOrBlank()) return v
            val fresh = MysClient.newDeviceId()
            prefs.edit().putString("device_id", fresh).apply()
            return fresh
        }
        set(value) = prefs.edit().putString("device_id", value).apply()

    /** 签到时间（每天 HH:mm），默认 00:05。 */
    var signTime: String
        get() = prefs.getString("sign_time", "00:05") ?: "00:05"
        set(value) = prefs.edit().putString("sign_time", value).apply()

    /** 是否启用自动签到。 */
    var autoCheckin: Boolean
        get() = prefs.getBoolean("auto_checkin", true)
        set(value) = prefs.edit().putBoolean("auto_checkin", value).apply()

    /**
     * App 会话 stoken（token_type=1）。
     *
     * 只有它能读实时便笺 / 桌面组件用的 `aapi/widget/v2`；
     * 网页会话的 ltoken 读不了（一律 5003 或 10001）。
     * 手机验证码登录会返回它，扫码（网页通道）不会。
     */
    var stoken: String
        get() = prefs.getString("stoken", "") ?: ""
        set(value) = prefs.edit().putString("stoken", value).apply()

    /** 与 stoken 配对的 mid（形如 0mh1on06ao_mhy），stoken 鉴权必须成对出现。 */
    var stokenMid: String
        get() = prefs.getString("stoken_mid", "") ?: ""
        set(value) = prefs.edit().putString("stoken_mid", value).apply()

    /** 账号昵称（与 nicknameUid 配对，换账号后旧昵称不会串显）。 */
    var nickname: String
        get() = prefs.getString("nickname", "") ?: ""
        set(value) = prefs.edit().putString("nickname", value).apply()

    /** 昵称所属的账号 UID，与当前 uid 一致时才作为账号主人显示。 */
    var nicknameUid: String
        get() = prefs.getString("nickname_uid", "") ?: ""
        set(value) = prefs.edit().putString("nickname_uid", value).apply()

    /**
     * 登录成功时写入 UID，并顺带绑定昵称。
     * 换新账号且没拿到新昵称时清掉旧昵称，避免显示上一个账号的名字。
     */
    fun bindAccount(uid: String, nickname: String = "") {
        if (uid.isNotBlank()) this.uid = uid
        if (uid.isNotBlank() && nickname.isNotBlank()) {
            this.nickname = nickname
            this.nicknameUid = uid
        } else if (this.nicknameUid != this.uid) {
            this.nickname = ""
            this.nicknameUid = ""
        }
    }

    /** 是否已具备实时便笺所需的 App 会话。 */
    fun hasStoken(): Boolean = stoken.isNotBlank() && stokenMid.isNotBlank()

    fun isLoggedIn(): Boolean = cookies.isNotBlank()

    fun clearLogin() {
        prefs.edit().remove("cookies").remove("uid").remove("stoken").remove("stoken_mid")
            .remove("nickname").remove("nickname_uid").apply()
    }
}
