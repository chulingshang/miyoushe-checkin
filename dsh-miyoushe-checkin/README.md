# 米游社签到

扫码登录米游社，每日自动为原神、崩坏：星穹铁道、绝区零、崩坏3 签到。

## 用法

1. 在任意会话里让 Agent 调用 `miyoushe_login`，`action=start`，生成一张登录二维码 SVG。
2. 用米游社 App 扫描二维码并确认登录。
3. 调用 `miyoushe_login`，`action=poll`（带上 `ticket`）完成登录并保存凭据。
4. 调用 `miyoushe_checkin` 执行当天签到，可省略 `games` 参数以签到全部游戏。

登录凭据（`stoken`、`cookie_token`、`mid`、`uid`）保存在当前配置档的凭据存储里，不会写入插件配置或会话记录。

## 自动化

登录一次之后，可以用 DSH 的「自动化任务」页面，或让 Agent 用 `schedule_create` 建一个每天定时执行 `miyoushe_checkin` 的任务，即可每天自动签到。

## 限制

- 只支持国服（CN）米游社账号。
- 若米游社触发风控验证码，本次签到会失败，需在 App 内手动签到一次后恢复。
- 登录二维码有有效期，过期后重新 `action=start` 即可。
