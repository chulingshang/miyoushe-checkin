package com.example.miyoushecheckin.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 官方便笺网页读到的体力快照。
 * 只存最近一次成功读到的数字，供首页展示「上次读取」。
 */
class NoteStore(context: Context) {

    private val prefs = context.getSharedPreferences("mys_note", Context.MODE_PRIVATE)

    data class Item(
        val game: String,
        val uid: String,
        val current: Int,
        val limit: Int,
        val recover: Long,
    )

    var snapshotAt: Long
        get() = prefs.getLong("at", 0L)
        private set(value) = prefs.edit().putLong("at", value).apply()

    fun read(): List<Item> {
        val raw = prefs.getString("items", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Item(
                    o.optString("game"),
                    o.optString("uid"),
                    o.optInt("current"),
                    o.optInt("max"),
                    o.optLong("recover", -1),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(items: List<Item>) {
        if (items.isEmpty()) return
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().apply {
                put("game", it.game)
                put("uid", it.uid)
                put("current", it.current)
                put("max", it.limit)
                put("recover", it.recover)
            })
        }
        prefs.edit().putString("items", arr.toString()).putLong("at", System.currentTimeMillis()).apply()
    }

    fun clear() = prefs.edit().clear().apply()
}
