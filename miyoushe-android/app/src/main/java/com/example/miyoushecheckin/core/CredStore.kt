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

    fun isLoggedIn(): Boolean = cookies.isNotBlank()

    fun clearLogin() {
        prefs.edit().remove("cookies").remove("uid").apply()
    }
}
