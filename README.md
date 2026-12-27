# 米游社签到工具

米游社/米哈游游戏每日自动签到工具，支持 **Android App** 和 **DSH 插件** 两种形式。

## 功能

- **扫码登录**：米游社 App 扫码，支持手机号验证码登录
- **四游戏签到**：原神、崩坏：星穹铁道、绝区零、崩坏3
- **奖励记录**：按日期查看每天领取的奖励物品
- **每日自动签到**：可设置时间，开机自动恢复排程
- **绝区零风格 UI**：深色底 + 品牌黄 + 硬边斜切设计

## 项目结构

```
miyoushe-android/     Android App 源码（Kotlin + Gradle）
dsh-miyoushe-checkin/  DSH 插件源码（Node.js）
zzz-bangboo-diary/     绝区零风格设计稿（HTML/CSS）
```

## 最新版：v1.2.28

- 修复日志页签到奖励记错：奖励只采用签到接口明确返回的物品，查不到时显示「奖励待确认」，不再填固定默认值。
- 已确认的真实奖励不会被后续检查覆盖；本月遗留的错误默认奖励会自动按当月奖励表修正。
## 安装 Android App

1. [下载最新版 Android 安装包](https://github.com/chulingshang/miyoushe-checkin/releases/latest)
2. 允许未知来源安装
3. 打开 App，扫码登录或手机号登录
4. 设置每日签到时间，开启自动签到

## 安装 DSH 插件

```bash
# 克隆到本地
git clone https://github.com/chulingshang/miyoushe-checkin.git

# 在 DSH 中安装
# 将 dsh-miyoushe-checkin 目录链接到 DSH profile
```

## 技术栈

- **Android**：Kotlin、OkHttp、WorkManager、ZXing
- **DSH 插件**：Node.js、Cordis API
- **设计**：纯 HTML/CSS，绝区零视觉风格

## 注意事项

- 仅支持国服
- 签到凭据仅保存在本机
- 触发风控验证码时需手动在米游社 App 签到一次

## 许可

MIT License

---

**技术宅拯救世界**
