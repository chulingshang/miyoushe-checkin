package com.example.miyoushecheckin

import android.os.Bundle
import android.os.CountDownTimer
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.miyoushecheckin.core.CredStore
import com.example.miyoushecheckin.core.MysApi
import com.example.miyoushecheckin.core.MysClient
import com.example.miyoushecheckin.core.QrCode
import com.example.miyoushecheckin.databinding.ActivityLoginBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var store: CredStore
    private lateinit var client: MysClient
    private lateinit var api: MysApi

    private var pollTicket: String? = null
    private var polling = false
    private var countDown: CountDownTimer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = CredStore(this)
        // 每次进登录页都从干净状态开始
        client = MysClient()
        api = MysApi(client)

        setMode(true)
        binding.btnBack.setOnClickListener { finish() }
        binding.segQr.setOnClickListener { setMode(true) }
        binding.segPhone.setOnClickListener { setMode(false) }
        binding.btnRefreshQr.setOnClickListener { startQrLogin() }
        binding.btnSendCode.setOnClickListener { sendPhoneCode() }
        binding.btnLogin.setOnClickListener { verifyPhoneCode() }
        binding.btnManualCookie.setOnClickListener { showManualCookieDialog() }

        // 从「体力」页进来时只要手机验证码通道：扫码（网页通道）拿不到 stoken
        if (intent.getBooleanExtra(EXTRA_PHONE_ONLY, false)) {
            setMode(false)
        } else {
            startQrLogin()
        }
        if (intent.getBooleanExtra(EXTRA_PASTE, false)) {
            binding.root.post { showManualCookieDialog() }
        }
    }

    companion object {
        /** 只走手机验证码通道（为实时便笺补 App 会话）。 */
        const val EXTRA_PHONE_ONLY = "phone_only"

        /** 直接弹出「粘贴 Cookie / stoken」对话框。 */
        const val EXTRA_PASTE = "paste_cookie"
    }

    override fun onDestroy() {
        super.onDestroy()
        countDown?.cancel()
    }

    private fun setMode(qr: Boolean) {
        binding.qrPanel.visibility = if (qr) View.VISIBLE else View.GONE
        binding.phonePanel.visibility = if (qr) View.GONE else View.VISIBLE

        binding.segQr.setBackgroundResource(if (qr) R.drawable.bg_seg_on else android.R.color.transparent)
        binding.segPhone.setBackgroundResource(if (qr) android.R.color.transparent else R.drawable.bg_seg_on)
        binding.segQr.setTextColor(ContextCompat.getColor(this, if (qr) R.color.on else R.color.muted))
        binding.segPhone.setTextColor(ContextCompat.getColor(this, if (qr) R.color.muted else R.color.on))
    }

    private fun hint(msg: String) {
        binding.tvLoginHint.visibility = View.VISIBLE
        binding.tvLoginHint.text = msg
    }

    // --- 扫码登录 ---

    private fun startQrLogin() {
        // 关键：清空旧 cookie，避免带旧凭据请求
        client.clearCookies()
        polling = false
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val data = api.createQrLogin(store.deviceId)
                    val url = data.optJSONObject("data")?.optString("url") ?: ""
                    val ticket = data.optJSONObject("data")?.optString("ticket") ?: ""
                    if (url.isEmpty() || ticket.isEmpty()) {
                        throw Exception("创建二维码失败 retcode=${data.optInt("retcode")} ${data.optString("message")}")
                    }
                    url to ticket
                }
            }
            result.onSuccess { (url, ticket) ->
                pollTicket = ticket
                binding.ivQr.setImageBitmap(QrCode.render(url))
                binding.tvQrTip.text = "用米游社 App 扫一扫"
                binding.tvLoginHint.visibility = View.GONE
                startPolling()
            }.onFailure { e ->
                binding.tvQrTip.text = "二维码生成失败"
                hint("${e.message}\n可以点下方「手动输入 Cookie」")
            }
        }
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        val ticket = pollTicket ?: return
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val deadline = System.currentTimeMillis() + 240_000
                var lastStatus = ""
                while (System.currentTimeMillis() < deadline && polling) {
                    val data = runCatching { api.queryQrLoginStatus(store.deviceId, ticket) }.getOrNull()
                    val retcode = data?.optInt("retcode") ?: -999
                    val status = data?.optJSONObject("data")?.optString("status") ?: ""

                    if (retcode != 0 && retcode != -999) {
                        // 二维码失效等
                        withContext(Dispatchers.Main) {
                            polling = false
                            binding.tvQrTip.text = "二维码已失效"
                            hint("retcode=$retcode ${data?.optString("message")}\n点「刷新二维码」重试")
                        }
                        return@withContext
                    }

                    if (status != lastStatus && status.isNotEmpty()) {
                        lastStatus = status
                        withContext(Dispatchers.Main) {
                            when (status) {
                                "Scanned" -> binding.tvQrTip.text = "已扫描，请在手机上确认"
                                "Confirmed" -> binding.tvQrTip.text = "正在获取登录凭据…"
                            }
                        }
                    }

                    if (status == "Confirmed") {
                        val hasCookie = client.hasLoginCookie()
                        if (hasCookie) {
                            val userInfo = data?.optJSONObject("data")?.optJSONObject("user_info")
                            val aid = userInfo?.optString("aid") ?: ""
                            val nick = userInfo?.optString("nickname") ?: ""
                            store.cookies = client.cookies
                            store.bindAccount(aid, nick)
                            withContext(Dispatchers.Main) {
                                polling = false
                                Toast.makeText(this@LoginActivity, "登录成功", Toast.LENGTH_SHORT).show()
                                finish()
                            }
                            return@withContext
                        } else {
                            // 确认了但没拿到 cookie —— 说明接口没回 Set-Cookie
                            val names = client.cookieNames()
                            withContext(Dispatchers.Main) {
                                polling = false
                                binding.tvQrTip.text = "确认成功但未拿到凭据"
                                hint("接口未返回 cookie_token。\n已收到：${names.joinToString(", ").ifBlank { "（无）" }}\n请改用「手动输入 Cookie」。")
                            }
                            return@withContext
                        }
                    }
                    kotlinx.coroutines.delay(2500)
                }
                withContext(Dispatchers.Main) {
                    polling = false
                    if (binding.tvQrTip.text != "已扫描，请在手机上确认") {
                        binding.tvQrTip.text = "二维码已超时"
                        hint("点「刷新二维码」重试")
                    }
                }
            }
        }
    }

    // --- 手机号登录 ---

    private fun sendPhoneCode() {
        val phone = binding.etPhone.text.toString().trim()
        if (phone.length != 11) {
            Toast.makeText(this, "请输入 11 位手机号", Toast.LENGTH_SHORT).show()
            return
        }
        client.clearCookies()
        lifecycleScope.launch {
            binding.btnSendCode.isEnabled = false
            val result = withContext(Dispatchers.IO) {
                runCatching { client.sendPhoneCode(store.deviceId, phone) }
            }
            result.onSuccess { data ->
                val retcode = data.optInt("retcode")
                val msg = data.optString("message")
                if (retcode == 0) {
                    Toast.makeText(this@LoginActivity, "验证码已发送", Toast.LENGTH_SHORT).show()
                    binding.etCode.requestFocus()
                    startCountDown()
                } else {
                    binding.btnSendCode.isEnabled = true
                    val friendly = when {
                        msg.contains("频繁") || retcode == -3101 ->
                            "请求过于频繁（米游社限流）\n\n请等 5–10 分钟后再试。\n期间可以先用「扫码登录」，\n扫码已经能正常登录了。"
                        msg.contains("验证") || retcode == -3102 ->
                            "需要人机验证。\n请稍后在米游社 App 里手动登录一次，\n或者直接用扫码登录。"
                        else -> "发送失败（retcode=$retcode）\n$msg"
                    }
                    hint(friendly)
                    Toast.makeText(this@LoginActivity, msg.ifBlank { "发送失败" }, Toast.LENGTH_SHORT).show()
                    // 失败也给 30 秒冷却，避免继续触发限流
                    startCooldown(30)
                }
            }.onFailure { e ->
                binding.btnSendCode.isEnabled = true
                hint("发送异常：${e.message}")
            }
        }
    }

    private fun startCountDown() = startCooldown(60)

    /** 发送按钮冷却，防止连续请求触发限流。 */
    private fun startCooldown(seconds: Int) {
        countDown?.cancel()
        binding.btnSendCode.isEnabled = false
        countDown = object : CountDownTimer(seconds * 1000L, 1_000) {
            override fun onTick(ms: Long) {
                binding.btnSendCode.text = "${ms / 1000}s"
                binding.btnSendCode.alpha = 0.6f
            }

            override fun onFinish() {
                binding.btnSendCode.text = "发送验证码"
                binding.btnSendCode.alpha = 1f
                binding.btnSendCode.isEnabled = true
            }
        }.start()
    }

    private fun verifyPhoneCode() {
        val phone = binding.etPhone.text.toString().trim()
        val code = binding.etCode.text.toString().trim()
        if (phone.length != 11) {
            Toast.makeText(this, "请输入 11 位手机号", Toast.LENGTH_SHORT).show()
            return
        }
        if (code.isEmpty()) {
            Toast.makeText(this, "请输入验证码", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            binding.btnLogin.isEnabled = false
            val result = withContext(Dispatchers.IO) {
                runCatching { client.completePhoneLogin(store.deviceId, phone, code) }
            }
            binding.btnLogin.isEnabled = true
            result.onSuccess { data ->
                val retcode = data.optInt("retcode")
                if (retcode == 0) {
                    val uid = data.optString("uid")
                    store.cookies = client.cookies
                    store.bindAccount(uid, client.lastNickname)
                    // 手机验证码登录同时拿到 App 会话 stoken —— 存下来，实时便笺才有数据
                    if (client.lastStoken.isNotBlank() && client.lastMid.isNotBlank()) {
                        store.stoken = client.lastStoken
                        store.stokenMid = client.lastMid
                    }
                    Toast.makeText(this@LoginActivity, "登录成功", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    val step = data.optInt("step")
                    val stepName = when (step) {
                        1 -> "验证码校验"
                        2 -> "解析 token"
                        3 -> "换取 cookie"
                        else -> "登录"
                    }
                    val msg = data.optString("message")
                    hint("失败步骤：$stepName\nretcode=$retcode\n$msg")
                    Toast.makeText(this@LoginActivity, "$stepName 失败：$msg", Toast.LENGTH_LONG).show()
                }
            }.onFailure { e ->
                hint("登录异常：${e.message}")
                Toast.makeText(this@LoginActivity, "异常：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // --- 手动 Cookie 兜底 ---

    private fun showManualCookieDialog() {
        val input = EditText(this)
        input.hint = "粘贴 document.cookie 的完整内容"
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.minLines = 4
        input.setTextColor(ContextCompat.getColor(this, R.color.text))
        input.setHintTextColor(ContextCompat.getColor(this, R.color.muted))
        input.setTextSize(12f)

        val container = FrameLayout(this)
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        )
        lp.setMargins(dp(20), dp(8), dp(20), dp(8))
        input.layoutParams = lp
        container.addView(input)

        AlertDialog.Builder(this)
            .setTitle("粘贴 Cookie 或 stoken")
            .setMessage(
                "两种都行，会自动合并（不会覆盖已有登录）：\n" +
                    "① 完整 Cookie：浏览器 user.mihoyo.com → F12 → Console → document.cookie\n" +
                    "② 只补体力票据：粘贴 mid=xxx; stoken=xxx"
            )
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isBlank()) {
                    Toast.makeText(this, "内容为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val hasCookieToken = raw.contains("cookie_token") || raw.contains("ltoken")
                val hasStoken = raw.contains("stoken=")
                if (!hasCookieToken && !hasStoken) {
                    Toast.makeText(this, "既没有 cookie_token/ltoken，也没有 stoken", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                // 合并而不是覆盖：补 stoken 时不能把签到用的 cookie_token 冲掉
                if (store.cookies.isNotBlank()) client.setRawCookies(store.cookies)
                client.mergeRawCookies(raw)
                store.cookies = client.cookies
                // 尝试从 cookie 里解析 uid
                val uid = parseCookieValue(raw, "account_id_v2")
                    ?: parseCookieValue(raw, "account_id")
                    ?: parseCookieValue(raw, "ltuid_v2")
                    ?: parseCookieValue(raw, "ltuid")
                if (!uid.isNullOrBlank()) store.bindAccount(uid)
                // 若粘贴内容里带 stoken（App 会话），顺手存下来，实时便笺就能用
                val st = parseCookieValue(raw, "stoken")
                val mid = parseCookieValue(raw, "mid") ?: parseCookieValue(raw, "account_mid_v2")
                if (!st.isNullOrBlank() && !mid.isNullOrBlank()) {
                    store.stoken = st
                    store.stokenMid = mid
                }
                Toast.makeText(this, "已保存 Cookie", Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun parseCookieValue(raw: String, name: String): String? {
        for (part in raw.split(";")) {
            val p = part.trim()
            if (p.startsWith("$name=")) {
                return p.substringAfter("=").trim().ifBlank { null }
            }
        }
        return null
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
