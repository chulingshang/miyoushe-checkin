package com.example.miyoushecheckin.core

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.util.DisplayMetrics
import android.view.WindowManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 米游社设备指纹（getFp）。
 *
 * 指纹按**账号**隔离、持久化并复用：真实客户端不会每次请求都换一枚新指纹，
 * 频繁更换 device_fp 本身就是风控特征。只有缺失或超过 [TTL] 才重新申请。
 */
object DeviceFingerprint {
    data class Result(
        val value: String?,
        val retcode: Int,
        val message: String,
        val deviceId: String,
        val seedId: String,
        val seedTime: String,
    )

    const val APP_VERSION = "2.102.1"
    private const val TTL = 7L * 24 * 60 * 60 * 1000

    private val client = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /**
     * @param installDeviceId 账号级稳定 device id，同时作为便笺请求的 x-rpc-device_id
     */
    fun obtain(context: Context, installDeviceId: String, accountId: String, game: String, uid: String): Result {
        val key = digest("fp|$accountId").take(24)
        val prefs = context.getSharedPreferences("mys_checkin", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        var ctx = runCatching { prefs.getString("fp_ctx_$key", null)?.let(::JSONObject) }.getOrNull()
        if (ctx == null || listOf("bbs", "android", "seed", "time", "candidate").any { ctx!!.optString(it).isBlank() }) {
            ctx = JSONObject()
                .put("bbs", installDeviceId)
                .put("android", randomHex(16))
                .put("seed", UUID.randomUUID().toString())
                .put("time", now.toString())
                .put("candidate", randomHex(13))
        }
        val bbs = ctx!!.getString("bbs")
        val seed = ctx.getString("seed")
        val seedTime = ctx.getString("time")
        prefs.edit().putString("fp_ctx_$key", ctx.toString()).apply()

        val cached = prefs.getString("fp_val_$key", null)
        val stamp = prefs.getLong("fp_at_$key", 0L)
        if (!cached.isNullOrBlank() && now - stamp in 0 until TTL) {
            return Result(cached, 0, "cached", bbs, seed, seedTime)
        }

        val body = JSONObject()
            .put("device_id", ctx.getString("android"))
            .put("seed_id", seed)
            .put("seed_time", seedTime)
            .put("platform", "2")
            .put("device_fp", cached ?: ctx.getString("candidate"))
            .put("app_name", "bbs_cn")
            .put("ext_fields", deviceFields(context, now, bbs).toString())
            .put("bbs_device_id", bbs)
        return try {
            val req = Request.Builder()
                .url("https://public-data-api.mihoyo.com/device-fp/api/getFp")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}) Mobile miHoYoBBS/$APP_VERSION")
                .header("x-rpc-app_version", APP_VERSION)
                .header("x-rpc-client_type", "5")
                .header("x-rpc-app_id", "bll8iq97cem8")
                .header("Origin", "https://webstatic.mihoyo.com")
                .header("Referer", "https://webstatic.mihoyo.com/")
                .post(body.toString().toRequestBody(jsonType))
                .build()
            client.newCall(req).execute().use { response ->
                val json = JSONObject(response.body?.string() ?: "{}")
                val data = json.optJSONObject("data")
                val code = data?.optInt("code", json.optInt("code", json.optInt("retcode", response.code)))
                    ?: json.optInt("code", json.optInt("retcode", response.code))
                val fp = data?.optString("device_fp")?.takeIf { it.isNotBlank() }
                if (response.isSuccessful && json.optInt("retcode", 0) == 0 && code in listOf(0, 200) && fp != null) {
                    ctx.put("candidate", fp)
                    prefs.edit().putString("fp_ctx_$key", ctx.toString())
                        .putString("fp_val_$key", fp).putLong("fp_at_$key", now).apply()
                    Result(fp, 0, "ok", bbs, seed, seedTime)
                } else {
                    Result(null, code, data?.optString("msg").orEmpty().ifBlank {
                        json.optString("message", "device fingerprint unavailable")
                    }, bbs, seed, seedTime)
                }
            }
        } catch (e: Exception) {
            Result(null, -1, e.javaClass.simpleName, bbs, seed, seedTime)
        }
    }

    private fun deviceFields(context: Context, now: Long, bbsDeviceId: String): JSONObject {
        val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also(activity::getMemoryInfo)
        val stats = StatFs(Environment.getDataDirectory().absolutePath)
        val totalStorage = stats.totalBytes.coerceAtLeast(0L) / (1024L * 1024L * 1024L)
        val freeStorage = stats.availableBytes.coerceAtLeast(0L) / (1024L * 1024L * 1024L)
        val metrics = DisplayMetrics()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val model = Build.MODEL.orEmpty()
        val brand = Build.BRAND.orEmpty()
        val deviceInfo = Build.FINGERPRINT.orEmpty()
        val freeRamMb = (memory.availMem / (1024L * 1024L)).coerceAtLeast(0L)
        return JSONObject()
            .put("proxyStatus", 0)
            .put("isRoot", 0)
            .put("romCapacity", totalStorage.toString())
            .put("deviceName", model)
            .put("productName", Build.PRODUCT)
            .put("romRemain", freeStorage.toString())
            .put("hostname", Build.HOST)
            .put("screenSize", "${metrics.widthPixels}x${metrics.heightPixels}")
            .put("isTablet", 0)
            .put("aaid", UUID.nameUUIDFromBytes("aaid:$bbsDeviceId".toByteArray()).toString())
            .put("model", model)
            .put("brand", brand)
            .put("hardware", Build.HARDWARE)
            .put("deviceType", Build.DEVICE)
            .put("devId", Build.ID)
            .put("serialNumber", "unknown")
            .put("sdCapacity", totalStorage)
            .put("buildTime", Build.TIME.toString())
            .put("buildUser", Build.USER)
            .put("simState", 5)
            .put("ramRemain", freeRamMb.toString())
            .put("appUpdateTimeDiff", now)
            .put("deviceInfo", deviceInfo)
            .put("vaid", UUID.nameUUIDFromBytes("vaid:$bbsDeviceId".toByteArray()).toString())
            .put("buildType", Build.TYPE)
            .put("sdkVersion", Build.VERSION.SDK_INT.toString())
            .put("ui_mode", "UI_MODE_TYPE_NORMAL")
            .put("isMockLocation", 0)
            .put("cpuType", abi)
            .put("isAirMode", 0)
            .put("ringMode", 1)
            .put("chargeStatus", 1)
            .put("manufacturer", Build.MANUFACTURER)
            .put("emulatorStatus", 0)
            .put("appMemory", activity.memoryClass.toString())
            .put("osVersion", Build.VERSION.RELEASE)
            .put("vendor", Build.MANUFACTURER)
            .put("accelerometer", "")
            .put("sdRemain", freeStorage)
            .put("buildTags", Build.TAGS.orEmpty())
            .put("packageName", "com.mihoyo.hyperion")
            .put("oaid", digest("oaid:$bbsDeviceId").take(16))
            .put("debugStatus", 0)
            .put("ramCapacity", (memory.totalMem / (1024L * 1024L)).toString())
            .put("magnetometer", "")
            .put("display", Build.DISPLAY)
            .put("appInstallTimeDiff", now.toString())
            .put("packageVersion", APP_VERSION)
            .put("gyroscope", "")
            .put("batteryStatus", 50)
            .put("hasKeyboard", 0)
            .put("board", Build.BOARD)
            .put("networkType", "unknown")
    }

    private fun digest(value: String): String = MessageDigest.getInstance("MD5")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun randomHex(length: Int): String {
        val chars = "0123456789abcdef"
        return buildString(length) { repeat(length) { append(chars[Random.nextInt(chars.length)]) } }
    }
}
