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
        val rewardSource: String = RewardLogic.SOURCE_UNKNOWN,
    )

    data class Summary(
        val ok: Boolean,
        val results: List<RoleResult>,
        val error: String? = null,
        val awardsByLabel: Map<String, List<MysApi.Award>> = emptyMap(),
    )

    private fun positiveInt(obj: org.json.JSONObject?, name: String): Int? =
        obj?.optInt(name, 0)?.takeIf { it > 0 }

    fun run(): Summary {
        if (!store.isLoggedIn()) return Summary(false, emptyList(), "尚未登录，请先扫码登录")

        val results = ArrayList<RoleResult>()
        val awardsByLabel = mutableMapOf<String, List<MysApi.Award>>()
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

            // 该游戏的当月奖励表；保留原始顺序，查不到/越界时不猜。
            val awards = api.listAwards(deviceId, game)
            awardsByLabel[game.label] = awards
            fun rewardAt(day: Int?): String? = RewardLogic.fromTable(awards, day)

            for (role in roles) {
                try {
                    val info = api.signInfo(deviceId, game, role)
                    val infoData = info.optJSONObject("data")
                    val infoCode = info.optInt("retcode", -1)
                    if (infoCode != 0) {
                        results.add(RoleResult(game.key, game.label, role.nickname, role.uid,
                            false, false, 0, "查询签到状态失败（retcode $infoCode）"))
                        continue
                    }
                    val isSign = infoData?.optBoolean("is_sign") ?: false
                    val total = positiveInt(infoData, "total_sign_day") ?: 0

                    if (isSign) {
                        // 已经签过：没有本次响应时只能查表推算，不能覆盖已确认的真实奖励。
                        val reward = rewardAt(total)
                        results.add(RoleResult(
                            game.key, game.label, role.nickname, role.uid,
                            signed = true, alreadySigned = true, totalSignDay = total,
                            message = "今天已签到", reward = reward ?: RewardLogic.PENDING,
                            rewardSource = if (reward != null) RewardLogic.SOURCE_TABLE else RewardLogic.SOURCE_UNKNOWN,
                        ))
                        continue
                    }

                    val sign = api.doSign(deviceId, game, role)
                    val retcode = sign.optInt("retcode", -1)
                    val data = sign.optJSONObject("data")
                    val success = data?.optInt("success", -1)
                    val risk = data?.optBoolean("is_risk", false) == true

                    when {
                        retcode == 0 && !risk && success == 0 -> {
                            val confirmed = positiveInt(data, "total_sign_day")
                                ?: total.takeIf { it > 0 }
                                ?: runCatching {
                                    val again = api.signInfo(deviceId, game, role)
                                    val againData = again.optJSONObject("data")
                                    if (again.optInt("retcode", -1) == 0 && againData?.optBoolean("is_sign") == true)
                                        positiveInt(againData, "total_sign_day") else null
                                }.getOrNull()
                            val newTotal = confirmed ?: total
                            val direct = RewardLogic.fromResponse(data)
                            val table = if (direct == null) rewardAt(confirmed) else null
                            val reward = direct ?: table ?: RewardLogic.PENDING
                            results.add(RoleResult(
                                game.key, game.label, role.nickname, role.uid,
                                signed = true, alreadySigned = false, totalSignDay = newTotal,
                                message = "签到成功（第 ${java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_MONTH)} 天）",
                                reward = reward,
                                rewardSource = when {
                                    direct != null -> RewardLogic.SOURCE_RESPONSE
                                    table != null -> RewardLogic.SOURCE_TABLE
                                    else -> RewardLogic.SOURCE_UNKNOWN
                                },
                            ))
                        }
                        retcode == 0 && risk -> {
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
        return Summary(true, results, awardsByLabel = awardsByLabel)
    }

    /**
     * 检测并重签：对已签到的角色强制再签一次。
     */
    fun checkAndResign(): Summary {
        if (!store.isLoggedIn()) return Summary(false, emptyList(), "尚未登录，请先登录")

        val results = ArrayList<RoleResult>()
        val awardsByLabel = mutableMapOf<String, List<MysApi.Award>>()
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

            val awards = api.listAwards(deviceId, game)
            awardsByLabel[game.label] = awards
            fun rewardAt(day: Int?): String? = RewardLogic.fromTable(awards, day)

            for (role in roles) {
                try {
                    val info = api.signInfo(deviceId, game, role)
                    val infoData = info.optJSONObject("data")
                    val wasSigned = infoData?.optBoolean("is_sign") ?: false
                    val total = positiveInt(infoData, "total_sign_day") ?: 0

                    val sign = api.doSign(deviceId, game, role)
                    val retcode = sign.optInt("retcode", -1)
                    val data = sign.optJSONObject("data")

                    when {
                        retcode == 0 && (data?.optInt("success", -1)) == 0 -> {
                            val newTotal = positiveInt(data, "total_sign_day") ?: total
                            val direct = RewardLogic.fromResponse(data)
                            val table = if (direct == null) rewardAt(newTotal) else null
                            results.add(RoleResult(
                                game.key, game.label, role.nickname, role.uid,
                                signed = true, alreadySigned = wasSigned, totalSignDay = newTotal,
                                message = if (wasSigned) "已重新签到" else "签到成功",
                                resigned = true,
                                reward = direct ?: table ?: RewardLogic.PENDING,
                                rewardSource = when {
                                    direct != null -> RewardLogic.SOURCE_RESPONSE
                                    table != null -> RewardLogic.SOURCE_TABLE
                                    else -> RewardLogic.SOURCE_UNKNOWN
                                },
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
        return Summary(true, results, awardsByLabel = awardsByLabel)
    }

    companion object {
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
