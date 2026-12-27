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
    const val VERSION = "1.2.28"

    val entries = listOf(
        Entry("修复签到奖励记错", "奖励只认签到接口明确返回的物品；查不到时显示「奖励待确认」，不再填原石、星琼、菲林等默认值。已确认的真实奖励不会被后续检查覆盖，本月遗留的错误记录会自动按奖励表修正。", true),
        Entry("自定义常驻通知", "在首页右上角打开通知设置，自由组合签到计划、最近签到结果和三款游戏的体力。", true),
        Entry("体力随时间恢复", "体力页每秒更新倒计时，数值和进度随自然恢复变化。通知按上次读数估算，游戏内消耗后请刷新校准。", true),
        Entry("自动签到常驻通知", "开启自动签到并允许通知后，通知栏会显示下次计划时间或正在签到。点按可返回应用，关闭自动签到后通知消失。", true),
        Entry("星铁体力改用 DS2 签名", "星穹铁道 widget 请求改用 DS2 签名（不带 URL 参数）与旧版客户端请求头，修复实时读取一直报 -10001 的问题。原神、绝区零的读取方式不变。", true),
        Entry("首页显示真实账号", "不再写死开发者名字：首页与日志页显示当前登录账号的昵称和账号ID，换账号登录后自动跟着变；昵称取不到时显示账号ID。", true),
        Entry("体力卡片全新视觉", "体力页的卡片改成 16:9 画面卡：原神是山谷日出，星穹铁道是宇宙，绝区零是赛博天际线。背景里的太阳、恒星、落日会随体力进度升起。卡片中央可以单独刷新，右上角标明「实时」或「缓存」。", true),
        Entry("原神卡片精简", "去掉卡片上的账号便笺说明和角色列表，只保留体力数值、进度条和回满倒计时。", true),
        Entry("原神体力只显示一份", "原神多角色时，官方只按账号返回一份体力。体力页改为只显示这一份账号便笺，并列出账号下的角色；不再按角色分别请求，也不再生成空白角色卡。", true),
        Entry("按角色读取原神体力", "尝试让官方 widget 按角色返回体力。只有确认它真的按角色区分时才写入角色卡，否则仍只显示账号级的一份。", true),
        Entry("原神便笺凭据与指纹", "原神便笺改为发送完整登录凭据与设备指纹，并复用同一枚指纹，不再每次请求更换。星铁、绝区零保持不变。", true),
        Entry("原神便笺请求头对齐", "原神实时便笺改用公开 Android 客户端的同一套请求头，并在失败时显示官方返回文案与是否要求人机验证。星铁、绝区零保持不变。", true),
        Entry("原神分服与树脂估算", "显示天空岛、世界树。角色同步失败时，按该角色上次读数或手动记录估算自然恢复，不含后续消耗。账号便笺仍单独显示。", true),
        Entry("保留原神角色的上次读数", "按角色读取成功后，后续刷新失败会显示上次读数和时间。来源不明的旧数据不会显示到角色卡上。", true),
        Entry("原神账号便笺", "多角色时单独显示账号返回的一份树脂。无法确认所属角色时，不写入任何角色的记录，也不计入角色同步数。", true),
        Entry("星铁按角色查询", "开拓力改为按角色 UID 和所在区服读取。若提示安全验证，请在米游社官方 App 打开对应角色的实时便笺，按提示完成验证后返回刷新。", true),
        Entry("分游戏显示同步结果", "绑定角色读取失败时显示具体原因，其他游戏继续查询。无法确认角色时不再生成空 UID 卡片。", true),
        Entry("体力风控诊断改进", "设备指纹按本地账号、游戏和角色 UID 分开获取；遇到 5003、10041 等安全校验状态时明确提示去官方 App 完成验证。", true),
        Entry("同步失败信息更清楚", "体力同步失败时会显示游戏与接口错误码，便于判断是登录态、接口权限还是网络问题。原神多角色查询继续按角色 UID 请求，避免把账号级数据错配到其他角色。", true),
        Entry("修复原神多角色体力错位", "多角色时改用带角色 UID 的查询；无法取得该角色数据时显示无数据，不再把账号级体力复制到其他角色。", true),
        Entry("体力卡循环切换", "同一游戏有多个角色时，左右滑动都能从末尾回到开头。也可以点页码切换。", true),
        Entry("首页更清晰", "放大游戏图标、游戏名、签到状态和时间。", true),
        Entry("首页与体力卡片", "放大首页游戏名、图标和签到状态。体力页合并为一组卡片，未同步时可按角色手动记录，保留记录来源和时间。", true),
        Entry("修正便笺提示", "角色便笺返回 10041 时保留错误码，不再提示必须验证。其他角色会继续查询。星铁开拓力可在米游社星铁版区的「工具箱 → 战绩 → 实时便笺」查看。", true),
            Entry(
                "网页登录一键恢复签到",
                "米哈游封了第三方登录换取通道后签到会失效。现在在「体力 → 打开官方便笺 → 登录」里登录一次米哈游通行证，App 自动抓回网页登录态，签到立即恢复。",
                highlight = true
            ),
            Entry(
                "签到掉线自助修复",
                "签到失败提示 -100 时不再需要重装：打开便笺页登录一次即可。",
                highlight = true
            ),
        Entry(
            "修复：手机验证码登录后签到失效",
            "验证码登录拿到的是 App 会话（stoken），签到要的是网页会话（cookie_token）。现在登录时会用 login_ticket 顺便换回网页会话，一次把两条通道都拿齐，签到和体力都不耽误。",
            highlight = true,
        ),
        Entry(
            "体力不再依赖角色列表",
            "网页会话过期时角色列表返回 -100，以前整页直接空白。现在只要有 stoken，原神体力照样实时显示，另外单独提示「重新扫码恢复签到」。",
            highlight = true,
        ),
        Entry(
            "可以用 stoken 直接开实时体力",
            "体力页新增「粘贴 mid + stoken」：不用收验证码，粘一行票据就能读到官方实时数据。粘贴是合并而不是覆盖，签到用的 cookie_token 不会被冲掉。",
            highlight = true,
        ),
        Entry(
            "体力终于能真实时了",
            "找到根因：便笺/桌面组件只认「App 会话」的 stoken，而扫码登录拿到的是网页会话的 ltoken，所以之前一直 5003。现在改用米游社桌面组件同款接口（aapi/widget/v2），树脂、委托、派遣都是官方实时数据。",
            highlight = true,
        ),
        Entry(
            "开启方式：一次手机验证码登录",
            "体力页点「开启实时体力」，用手机号收一次验证码即可。扫码拿不到 stoken，所以这条路必须走验证码；登录一次之后长期有效。",
            highlight = true,
        ),
        Entry("体力改走官方便笺网页", "实时体力接口被米游社风控挡成 5003（缺合法设备指纹，官方 getFp 也返回 -502）。现在改为在 App 内打开米游社官方便笺网页并注入登录态：设备指纹由网页自己算，因此是真实时数据，也不用在手机上装米游社。"),
        Entry("自动抓取网页读到的数值", "便笺网页自己拉到的数据会被抓回来存成快照，体力页直接显示「原粹树脂 160 / 160」这样的数字和读取时间。", true),
        Entry("官方组件降级为可选", "「＋ 官方组件」仍保留，但收进「官方组件（可选）」里，并说明系统自带卡片加不进来的原因。"),
        Entry("体力只显示真实数据", "去掉了按时间推算的估算值。体力页现在只展示米游社官方组件里的数值和实时便笺接口返回的结果，显示多少就是多少。"),
        Entry("实时便笺改为按需查询", "进入体力页不再自动请求便笺，原有查询入口保留。"),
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
        // 宽度占屏幕 88%，高度自适应；条目过多时列表内部滚动，避免超出屏幕
        val metrics = context.resources.displayMetrics
        dialog.window?.setLayout(
            (metrics.widthPixels * 0.88f).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        binding.changelogScroll.post {
            val max = (metrics.heightPixels * 0.58f).toInt()
            if (binding.changelogScroll.height > max) {
                binding.changelogScroll.layoutParams =
                    binding.changelogScroll.layoutParams.apply { height = max }
            }
        }
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }
}
