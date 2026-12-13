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

## 最新版：v1.2.7

- 修复原神多角色体力错位：多个 UID 时逐个查询角色数据，不再把账号级数据复制到不同角色卡；接口无结果时显示无数据。
- 首页体力卡支持同一游戏的多个角色左右循环切换。
- 支持按角色手动记录体力，并显示来源和时间。
- 星铁和绝区零实时便笺在当前账号/接口下可能返回 10041；未成功同步时保留手动记录，不会伪装成实时数据。

## 安装 Android App

1. 下载 `miyoushe-checkin-1.2.7.apk`（见 Releases）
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
