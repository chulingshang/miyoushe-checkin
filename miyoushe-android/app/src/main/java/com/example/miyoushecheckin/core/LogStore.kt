package com.example.miyoushecheckin.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 签到记录存储：保存每次签到领取的物品，供日志页展示。
 */
class LogStore(context: Context) {

    private val prefs = context.getSharedPreferences("mys_logs", Context.MODE_PRIVATE)

    /** 一条签到记录。 */
    data class Entry(
        val date: String,     // yyyy-MM-dd
        val game: String,     // 游戏名
        val role: String,     // 角色名
        val reward: String,   // 奖励，如「原石 ×60」
        val time: String,     // HH:mm
        val totalDay: Int,
        val source: String = RewardLogic.SOURCE_UNKNOWN, // response / table / unknown
    )

    /** 读取全部记录（新→旧）。 */
    fun all(): List<Entry> {
        val raw = prefs.getString("entries", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (e: Exception) { JSONArray() }
        val list = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                Entry(
                    date = o.optString("date"),
                    game = o.optString("game"),
                    role = o.optString("role"),
                    reward = o.optString("reward"),
                    time = o.optString("time"),
                    totalDay = o.optInt("totalDay"),
                    source = o.optString("source", RewardLogic.SOURCE_UNKNOWN),
                )
            )
        }
        return list
    }

    /** 追加一条记录（同一天同一游戏同一角色只保留一条）。 */
    fun add(entry: Entry) {
        val list = all().toMutableList()
        val index = list.indexOfFirst {
            it.date == entry.date && it.game == entry.game && it.role == entry.role
        }
        if (index >= 0) {
            if (!RewardLogic.shouldReplace(list[index].source, entry.source)) return
            list.removeAt(index)
        }
        list.add(0, entry)
        save(list.take(500))
    }

    /** 旧版把默认奖励写进了日志。当前月能用奖励表重新映射的旧记录就修正一次。 */
    fun repairCurrentMonth(awardsByLabel: Map<String, List<MysApi.Award>>) {
        if (awardsByLabel.isEmpty()) return
        val prefix = today().substring(0, 7)
        val list = all().toMutableList()
        var changed = false
        for (i in list.indices) {
            val e = list[i]
            if (!e.date.startsWith(prefix) || e.source != RewardLogic.SOURCE_UNKNOWN) continue
            val text = RewardLogic.fromTable(awardsByLabel[e.game], e.totalDay) ?: continue
            if (e.reward != text || e.source != RewardLogic.SOURCE_TABLE) {
                list[i] = e.copy(reward = text, source = RewardLogic.SOURCE_TABLE)
                changed = true
            }
        }
        if (changed) save(list.take(500))
    }

    private fun save(list: List<Entry>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject()
                    .put("date", e.date)
                    .put("game", e.game)
                    .put("role", e.role)
                    .put("reward", e.reward)
                    .put("time", e.time)
                    .put("totalDay", e.totalDay)
                    .put("source", e.source)
            )
        }
        prefs.edit().putString("entries", arr.toString()).apply()
    }

    /** 今天是否已有该游戏的记录。 */
    fun hasToday(game: String): Boolean {
        val today = today()
        return all().any { it.date == today && it.game == game }
    }

    /** 今天的记录。 */
    fun todayEntries(): List<Entry> {
        val today = today()
        return all().filter { it.date == today }
    }

    /** 本月记录数。 */
    fun monthCount(): Int {
        val prefix = today().substring(0, 7)
        return all().count { it.date.startsWith(prefix) }
    }

    /** 本月各游戏次数。 */
    fun monthByGame(): Map<String, Int> {
        val prefix = today().substring(0, 7)
        return all().filter { it.date.startsWith(prefix) }
            .groupingBy { it.game }
            .eachCount()
    }

    /** 连续签到天数（按有记录的自然日倒推）。 */
    fun streak(): Int {
        val days = all().map { it.date }.toSet()
        if (days.isEmpty()) return 0
        var count = 0
        val cal = Calendar.getInstance()
        // 如果今天还没签到，从昨天开始算
        if (!days.contains(fmt(cal.time))) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        while (days.contains(fmt(cal.time))) {
            count++
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return count
    }

    companion object {
        private val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        private val timeFmt = SimpleDateFormat("HH:mm", Locale.CHINA)

        fun today(): String = dateFmt.format(Date())
        fun nowTime(): String = timeFmt.format(Date())
        fun fmt(d: Date): String = dateFmt.format(d)

        /** 把 yyyy-MM-dd 转成「12 月 4 日」。 */
        fun prettyDate(date: String): String {
            return try {
                val parts = date.split("-")
                "${parts[1].toInt()} 月 ${parts[2].toInt()} 日"
            } catch (e: Exception) {
                date
            }
        }

        /** 今天 / 昨天 / 日期。 */
        fun dayLabel(date: String): String {
            val today = today()
            if (date == today) return "今天"
            val cal = Calendar.getInstance()
            cal.add(Calendar.DAY_OF_YEAR, -1)
            if (date == fmt(cal.time)) return "昨天"
            return prettyDate(date)
        }
    }
}
