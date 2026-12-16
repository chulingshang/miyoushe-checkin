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

## 最新版：v1.2.25

- 星铁体力改走官方 widget 接口，并使用 DS2 签名（`salt=t0qE…`，body/query 为空）+ 旧版客户端请求头，修好实时读取一直报 -10001 的问题；原神、绝区零读取方式不变。
- 首页与日志页显示当前登录账号的真实昵称和账号ID，不再写死开发者名字；昵称取不到时显示账号ID。
- 体力页卡片改为画面卡，右上角标明「实时」或「缓存」。
## 安装 Android App

1. 下载 `miyoushe-checkin-1.2.25.apk`（见 Releases）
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
