# 米游社签到（Android）

一个安卓 App，扫码登录米游社后，可手动或每天定时为原神、崩坏：星穹铁道、绝区零、崩坏3 签到。

## 功能

- 扫码登录（米游社通行证二维码，用米游社 App 扫一扫确认）
- 一键签到（原神 / 星穹铁道 / 绝区零 / 崩坏3）
- 每日定时自动签到（WorkManager 后台调度，可开关）
- 登录凭据仅保存在本机（SharedPreferences），不上传

## 编译要求

- Android Studio（最新稳定版即可）
- JDK 17
- Android SDK 34

## 编译步骤

1. 用 Android Studio 打开本目录（`miyoushe-android`）。
2. 等待 Gradle 同步完成（会自动下载依赖）。
3. 连接安卓手机（开启 USB 调试），或使用模拟器。
4. 点 Run ▶ 安装到手机。

或命令行：

```bash
./gradlew assembleDebug
# 产物在 app/build/outputs/apk/debug/app-debug.apk
```

## 使用

1. 打开 App，点「扫码登录」。
2. 用米游社 App 扫二维码并确认登录。
3. 登录成功后点「立即签到」。
4. 打开「每日自动签到」开关，App 会在每天 08:05 后台自动签到（需允许通知权限）。

## 说明与限制

- 只支持国服（CN）米游社账号。
- 触发风控验证码时本次签到会失败，需在米游社 App 内手动签到一次恢复。
- 定时签到依赖系统调度，手机厂商的省电策略可能延迟执行（建议在系统设置中允许本 App 自启动/后台运行）。
- 本项目接口（DS 签名、登录、签到）基于公开协议实现，仅供学习与个人自动化使用。

## 项目结构

```
app/src/main/java/com/example/miyoushecheckin/
  MainActivity.kt        UI 入口
  core/DsSigner.kt       DS 签名
  core/MysClient.kt      HTTP 客户端（OkHttp + Cookie）
  core/MysApi.kt         登录/签到接口
  core/CheckinRunner.kt  签到执行器
  core/CheckinWorker.kt  WorkManager 后台任务
  core/Scheduler.kt      定时调度
  core/CredStore.kt      凭据存储
  core/QrCode.kt         二维码生成（ZXing）
```
