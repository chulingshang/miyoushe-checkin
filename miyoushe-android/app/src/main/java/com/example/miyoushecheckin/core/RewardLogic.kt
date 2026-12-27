package com.example.miyoushecheckin.core

import org.json.JSONObject

/** 签到奖励的解析规则：只认接口明确给出的奖励，查不到就显示待确认。 */
internal object RewardLogic {
    const val PENDING = "奖励待确认"
    const val SOURCE_RESPONSE = "response"
    const val SOURCE_TABLE = "table"
    const val SOURCE_UNKNOWN = "unknown"

    fun fromTable(awards: List<MysApi.Award>?, day: Int?): String? {
        if (day == null || day <= 0 || awards == null) return null
        val award = awards.getOrNull(day - 1) ?: return null
        if (award.name.isBlank() || award.cnt <= 0) return null
        return "${award.name} ×${award.cnt}"
    }

    fun fromResponse(data: JSONObject?): String? {
        val arr = data?.optJSONArray("awards") ?: return null
        if (arr.length() != 1) return null
        val award = arr.optJSONObject(0) ?: return null
        val name = award.optString("name")
        val cnt = award.optInt("cnt", -1)
        if (name.isBlank() || cnt <= 0) return null
        return "$name ×$cnt"
    }

    /** 真实签到响应优先；查表只覆盖旧的未知/默认值，不覆盖已确认的真实奖励。 */
    fun shouldReplace(oldSource: String, newSource: String): Boolean = when {
        newSource == SOURCE_RESPONSE -> true
        oldSource == SOURCE_RESPONSE -> false
        newSource == SOURCE_TABLE -> oldSource != SOURCE_TABLE
        else -> false
    }
}
