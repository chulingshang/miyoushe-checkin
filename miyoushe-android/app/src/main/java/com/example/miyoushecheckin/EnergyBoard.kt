package com.example.miyoushecheckin

import android.app.Activity
import android.appwidget.*
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import com.example.miyoushecheckin.core.NoteStore
import java.text.SimpleDateFormat
import java.util.*

internal class EnergyBoard(private val a: MainActivity, private val online: Stamina) {
    private var panelRef: LinearLayout? = null
    private val prefs = a.getSharedPreferences("energy_board", Context.MODE_PRIVATE)

    private val host = AppWidgetHost(a, 118)
    private val manager = AppWidgetManager.getInstance(a)
    private val pkg = "com.mihoyo.hyperion"
    private val ids get() = prefs.getStringSet("widgets", emptySet()).orEmpty().toMutableSet()
    private val pending get() = prefs.getInt("pending", -1)
    private lateinit var root: LinearLayout
    private var listening = false

    private fun dp(i: Int) = (a.resources.displayMetrics.density * i).toInt()
    private fun toast(msg: String) = Toast.makeText(a, msg, Toast.LENGTH_LONG).show()
    private fun label(s: String, size: Int = 14, color: Int = R.color.text2) = TextView(a).apply {
        text = s; textSize = size.toFloat(); setTextColor(a.getColor(color))
        setPadding(dp(6), dp(8), dp(6), dp(8))
        if (size >= 18) setTypeface(android.graphics.Typeface.DEFAULT_BOLD, android.graphics.Typeface.BOLD_ITALIC)
    }
    private fun button(s: String, block: () -> Unit) = label(s, 14, R.color.primary).apply {
        minHeight = dp(44); gravity = Gravity.CENTER; isFocusable = true
        setBackgroundResource(R.drawable.bg_btn_ghost); setOnClickListener { block() }
    }

    fun hide() {
        online.hide()
        if (listening) runCatching { host.stopListening() }
        listening = false
    }

    fun show(container: LinearLayout) {
        root = container
        hide(); root.removeAllViews()

        val panel = panelRef ?: LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }.also { panelRef = it }
        (panel.parent as? ViewGroup)?.removeView(panel)
        root.addView(panel)
        online.show(panel)
        if (ids.isNotEmpty()) {
            val widgets = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            root.addView(button("已添加的组件") { if (widgets.childCount == 0) buildWidgets(widgets) })
            root.addView(widgets)
        }
    }

    private fun buildWidgets(container: LinearLayout) {
        container.addView(button("＋ 添加官方组件") { choose() })
        val list = ids.mapNotNull { it.toIntOrNull() }.sorted()
        if (list.isEmpty()) {
            container.addView(label("如果米游社的卡片在你桌面是系统自带卡片，它没有标准安卓组件，这里就加不进来——用上面的「打开官方便笺」即可。"))
            return
        }
        listening = runCatching { host.startListening() }.isSuccess
        if (!listening) container.addView(label("系统未允许接收组件更新，可点“刷新”手动重读。"))

        for (id in list) {
            val info = runCatching { manager.getAppWidgetInfo(id) }.getOrNull()
            val row = LinearLayout(a)
            row.addView(
                label(info?.loadLabel(a.packageManager)?.toString() ?: "组件不可用", 15, R.color.text),
                LinearLayout.LayoutParams(0, -2, 1f)
            )
            row.addView(button("刷新") { refresh(id); show(root) })
            row.addView(button("移除") { confirm("仅从本页移除这个组件？") { release(id); show(root) } })
            container.addView(row)

            if (info == null || info.provider.packageName != pkg) {
                container.addView(label("该组件已失效，请移除后重新添加。"))
                continue
            }
            runCatching {
                val view = host.createView(a, id, info)
                val width = (a.resources.displayMetrics.widthPixels / a.resources.displayMetrics.density).toInt() - 32
                val height = (width.toFloat() * info.minHeight / info.minWidth.coerceAtLeast(1)).toInt().coerceIn(150, 460)
                container.addView(view, -1, dp(height))
                view.updateAppWidgetSize(null, width, height, width, height)
            }.onFailure { container.addView(label("系统无法在本页展示该组件，请到桌面查看。")) }
        }
    }

    /** 组件自己决定刷新时机；改动 options 会触发 onAppWidgetOptionsChanged，多数厂商组件借此重读。 */
    private fun refresh(id: Int) {
        val info = runCatching { manager.getAppWidgetInfo(id) }.getOrNull() ?: return
        val width = (a.resources.displayMetrics.widthPixels / a.resources.displayMetrics.density).toInt() - 32
        val height = (width.toFloat() * info.minHeight / info.minWidth.coerceAtLeast(1)).toInt().coerceIn(150, 460)
        runCatching {
            manager.updateAppWidgetOptions(id, Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
            })
        }.onFailure { toast("该组件不支持手动刷新，请到桌面查看") }
    }

    private fun confirm(message: String, block: () -> Unit) {
        AlertDialog.Builder(a).setMessage(message)
            .setNegativeButton("取消", null).setPositiveButton("移除") { _, _ -> block() }.show()
    }

    private fun choose() {
        val options = runCatching {
            manager.installedProviders.filter {
                it.provider.packageName == pkg &&
                    it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0
            }
        }.getOrDefault(emptyList())
        if (options.isEmpty()) {
            toast("没有找到米游社的标准安卓组件。若你的桌面卡片是系统自带卡片，它无法嵌入其他应用。")
            return
        }
        val names = options.map { "${it.loadLabel(a.packageManager)}  ·  ${it.minWidth} × ${it.minHeight}" }.toTypedArray()
        AlertDialog.Builder(a).setTitle("选择米游社组件").setItems(names) { _, i ->
            runCatching {
                if (pending >= 0) release(pending)
                val id = host.allocateAppWidgetId(); prefs.edit().putInt("pending", id).apply()
                val provider = options[i].provider
                if (manager.bindAppWidgetIdIfAllowed(id, provider)) configure(id)
                else a.startActivityForResult(
                    Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider), 811
                )
            }.onFailure { abort() }
        }.show()
    }

    private fun release(id: Int) {
        if (id < 0) return
        runCatching { host.deleteAppWidgetId(id) }
        val next = ids; next.remove(id.toString())
        val e = prefs.edit().putStringSet("widgets", next)
        if (pending == id) e.remove("pending")
        e.apply()
    }

    private fun abort() { release(pending); toast("组件未添加") }

    private fun configure(id: Int) {
        val info = requireNotNull(manager.getAppWidgetInfo(id)); require(info.provider.packageName == pkg)
        if (info.configure != null) host.startAppWidgetConfigureActivityForResult(a, id, 0, 812, null) else save(id)
    }

    private fun save(id: Int) {
        require(manager.getAppWidgetInfo(id)?.provider?.packageName == pkg)
        val next = ids; next.add(id.toString())
        prefs.edit().putStringSet("widgets", next).remove("pending").apply()
        if (::root.isInitialized) show(root)
    }

    fun result(request: Int, result: Int) {
        val id = pending
        if (id < 0) return
        if (result != Activity.RESULT_OK) { abort(); return }
        runCatching { if (request == 811) configure(id) else save(id) }.onFailure { abort() }
    }
}
