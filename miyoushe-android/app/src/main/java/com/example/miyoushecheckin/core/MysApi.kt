package com.example.miyoushecheckin.core

import org.json.JSONObject

/**
 * 米游社签到业务 API。
 */
class MysApi(private val client: MysClient) {

    /** 游戏签到配置（接口已实测验证）。 */
    data class Game(
        val key: String,
        val label: String,
        val biz: String,
        val actId: String,
        val signgame: String,
        val base: String,
        val homePath: String,
        val infoPath: String,
        val signPath: String,
        /** 是否发送 x-rpc-signgame 头；崩坏3 等老游戏不发（多发会被拒）。 */
        val sendSigngame: Boolean = true,
    )

    /** 一条签到奖励。 */
    data class Award(val name: String, val cnt: Int)

    companion object {
        // 路径统一带游戏代号：/event/luna/{game}/{home|info|sign}
        val GAMES = listOf(
            Game("genshin", "原神", "hk4e_cn", "e202311201442471", "hk4e",
                MysClient.TAKUMI,
                "/event/luna/hk4e/home", "/event/luna/hk4e/info", "/event/luna/hk4e/sign"),
            Game("star_rail", "崩坏：星穹铁道", "hkrpg_cn", "e202304121516551", "hkrpg",
                MysClient.TAKUMI,
                "/event/luna/hkrpg/home", "/event/luna/hkrpg/info", "/event/luna/hkrpg/sign"),
            Game("zzz", "绝区零", "nap_cn", "e202406242138391", "zzz",
                MysClient.NAP,
                "/event/luna/zzz/home", "/event/luna/zzz/info", "/event/luna/zzz/sign"),
            Game("honkai3", "崩坏3", "bh3_cn", "e202306201626331", "bh3",
                MysClient.TAKUMI,
                "/event/luna/bh3/home", "/event/luna/bh3/info", "/event/luna/bh3/sign",
                sendSigngame = false),
        )
    }

    // --- 扫码登录 ---

    fun createQrLogin(deviceId: String): JSONObject {
        val body = JSONObject().put("app_id", DsSigner.APP_ID).put("device", deviceId)
        return client.post(
            "${MysClient.PASSPORT}/account/ma-cn-passport/web/createQRLogin",
            deviceId, MysClient.REFERER_PASSPORT, body, passport = true,
        )
    }

    fun queryQrLoginStatus(deviceId: String, ticket: String): JSONObject {
        val body = JSONObject().put("ticket", ticket)
        return client.post(
            "${MysClient.PASSPORT}/account/ma-cn-passport/web/queryQRLoginStatus",
            deviceId, MysClient.REFERER_PASSPORT, body, passport = true,
        )
    }

    // --- 账号昵称 ---

    /**
     * 社区账号昵称（首页显示账号主人，而不是写死的名字）。
     * getUserFullInfo 是公开资料接口，返回 data.user_info.nickname；
     * 失败返回空串，调用方回退显示「账号 UID」。
     */
    fun accountNickname(deviceId: String, uid: String): String {
        val data = client.get(
            "${MysClient.BBS}/user/api/getUserFullInfo?uid=$uid",
            deviceId, MysClient.REFERER_BBS,
        )
        if (data.optInt("retcode") != 0) return ""
        return data.optJSONObject("data")?.optJSONObject("user_info")?.optString("nickname") ?: ""
    }

    // --- 实时便笺（App 会话 stoken） ---

    /**
     * 官方实时体力 widget。它按 stoken 所属账号返回，不含可依赖的角色 UID；调用方必须
     * 先确认该游戏只有一个已绑定 UID，才能把结果显示在角色卡上。
     */
    fun gameRecordWidget(gameKey: String, deviceId: String, mid: String, stoken: String, roleUid: String? = null, roleServer: String? = null): JSONObject {
        val cookie = "mid=$mid; stoken=$stoken"
        val url: String
        val signgame: String?
        val extra: Map<String, String>
        when (gameKey) {
            "genshin" -> {
                url = "https://api-takumi-record.mihoyo.com/game_record/genshin/aapi/widget/v2?game_id=2" +
                    (if (roleUid.isNullOrBlank()) "" else "&role_id=$roleUid&server=$roleServer")
                signgame = null
                extra = emptyMap()
            }
            "star_rail" -> {
                url = "https://api-takumi-record.mihoyo.com/game_record/app/hkrpg/aapi/widget"
                // 星铁 widget 只认 DS2 + 旧版 app 头（DS1 会 -10001），单独走一条请求
                return client.getWidgetDs2(url, deviceId, cookie)
            }
            "zzz" -> {
                url = "https://api-takumi-record.mihoyo.com/event/game_record_zzz/api/zzz/widget"
                signgame = "zzz"
                extra = mapOf("x-rpc-game_biz" to "nap_cn", "x-rpc-platform" to "2")
            }
            else -> error("unsupported game widget: $gameKey")
        }
        return client.getWithCookie(url, deviceId, cookie, MysClient.REFERER_APP, signgame, "2", extra)
    }

    fun genshinWidget(deviceId: String, mid: String, stoken: String): JSONObject =
        gameRecordWidget("genshin", deviceId, mid, stoken)

    // --- 角色 ---

    fun listRoles(deviceId: String, game: Game): List<Role> {
        val data = client.get(
            "${MysClient.TAKUMI}/binding/api/getUserGameRolesByCookie?game_biz=${game.biz}",
            deviceId, MysClient.REFERER_ACT,
        )
        val list = data.optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
        val roles = ArrayList<Role>()
        for (i in 0 until list.length()) {
            val r = list.optJSONObject(i) ?: continue
            roles.add(Role(
                uid = r.optString("game_uid"),
                region = r.optString("region"),
                nickname = r.optString("nickname"),
                level = r.optInt("level"),
            ))
        }
        return roles
    }

    data class Role(val uid: String, val region: String, val nickname: String, val level: Int)

    // --- 签到 ---

    fun signInfo(deviceId: String, game: Game, role: Role): JSONObject {
        val q = "lang=zh-cn&act_id=${game.actId}&region=${role.region}&uid=${role.uid}"
        val sg = if (game.sendSigngame) game.signgame else null
        return client.get("${game.base}${game.infoPath}?$q", deviceId, MysClient.REFERER_ACT, sg)
    }

    fun doSign(deviceId: String, game: Game, role: Role): JSONObject {
        val body = JSONObject()
            .put("lang", "zh-cn")
            .put("act_id", game.actId)
            .put("region", role.region)
            .put("uid", role.uid)
        val sg = if (game.sendSigngame) game.signgame else null
        return client.post("${game.base}${game.signPath}", deviceId, MysClient.REFERER_ACT, body, sg)
    }

    /**
     * 当月签到奖励列表（30 天），用于把「第 N 天」映射成具体物品。
     * 失败时返回空列表，调用方回退到默认奖励名。
     */
    /** 最近一次 listAwards 的失败原因（诊断用）。 */
    var lastAwardsError: String = ""
        private set

    fun listAwards(deviceId: String, game: Game): List<Award> {
        lastAwardsError = ""
        val sg = if (game.sendSigngame) game.signgame else null
        val data = try {
            client.get(
                "${game.base}${game.homePath}?lang=zh-cn&act_id=${game.actId}",
                deviceId, MysClient.REFERER_ACT, sg,
            )
        } catch (e: Exception) {
            lastAwardsError = "请求异常 ${e.message}｜原始响应: ${client.lastRaw.take(100)}"
            return emptyList()
        }
        val code = data.optInt("retcode", -1)
        if (code != 0) {
            lastAwardsError = "retcode=$code ${data.optString("message")}"
            return emptyList()
        }
        val arr = data.optJSONObject("data")?.optJSONArray("awards")
        if (arr == null) {
            lastAwardsError = "响应无 awards 字段"
            return emptyList()
        }
        val list = ArrayList<Award>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name")
            if (name.isBlank()) continue
            list.add(Award(name, o.optInt("cnt", 1)))
        }
        if (list.isEmpty()) lastAwardsError = "awards 解析为空"
        return list
    }
}
