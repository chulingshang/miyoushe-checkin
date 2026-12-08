package com.example.miyoushecheckin

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.miyoushecheckin.databinding.ActivityPermGuideBinding
import com.example.miyoushecheckin.databinding.ItemPermStepBinding

/**
 * 后台权限引导页。
 *
 * 国产 ROM 的省电策略会清理 WorkManager 任务，导致自动签到不执行。
 * 这里列出需要的权限，并尽量跳到对应设置页（各厂商路径不同，跳不动就提示手动）。
 */
class PermGuideActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPermGuideBinding

    private data class Step(val title: String, val desc: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPermGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnOpenSettings.setOnClickListener { openAppSettings() }
        binding.btnBatteryOpt.setOnClickListener { requestIgnoreBattery() }

        renderSteps()
    }

    override fun onResume() {
        super.onResume()
        renderSteps()
    }

    private fun steps(): List<Step> = listOf(
        Step(
            "允许自启动",
            "在「自启动管理」里允许本应用，否则重启手机后签到任务不会恢复。",
        ),
        Step(
            "后台运行 / 关联启动",
            "把省电策略设为「无限制」或「允许后台活动」，避免系统在后台清理任务。",
        ),
        Step(
            "允许通知",
            "签到完成后会发通知，关闭通知就看不到结果了。",
        ),
        Step(
            "忽略电池优化",
            "让系统不把本应用当作耗电对象限制，任务才能准点执行。",
        ),
    )

    private fun renderSteps() {
        binding.stepList.removeAllViews()
        val inflater = LayoutInflater.from(this)
        val batteryIgnored = isBatteryOptimizationIgnored()
        val notifAllowed = areNotificationsAllowed()

        steps().forEachIndexed { index, step ->
            val row = ItemPermStepBinding.inflate(inflater, binding.stepList, false)
            row.tvIndex.text = (index + 1).toString()
            row.tvStepTitle.text = step.title
            row.tvStepDesc.text = step.desc

            // 只对能检测的两项显示状态
            val status = when (index) {
                2 -> if (notifAllowed) "已允许" else "未允许"
                3 -> if (batteryIgnored) "已忽略" else "未设置"
                else -> ""
            }
            if (status.isNotEmpty()) {
                row.tvStepStatus.text = status
                row.tvStepStatus.setTextColor(
                    ContextCompat.getColor(this, if (status.startsWith("已")) R.color.lime else R.color.accent)
                )
            }
            binding.stepList.addView(row.root)
        }
    }

    /** 是否已忽略电池优化。 */
    private fun isBatteryOptimizationIgnored(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    /** 通知权限是否已授予。 */
    private fun areNotificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return NotificationManagerCompat.from(this).areNotificationsEnabled()
    }

    /** 打开本应用的系统设置页（优先厂商自启动管理）。 */
    private fun openAppSettings() {
        val intents = listOf(
            Intent().setComponent(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity",
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                )
            ),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            },
        )
        for (intent in intents) {
            if (tryStart(intent)) return
        }
        toast("无法自动跳转，请在系统设置里手动找到本应用")
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBattery() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            toast("当前系统版本无需设置")
            return
        }
        if (isBatteryOptimizationIgnored()) {
            toast("已经忽略电池优化了")
            return
        }

        // 1. 优先：带 package 的直接授权弹窗（需要 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 权限）
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        if (tryStart(direct)) return

        // 2. 退路：电池优化列表页，让用户自己找到本应用
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        if (tryStart(list)) {
            toast("请在上方列表里找到「米游社签到」，选择「不限制」或「允许」")
            return
        }

        // 3. 都跳不动：给出手动路径
        toast("当前系统不支持自动跳转。请到「设置 → 电池 → 应用耗电管理」里把本应用设为无限制")
    }

    /** 尝试启动，成功返回 true。 */
    private fun tryStart(intent: Intent): Boolean {
        return try {
            if (intent.resolveActivity(packageManager) == null) return false
            startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
