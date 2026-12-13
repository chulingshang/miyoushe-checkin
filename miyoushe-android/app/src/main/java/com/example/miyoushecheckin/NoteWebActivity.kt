package com.example.miyoushecheckin

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.miyoushecheckin.core.CredStore
import com.example.miyoushecheckin.core.MysClient
import com.example.miyoushecheckin.core.NoteStore
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 官方便笺网页。
 *
 * 为什么要走网页：米游社的实时体力接口要求一个由**客户端本地生成**的设备指纹
 * （官方 getFp 端点对本机返回 -502，拿不到），所以直接调接口一律 5003。
 * 官方便笺页面的 JS 自己会算这个指纹，于是这里用 WebView 注入登录 cookie
 * 打开官方页面 —— 页面里是真实时数据；同时挂上 XHR/fetch 钩子，
 * 把页面自己拉到的便笺 JSON 抓回来，存成快照给首页展示。
 */
class NoteWebActivity : AppCompatActivity() {

    private lateinit var store: CredStore
    private lateinit var note: NoteStore
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var tabs: Map<String, TextView>

    private var game = "genshin"
    private val hits = LinkedHashMap<String, NoteStore.Item>()

    private val routes = mapOf(
        "genshin" to "#/ys",
        "star_rail" to "#/sr",
        "zzz" to "#/zzz",
    )

    private fun base() = "https://webstatic.mihoyo.com/app/community-game-records/index.html"

    private fun url() = base() + (routes[game] ?: "#/ys")

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_note_web)
        store = CredStore(this)
        note = NoteStore(this)

        web = findViewById(R.id.web)
        status = findViewById(R.id.tvStatus)
        tabs = mapOf(
            "genshin" to findViewById(R.id.tabGs),
            "star_rail" to findViewById(R.id.tabSr),
            "zzz" to findViewById(R.id.tabZzz),
        )

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportZoom(false)
        }
        web.setBackgroundColor(getColor(R.color.bg))
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }
        web.addJavascriptInterface(Bridge(), "MysNote")
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                view?.evaluateJavascript(HOOK, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(HOOK, null)
                runCatching { syncLoginCookies() }
                if (hits.isEmpty()) {
                    status.text = "页面已打开。若没有自动读到数字，请在页面里点「实时便笺」那一栏。"
                }
            }
        }

        findViewById<TextView>(R.id.btnReload).setOnClickListener { load() }
        findViewById<TextView>(R.id.btnClose).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnLogin).setOnClickListener {
            // 米哈游已封 stoken→cookie_token 换取（-464），网页登录是恢复签到的唯一途径
            web.loadUrl("https://user.mihoyo.com/#/login/parallels")
        }
        tabs.forEach { (key, view) ->
            view.setOnClickListener {
                if (key != game) {
                    game = key
                    paintTabs()
                    load()
                }
            }
        }
        paintTabs()
        load()
    }

    private fun paintTabs() {
        tabs.forEach { (key, view) ->
            val on = key == game
            view.setBackgroundResource(if (on) R.drawable.bg_btn_primary else R.drawable.bg_btn_ghost)
            view.setTextColor(getColor(if (on) R.color.on else R.color.text2))
        }
    }

    private fun load() {
        if (!store.isLoggedIn()) {
            status.text = "还没有登录，请先回到首页扫码登录。"
            return
        }
        val pairs = cookiePairs()
        if (pairs.isEmpty()) {
            status.text = "没有可用的登录 cookie，请重新登录。"
            return
        }
        status.text = "正在打开米游社官方便笺…"
        val cm = CookieManager.getInstance()
        for (host in listOf(
            "https://webstatic.mihoyo.com",
            "https://act.mihoyo.com",
            "https://act.miyoushe.com",
            "https://api-takumi-record.mihoyo.com",
            "https://bbs-api.miyoushe.com",
        )) {
            pairs.forEach { (k, v) -> cm.setCookie(host, "$k=$v") }
        }
        cm.flush()
        web.loadUrl(url())
    }

    /** 登录 cookie 规范化：v2 名照发，同时补一份旧名（便笺页部分请求仍读 ltuid/ltoken）。 */
    private fun cookiePairs(): List<Pair<String, String>> {
        val raw = runCatching {
            MysClient().apply { loadCookies(store.cookies) }.cookies
        }.getOrDefault(store.cookies)
        val map = LinkedHashMap<String, String>()
        raw.split(';').map { it.trim() }.filter { it.contains('=') }.forEach {
            val k = it.substringBefore('=').trim()
            val v = it.substringAfter('=').trim()
            if (k.isNotEmpty() && v.isNotEmpty() && k !in setOf("aliyungf_tc", "uni_web_token")) map[k] = v
        }
        map["ltuid"] = map["ltuid"] ?: map["ltuid_v2"] ?: map["account_id_v2"] ?: return emptyList()
        map["ltoken"] = map["ltoken"] ?: map["ltoken_v2"] ?: map["cookie_token_v2"] ?: ""
        map["account_id"] = map["account_id"] ?: map["account_id_v2"] ?: map["ltuid_v2"] ?: ""
        map["cookie_token"] = map["cookie_token"] ?: map["cookie_token_v2"] ?: ""
        return map.filterValues { it.isNotBlank() }.toList()
    }

    /**
     * 便笺页里用户手动登录米游社网页后，把 WebView 里的网页会话 cookie 回填到本地。
     * 米哈游现在不再允许用 stoken 换 cookie_token（-464），签到只认网页登录得到的
     * cookie_token / ltoken 这一套名字，所以在网页里登录一次是唯一的重连方式。
     */
    private fun syncLoginCookies() {
        val cm = CookieManager.getInstance()
        val hosts = listOf(
            "https://webstatic.mihoyo.com",
            "https://act.mihoyo.com",
            "https://api-takumi-record.mihoyo.com",
            "https://api-takumi.mihoyo.com",
            "https://user.mihoyo.com",
            "https://www.miyoushe.com",
            "https://bbs-api.miyoushe.com",
        )
        val got = LinkedHashMap<String, String>()
        for (h in hosts) {
            val raw = runCatching { cm.getCookie(h) }.getOrNull() ?: continue
            raw.split(';').map { it.trim() }.filter { it.contains('=') }.forEach {
                val k = it.substringBefore('=').trim()
                val v = it.substringAfter('=').trim()
                if (k.isNotEmpty() && v.isNotEmpty()) got[k] = v
            }
        }
        if (got.isEmpty()) return
        val old = runCatching { MysClient().apply { loadCookies(store.cookies) }.cookies }
            .getOrDefault(store.cookies)
        val merged = LinkedHashMap<String, String>()
        old.split(';').map { it.trim() }.filter { it.contains('=') }.forEach {
            merged[it.substringBefore('=').trim()] = it.substringAfter('=').trim()
        }
        var fresh = 0
        for ((k, v) in got) {
            if (k in setOf("aliyungf_tc", "uni_web_token")) continue
            if (merged[k] != v) { merged[k] = v; fresh++ }
        }
        if (fresh == 0) return
        store.cookies = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val hasToken = merged.containsKey("cookie_token") || merged.containsKey("ltoken")
        status.text = if (hasToken) {
            "已同步网页登录态（$fresh 项更新，共 ${merged.size} 项），回首页即可签到"
        } else {
            "已同步 $fresh 项 cookie；还没看到 cookie_token，请确认网页里已登录米游社"
        }
    }

    private fun onCapture(kind: String, text: String) {
        if (kind !in setOf("genshin", "star_rail", "zzz")) return
        val data = runCatching {
            val json = JSONObject(text)
            if (json.optInt("retcode", -1) != 0) {
                status.text = "页面请求被拒（${json.optInt("retcode")}），数字可能来自缓存。"
                return
            }
            json.getJSONObject("data")
        }.getOrNull() ?: return

        val item = runCatching {
            when (kind) {
                "genshin" -> NoteStore.Item(
                    kind, data.optString("uid"),
                    data.getInt("current_resin"), data.getInt("max_resin"),
                    data.optLong("resin_recovery_time", -1),
                )
                "star_rail" -> NoteStore.Item(
                    kind, data.optString("uid"),
                    data.getInt("current_stamina"), data.getInt("max_stamina"),
                    data.optLong("stamina_recover_time", -1),
                )
                else -> {
                    val e = data.getJSONObject("energy")
                    val p = e.getJSONObject("progress")
                    NoteStore.Item(kind, data.optString("uid"), p.getInt("current"), p.getInt("max"), e.optLong("restore", -1))
                }
            }
        }.getOrNull() ?: return

        hits[kind] = item
        val merged = note.read().filterNot { it.game == kind && it.uid == item.uid } + item
        note.save(merged)
        val clock = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
        val name = when (kind) {
            "genshin" -> "原粹树脂"
            "star_rail" -> "开拓力"
            else -> "电量"
        }
        status.text = "$clock 读到 $name ${item.current} / ${item.limit}"
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onRaw(kind: String, text: String) {
            runOnUiThread { runCatching { onCapture(kind, text) } }
        }
    }

    override fun onDestroy() {
        runCatching {
            web.removeJavascriptInterface("MysNote")
            web.stopLoading()
            web.destroy()
        }
        super.onDestroy()
    }

    companion object {
        /** 尽早挂上钩子：页面自己的 XHR/fetch 一拉到便笺就回传。 */
        private const val HOOK = """
(function(){
  if (window.__mysHooked) return;
  window.__mysHooked = true;
  function kindOf(u){
    u = String(u || '');
    if (u.indexOf('/genshin/api/dailyNote') >= 0) return 'genshin';
    if (u.indexOf('/hkrpg/api/note') >= 0) return 'star_rail';
    if (u.indexOf('/zzz/note') >= 0) return 'zzz';
    return null;
  }
  function report(k, t){ try { window.MysNote.onRaw(k, String(t)); } catch (e) {} }
  try {
    var oOpen = XMLHttpRequest.prototype.open;
    var oSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(m, u){ try { this.__mysUrl = u; } catch (e) {} return oOpen.apply(this, arguments); };
    XMLHttpRequest.prototype.send = function(){
      var self = this;
      try {
        self.addEventListener('load', function(){
          var k = kindOf(self.__mysUrl);
          if (k) report(k, self.responseText);
        });
      } catch (e) {}
      return oSend.apply(this, arguments);
    };
  } catch (e) {}
  try {
    var of = window.fetch;
    if (of) window.fetch = function(){
      var u = (arguments[0] && arguments[0].url) || arguments[0];
      return of.apply(this, arguments).then(function(r){
        try { var k = kindOf(u); if (k) r.clone().text().then(function(t){ report(k, t); }); } catch (e) {}
        return r;
      });
    };
  } catch (e) {}
})();
"""
    }
}
