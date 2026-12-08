package com.example.miyoushecheckin

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import com.example.miyoushecheckin.databinding.DialogChangelogBinding
import com.example.miyoushecheckin.databinding.ItemChangelogBinding

/**
 * 更新公告弹窗。
 *
 * 按版本号只弹一次：用户点「知道了」后记住该版本，下次启动不再打扰。
 */
object Changelog {

    private const val PREFS = "mys_changelog"
    private const val KEY_SEEN = "seen_version"

    /** 当前版本的更新条目：标题 + 说明。 */
    data class Entry(val title: String, val desc: String, val highlight: Boolean = false)

    /** 公告版本号：改了才重新弹，与 build.gradle 的 versionName 保持一致。 */
    const val VERSION = "1.1.4"

    val entries = listOf(
        Entry(
            "首页改成一屏显示",
            "账号、今日签到、四个游戏、手动签到、签到时间、权限入口和页脚口号全部收进一屏，不用再上下滑动；小屏手机也做了适配。日志页仍可滚动查看历史。",
            highlight = true,
        ),
        Entry(
            "新增后台权限引导",
            "首页「每日签到时间」下方可进入引导页，列出国产手机需要的四项权限（自启动、后台运行、通知、电池优化），并可直接跳转设置页。",
            highlight = true,
        ),
        Entry(
            "修复「忽略电池优化」点击无反应",
            "补上 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 权限声明，并加了三级降级：授权弹窗 → 电池优化列表 → 手动路径提示。",
        ),
        Entry(
            "自动签到修复",
            "开关默认开启、按绝对时刻排队、执行完自动排下一次；新增开机自启恢复，失败也不再停摆。",
        ),
        Entry(
            "签到奖励显示修复",
            "移除了会破坏响应的 gzip 请求头，奖励按当月天数正确对应，能读到当天真实领取的物品。",
        ),
    )

    /** 是否需要展示（当前版本没看过）。 */
    fun shouldShow(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SEEN, "") != VERSION
    }

    /** 标记当前版本已读。 */
    fun markSeen(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SEEN, VERSION)
            .apply()
    }

    /**
     * 展示更新公告。
     * @param force true 时忽略「已读」记录，用于设置里手动打开
     */
    fun show(context: Context, force: Boolean = false) {
        if (!force && !shouldShow(context)) return

        val binding = DialogChangelogBinding.inflate(LayoutInflater.from(context))
        binding.tvVersion.text = "v$VERSION"

        val inflater = LayoutInflater.from(context)
        for (entry in entries) {
            val row = ItemChangelogBinding.inflate(inflater, binding.changelogItems, false)
            row.tvTitle.text = entry.title
            row.tvDesc.text = entry.desc
            if (entry.highlight) {
                row.tvTitle.setTextColor(
                    androidx.core.content.ContextCompat.getColor(context, R.color.primary)
                )
            } else {
                row.dot.setBackgroundColor(
                    androidx.core.content.ContextCompat.getColor(context, R.color.line2)
                )
            }
            binding.changelogItems.addView(row.root)
        }

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(binding.root)
        dialog.setCanceledOnTouchOutside(true)

        binding.btnChangelogOk.setOnClickListener {
            markSeen(context)
            dialog.dismiss()
        }

        dialog.show()
        // 宽度占屏幕 88%，高度自适应
        val metrics = context.resources.displayMetrics
        dialog.window?.setLayout(
            (metrics.widthPixels * 0.88f).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }
}
