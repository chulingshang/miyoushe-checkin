package com.example.miyoushecheckin.core

/**
 * 签到执行器：遍历游戏与角色，返回结构化结果。
 *
 * 已签到的角色同样返回 signed=true 并带上当天真实奖励，
 * 这样「今天已经签过」也能正确显示并写入日志。
 */
class CheckinRunner(
    private val api: MysApi,
    private val store: CredStore,
) {

    data class RoleResult(
        val game: String,
        val label: String,
        val role: String,
        val uid: String,
        val signed: Boolean,
        val alreadySigned: Boolean,
        val totalSignDay: Int,
        val message: String,
        val resigned: Boolean = false,
        val reward: String = "",
    )

    data class Summary(val ok: Boolean, val results: List<RoleResult>, val error: String? = null)

    fun run(): Summary {
        if (!store.isLoggedIn()) return Summary(false, emptyList(), "尚未登录，请先扫码登录")

        val results = ArrayList<RoleResult>()
        val deviceId = store.deviceId

        for (game in MysApi.GAMES) {
            val roles = try {
                api.listRoles(deviceId, game)
            } catch (e: Exception) {
                results.add(RoleResult(game.key, game.label, "", "", false, false, 0,
                    "获取角色失败：${e.message}"))
                continue
            }
            if (roles.isEmpty()) {
                results.add(RoleResult(game.key, game.label, "", "", false, false, 0,
                    "该游戏没有绑定角色。"))
                continue
            }

            // 该游戏的当月奖励表（首次用到时查一次）
            var awards: List<MysApi.Award>? = null
            fun rewardAt(day: Int): String {
                if (awards == null) awards = api.listAwards(deviceId, game)
                val list = awards ?: emptyList()
if (list.isEmpty()) {
                    return "${defaultReward(game.key)}（奖励表未取到：${api.lastAwardsError}）"
                }
                // total_sign_day 是「累计」天数，会远超 30；必须按列表长度取模，
                // 否则 coerce 之后永远停在同一项，导致每天的奖励看起来一模一样。
                // total_sign_day 是「当月」已签天数（1-based），对应 awards[day - 1]
                val idx = (day - 1).coerceIn(0, list.size - 1)
                val a = list[idx]
                return "${a.name} ×${a.cnt}"
            }

            /** 从签到接口的 data.awards 里取本次实际领取的奖励。 */
            fun rewardFromResponse(data: org.json.JSONObject?): String? {
                val arr = data?.optJSONArray("awards") ?: return null
                // 只有恰好 1 项才当作「本次领取的奖励」；多项很可能是整月奖励表
                if (arr.length() != 1) return null
                val a = arr.optJSONObject(0) ?: return null
                val name = a.optString("name")
                if (name.isBlank()) return null
                return "$name ×${a.optInt("cnt", 1)}"
            }

            for (role in roles) {
                try {
                    val info = api.signInfo(deviceId, game, role)
                    val infoData = info.optJSONObject("data")
                    val isSign = infoData?.optBoolean("is_sign") ?: false
                    val total = infoData?.optInt("total_sign_day") ?: 0

                    if (isSign) {
                        // 已经签过：signed=true，奖励取当天对应的那一份
                        results.add(RoleResult(
                            game.key, game.label, role.nickname, role.uid,
                            signed = true, alreadySigned = true, totalSignDay = total,
                            message = "今天已签到", reward = rewardAt(total),
                        ))
                        continue
                    }

                    val sign = api.doSign(deviceId, game, role)
                    val retcode = sign.optInt("retcode")
                    val data = sign.optJSONObject("data")

                    when {
                        retcode == 0 && (data?.optInt("success") ?: -1) == 0 -> {
                            val newTotal = data?.optInt("total_sign_day") ?: total
                            // 优先用接口返回的真实奖励，取不到再按天数推算
                            val reward = rewardFromResponse(data) ?: rewardAt(newTotal)
                            results.add(RoleResult(
                                game.key, game.label, role.nickname, role.uid,
                                signed = true, alreadySigned = false, totalSignDay = newTotal,
                                message = "签到成功（第 ${java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_MONTH)} 天）", reward = reward,
                            ))
                        }
                        retcode == 0 && (data?.optBoolean("is_risk") ?: false) -> {
                            results.add(RoleResult(
                                game.key, game.label, role.nickname, role.uid,
                                signed = false, alreadySigned = false, totalSignDay = total,
                                message = "触发风控验证码，请在米游社 App 手动签到一次",
                            ))
                        }
                        else -> {
                            results.add(RoleResult(
                                game.key, game.label, role.nickname, role.uid,
                                signed = false, alreadySigned = false, totalSignDay = total,
                                message = "签到失败（retcode $retcode）：${sign.optString("message")}",
                            ))
                        }
                    }
                } catch (e: Exception) {
                    results.add(RoleResult(
                        game.key, game.label, role.nickname, role.uid,
                        signed = false, alreadySigned = false, totalSignDay = 0,
                        message = "异常：${e.message}",
                    ))
                }
            }
        }
        return Summary(true, results)
    }

    /**
     * 检测并重签：对已签到的角色强制再签一次。
     */
    fun checkAndResign(): Summary {
        if (!store.isLoggedIn()) return Summary(false, emptyList(), "尚未登录，请先登录")

        val results = ArrayList<RoleResult>()
        val deviceId = store.deviceId

        for (game in MysApi.GAMES) {
            val roles = try {
                api.listRoles(deviceId, game)
            } catch (e: Exception) {
                results.add(RoleResult(game.key, game.label, "", "", false, false, 0,
                    "获取角色失败：${e.message}"))
                continue
            }
            if (roles.isEmpty()) {
                results.add(RoleResult(game.key, game.label, "", "", false, false, 0,
                    "该游戏没有绑定角色。"))
                continue
            }

            var awards: List<MysApi.Award>? = null
            fun rewardAt(day: Int): String {
                if (awards == null) awards = api.listAwards(deviceId, game)
                val list = awards ?: emptyList()
if (list.isEmpty()) {
                    return "${defaultReward(game.key)}（奖励表未取到：${api.lastAwardsError}）"
                }
                // total_sign_day 是「当月」已签天数（1-based），对应 awards[day - 1]
                val idx = (day - 1).coerceIn(0, list.size - 1)
                val a = list[idx]
                return "${a.name} ×${a.cnt}"
            }

            fun rewardFromResponse(data: org.json.JSONObject?): String? {
                val arr = data?.optJSONArray("awards") ?: return null
                // 只有恰好 1 项才当作「本次领取的奖励」；多项很可能是整月奖励表
                if (arr.length() != 1) return null
                val a = arr.optJSONObject(0) ?: return null
                val name = a.optString("name")
                if (name.isBlank()) return null
                return "$name ×${a.optInt("cnt", 1)}"
            }

            for (role in roles) {
                try {
                    val info = api.signInfo(deviceId, game, role)
                    val infoData = info.optJSONObject("data")
                    val wasSigned = infoData?.optBoolean("is_sign") ?: false
                    val total = infoData?.optInt("total_sign_day") ?: 0

                    val sign = api.doSign(deviceId, game, role)
                    val retcode = sign.optInt("retcode")
                    val data = sign.optJSONObject("data")

                    when {
                        retcode == 0 && (data?.optInt("success") ?: -1) == 0 -> {
                            val newTotal = data?.optInt("total_sign_day") ?: total
                            val reward = rewardFromResponse(data) ?: rewardAt(newTotal)
                            results.add(RoleResult(
                                game.key, game.label, role.nickname, role.uid,
                                signed = true, alreadySigned = wasSigned, totalSignDay = newTotal,
                                message = if (wasSigned) "已重新签到" else "签到成功",
                                resigned = true, reward = reward,
                            ))
                        }
                        else -> {
                            results.add(RoleResult(
                                game.key, game.label, role.nickname, role.uid,
                                signed = wasSigned, alreadySigned = wasSigned, totalSignDay = total,
                                message = "重签失败（retcode $retcode）：${sign.optString("message")}",
                                resigned = true,
                            ))
                        }
                    }
                } catch (e: Exception) {
                    results.add(RoleResult(game.key, game.label, role.nickname, role.uid,
                        false, false, 0, "重签异常：${e.message}", resigned = true))
                }
            }
        }
        return Summary(true, results)
    }

    companion object {
        /** 各游戏签到的兜底奖励名（查不到奖励表时用）。 */
        fun defaultReward(gameKey: String): String = when (gameKey) {
            "genshin" -> "原石 ×60"
            "star_rail" -> "星琼 ×20"
            "zzz" -> "菲林 ×20"
            "honkai3" -> "水晶 ×30"
            else -> "已领取"
        }

        fun toText(s: Summary): String {
            if (!s.ok) return s.error ?: "签到失败"
            val sb = StringBuilder()
            for (r in s.results) {
                sb.append("· ").append(r.label)
                if (r.uid.isNotBlank()) sb.append("（").append(r.role).append("）")
                sb.append("：").append(r.message)
                if (r.signed && r.totalSignDay > 0) sb.append(" 累计 ").append(r.totalSignDay).append(" 天")
                sb.append("\n")
            }
            return sb.toString()
        }
    }
}
