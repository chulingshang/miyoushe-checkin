/**
 * 米游社自动签到：扫码登录 + 每日游戏签到。
 *
 * This is a Host-only bundle. `@deepseek-ai/dsh-tools` does not resolve from a
 * workspace-linked bundle, so the tools are registered as plain
 * `ToolDefinition` objects with pre-compiled JSON Schema, exactly like the
 * bundled `dsh-video-notes` plugin. `node:` builtins only, plus the local
 * `qr.js` QR encoder.
 *
 * @module @local/dsh-miyoushe-checkin
 */

import { createHash, randomUUID, publicEncrypt, constants } from 'node:crypto'
import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { encodeQr, renderQrSvg, renderQrPng } from './qr.js'

export const name = 'miyoushe-checkin'
export const inject = ['tools', 'credentials']

// ---------------------------------------------------------------------------
// Constants
// ---------------------------------------------------------------------------

const APP_ID = 'bll8iq97cem8'
// ⚠️ APP_VERSION 与 DS_SALT 必须严格配对，否则签名无效、签到返回 -100。
// 这一套是社区实测可签到的组合（Veersion/dsh-mys-checkin 默认值）。
const APP_VERSION = '2.109.0'
const DS_SALT = 'd9200c846b10886e8c874fc33c8f308b'
const CLIENT_TYPE = '5'
const USER_AGENT =
  'Mozilla/5.0 (Linux; Android 12; Unspecified Device) AppleWebKit/537.36 '
  + '(KHTML, like Gecko) Version/4.0 Chrome/103.0.5060.129 Mobile Safari/537.36 '
  + `miHoYoBBS/${APP_VERSION}`

const REFERER_APP = 'https://app.mihoyo.com'
const REFERER_ACT = 'https://act.mihoyo.com/'

const TAKUMI = 'https://api-takumi.mihoyo.com'
const NAP = 'https://act-nap-api.mihoyo.com'
const PASSPORT = 'https://passport-api.miyoushe.com'
const REFERER_PASSPORT = 'https://user.mihoyo.com/'

// 米哈游通行证 RSA 公钥（用于手机号/区号加密，公开值，非机密）。
const RSA_PUBLIC_KEY = `-----BEGIN PUBLIC KEY-----
MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDDvekdPMHN3AYhm/vktJT+YJr7
cI5DcsNKqdsx5DZX0gDuWFuIjzdwButrIYPNmRJ1G8ybDIF7oDW2eEpm5sMbL9zs
9ExXCdvqrn51qELbqj0XxtMTIpaCHFSI50PfPpTFV9Xt/hmyVwokoOXFlAEgCn+Q
CgGs52bFoYMtyi+xEQIDAQAB
-----END PUBLIC KEY-----`

function rsaEncrypt (text) {
  return publicEncrypt(
    { key: RSA_PUBLIC_KEY, padding: constants.RSA_PKCS1_PADDING },
    Buffer.from(text, 'utf8'),
  ).toString('base64')
}

/** The credential record key, as the credentials-local provider spells it. */
const ACCOUNT_KEY = 'miyoushe-checkin/account'

/**
 * Sign-in endpoint configuration per game.
 *
 * 路径统一带游戏代号：/event/luna/{game}/{home|info|sign}
 * `sendSigngame` 为 false 的游戏（崩坏3 等老游戏）不发 x-rpc-signgame 头，
 * 多发反而会被拒绝。
 */
const GAMES = {
  genshin: {
    label: '原神',
    biz: 'hk4e_cn',
    actId: 'e202311201442471',
    signgame: 'hk4e',
    sendSigngame: true,
    base: TAKUMI,
    home: '/event/luna/hk4e/home',
    info: '/event/luna/hk4e/info',
    sign: '/event/luna/hk4e/sign',
  },
  star_rail: {
    label: '崩坏：星穹铁道',
    biz: 'hkrpg_cn',
    actId: 'e202304121516551',
    signgame: 'hkrpg',
    sendSigngame: true,
    base: TAKUMI,
    home: '/event/luna/hkrpg/home',
    info: '/event/luna/hkrpg/info',
    sign: '/event/luna/hkrpg/sign',
  },
  zzz: {
    label: '绝区零',
    biz: 'nap_cn',
    actId: 'e202406242138391',
    signgame: 'zzz',
    sendSigngame: true,
    base: NAP,
    home: '/event/luna/zzz/home',
    info: '/event/luna/zzz/info',
    sign: '/event/luna/zzz/sign',
  },
  honkai3: {
    label: '崩坏3',
    biz: 'bh3_cn',
    actId: 'e202306201626331',
    signgame: 'bh3',
    sendSigngame: false,
    base: TAKUMI,
    home: '/event/luna/bh3/home',
    info: '/event/luna/bh3/info',
    sign: '/event/luna/bh3/sign',
  },
}

const GAME_KEYS = Object.keys(GAMES)

// ---------------------------------------------------------------------------
// DS signature (DS1, string form, client_type 5)
// ---------------------------------------------------------------------------

function md5 (text) {
  return createHash('md5').update(text, 'utf8').digest('hex')
}

function ds1 () {
  const t = Math.floor(Date.now() / 1000)
  const alphabet = 'abcdefghijklmnopqrstuvwxyz0123456789'
  let r = ''
  for (let i = 0; i < 6; i++) r += alphabet[Math.floor(Math.random() * alphabet.length)]
  return `${t},${r},${md5(`salt=${DS_SALT}&t=${t}&r=${r}`)}`
}

// ---------------------------------------------------------------------------
// HTTP helper
// ---------------------------------------------------------------------------

/**
 * Build request headers for the mobile-web client type, optionally adding
 * the passport app identity and per-endpoint Referer/Origin.
 * @param {object} opts
 * @param {string} [opts.referer]
 * @param {boolean} [opts.passport] - include x-rpc-app_id / x-rpc-verify_key
 * @param {string} [opts.cookie]
 * @param {string} [opts.signgame]
 * @param {string} [opts.deviceId]
 */
function buildHeaders (opts = {}) {
  const origin = (opts.referer ?? REFERER_ACT).replace(/\/+$/, '')
  const headers = {
    'User-Agent': USER_AGENT,
    Accept: 'application/json, text/plain, */*',
    'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8',
    'Accept-Encoding': 'gzip',
    Origin: origin,
    Referer: opts.referer ?? REFERER_ACT,
    'X-Requested-With': 'com.mihoyo.hyperion',
    'x-rpc-app_version': APP_VERSION,
    // passport 登录接口用 4，业务接口（签到等）用 5
    'x-rpc-client_type': opts.passport ? '4' : CLIENT_TYPE,
    'x-rpc-platform': 'android',
    'x-rpc-device_id': opts.deviceId || '00000000-0000-0000-0000-000000000000',
    'x-rpc-device_name': 'Xiaomi 22011211C',
    'x-rpc-device_model': '22011211C',
    'x-rpc-sys_version': '13',
    'x-rpc-channel': 'miyousheluodi',
    DS: ds1(),
  }
  if (opts.passport) {
    headers['x-rpc-app_id'] = APP_ID
    headers['x-rpc-verify_key'] = APP_ID
  }
  if (opts.signgame) headers['x-rpc-signgame'] = opts.signgame
  if (opts.cookie) headers.Cookie = opts.cookie
  return headers
}

async function requestJson (method, url, opts = {}) {
  const headers = buildHeaders(opts)
  const init = { method, headers, signal: opts.signal }
  if (opts.body !== undefined) {
    headers['Content-Type'] = 'application/json'
    init.body = JSON.stringify(opts.body)
  }
  const response = await fetch(url, init)
  const text = await response.text()
  let data
  try {
    data = JSON.parse(text)
  } catch {
    throw new Error(`米游社接口返回非 JSON（HTTP ${response.status}）`)
  }
  if (opts.withHeaders) {
    // 提取所有 Set-Cookie 为 k=v 字符串（URL 编码的 value 已由 fetch 解码）。
    const setCookies = response.headers.getSetCookie?.() ?? []
    const cookies = setCookies.map(c => c.split(';')[0]).filter(Boolean).join('; ')
    return { data, cookies }
  }
  return data
}

/** Encode query params with URLSearchParams, preserving the exact key order. */
function withQuery (url, params) {
  const qs = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) qs.set(k, String(v))
  return `${url}?${qs.toString()}`
}

// ---------------------------------------------------------------------------
// Credential record helpers
// ---------------------------------------------------------------------------

async function readAccount (ctx) {
  const record = await ctx.credentials.readRecord(ACCOUNT_KEY)
  if (!record || record.kind !== 'grant') return undefined
  return record.payload
}

async function writeAccount (ctx, payload) {
  await ctx.credentials.modifyRecord(ACCOUNT_KEY, () => ({ kind: 'grant', payload }))
}

async function clearAccount (ctx) {
  await ctx.credentials.deleteRecord(ACCOUNT_KEY)
}

// ---------------------------------------------------------------------------
// Login flow
// ---------------------------------------------------------------------------

/** Start a QR login, render the QR to an SVG file, and return the ticket. */
async function loginStart (ctx, dir) {
  const deviceId = randomUUID()
  // 米游社 App 扫码登录走通行证接口，返回的 url 供 App 内扫一扫识别。
  const data = await requestJson('POST', `${PASSPORT}/account/ma-cn-passport/web/createQRLogin`, {
    referer: REFERER_PASSPORT,
    passport: true,
    deviceId,
    body: { app_id: APP_ID, device: deviceId },
  })
  if (data.retcode !== 0) {
    return { ok: false, error: `创建登录二维码失败（retcode ${data.retcode}）：${data.message}` }
  }

  const url = data.data.url
  const ticket = data.data.ticket
  if (!ticket) {
    return { ok: false, error: '登录接口未返回 ticket' }
  }

  const { modules } = encodeQr(url, { ecLevel: 'M' })
  const svg = renderQrSvg(modules, { margin: 4, moduleSize: 8 })
  const png = renderQrPng(modules, { margin: 4, moduleSize: 8 })
  const outDir = dir || join(tmpdir(), 'miyoushe-login')
  await mkdir(outDir, { recursive: true })
  // 用 ticket 做唯一文件名，避免 GUI 文件卡片缓存旧的二维码图片。
  const stamp = ticket.replace(/[^a-zA-Z0-9]/g, '')
  const qrPath = join(outDir, `miyoushe-login-${stamp}.svg`)
  const pngPath = join(outDir, `miyoushe-login-${stamp}.png`)
  await writeFile(qrPath, svg, 'utf8')
  await writeFile(pngPath, png)

  // Keep the pending login state in the credential store so a later poll call
  // can resume even after a restart. The payload is overwritten on success.
  await writeAccount(ctx, { phase: 'qr', ticket, deviceId, startedAt: Date.now() })

  return {
    ok: true,
    status: 'waiting',
    ticket,
    qrPath,
    pngPath,
    note: '用米游社 App 扫描二维码并在手机上确认登录，然后调用 miyoushe_login 的 poll 操作完成登录。',
  }
}

/** Poll the QR status and, once confirmed, exchange for stoken/cookie_token. */
async function loginPoll (ctx, ticket, waitSeconds) {
  const current = await readAccount(ctx)
  const deviceId = current?.deviceId || randomUUID()
  const deadline = Date.now() + (waitSeconds ?? 240) * 1000

  while (Date.now() < deadline) {
    const result = await requestJson('POST', `${PASSPORT}/account/ma-cn-passport/web/queryQRLoginStatus`, {
      referer: REFERER_PASSPORT,
      passport: true,
      deviceId,
      withHeaders: true,
      body: { ticket },
    })
    const data = result.data
    if (data.retcode !== 0) {
      return { ok: false, status: 'failed', error: `查询登录状态失败（retcode ${data.retcode}）：${data.message}` }
    }

    const stat = data.data?.status
    if (stat === 'Confirmed') {
      // 扫码确认后，凭据在响应头的 Set-Cookie 里（v2 cookie 体系）：
      // cookie_token_v2 / account_mid_v2 / account_id_v2 / ltoken_v2 等。
      const cookies = result.cookies ?? ''
      const cookieMap = Object.fromEntries(cookies.split('; ').filter(Boolean).map(kv => {
        const i = kv.indexOf('=')
        return i < 0 ? [kv, ''] : [kv.slice(0, i), kv.slice(i + 1)]
      }))

      const cookieToken = cookieMap.cookie_token_v2 || cookieMap.cookie_token
      const mid = cookieMap.account_mid_v2 || cookieMap.mid || cookieMap.stmid_v2 || cookieMap.ltmid_v2
      const uid = data.data?.user_info?.aid
        ?? cookieMap.account_id_v2
        ?? cookieMap.account_id
        ?? cookieMap.ltuid_v2
        ?? cookieMap.ltuid
        ?? cookieMap.stuid

      if (!cookieToken || !mid || !uid) {
        return {
          ok: false,
          status: 'failed',
          error: `登录确认成功但缺少凭据（cookies: ${Object.keys(cookieMap).join(',')}）`,
        }
      }

      // 用 v2 cookie 直接鉴权；同时尝试用 cookie_token 换出 cookie_token_v2 之外的 stoken 没有必要时，签到接口认 cookie_token。
      const payload = { phase: 'ready', mid, cookieToken, uid, deviceId, cookieMap }
      await writeAccount(ctx, payload)

      return {
        ok: true,
        status: 'confirmed',
        uid,
        midMasked: maskMid(mid),
        note: '登录成功，凭据已保存。接下来可调用 miyoushe_checkin 执行每日签到。',
      }
    }

    await sleep(3000)
  }

  return { ok: true, status: 'waiting', note: '二维码尚未确认，请扫码后再次调用 poll。' }
}

function maskMid (mid) {
  const s = String(mid)
  if (s.length <= 4) return '****'
  return `${s.slice(0, 2)}****${s.slice(-2)}`
}

// ---------------------------------------------------------------------------
// Phone login flow (验证码登录)
// ---------------------------------------------------------------------------

/** Send a login captcha to a phone number. */
async function phoneSendCode (ctx, phone) {
  const deviceId = randomUUID()
  const data = await requestJson('POST', 'https://passport-api.mihoyo.com/account/ma-cn-verifier/verifier/createLoginCaptcha', {
    referer: REFERER_PASSPORT,
    passport: true,
    deviceId,
    body: { area_code: rsaEncrypt('+86'), mobile: rsaEncrypt(phone) },
  })
  if (data.retcode !== 0) {
    // 触发人机验证时会返回 x-rpc-aigis，这里提示用户稍后再试。
    return { ok: false, status: 'failed', error: `发送验证码失败（retcode ${data.retcode}）：${data.message}` }
  }
  // 保存设备与手机号，供 verify_code 阶段使用。
  await writeAccount(ctx, { phase: 'phone', phone, deviceId, startedAt: Date.now() })
  return {
    ok: true,
    status: 'waiting',
    note: `验证码已发送到 ${phone}，请查收后调用 verify_code 完成登录。`,
  }
}

/** Verify a phone captcha and exchange for stoken/cookie_token. */
async function phoneVerifyCode (ctx, code) {
  const current = await readAccount(ctx)
  if (!current || current.phase !== 'phone') {
    return { ok: false, status: 'failed', error: '请先用 send_code 发送验证码。' }
  }
  const phone = current.phone
  const deviceId = current.deviceId || randomUUID()

  const data = await requestJson('POST', 'https://passport-api.mihoyo.com/account/ma-cn-passport/app/loginByMobileCaptcha', {
    referer: REFERER_PASSPORT,
    passport: true,
    deviceId,
    body: {
      area_code: rsaEncrypt('+86'),
      mobile: rsaEncrypt(phone),
      action_type: 'login_by_mobile_captcha',
      captcha: code,
    },
  })
  if (data.retcode !== 0) {
    return { ok: false, status: 'failed', error: `验证码登录失败（retcode ${data.retcode}）：${data.message}` }
  }

  const stoken = data.data?.token?.token
  const mid = data.data?.user_info?.mid
  const aid = data.data?.user_info?.aid
  if (!stoken || !mid) {
    return { ok: false, status: 'failed', error: '验证码登录成功但缺少 token 或用户信息' }
  }

  // stoken + mid -> cookie_token
  const ctokenData = await requestJson('GET', `${TAKUMI}/auth/api/getCookieAccountInfoBySToken`, {
    referer: REFERER_APP,
    deviceId,
    cookie: `mid=${mid}; stoken=${stoken}`,
  })
  if (ctokenData.retcode !== 0) {
    return { ok: false, status: 'failed', error: `换取 cookie_token 失败（retcode ${ctokenData.retcode}）：${ctokenData.message}` }
  }
  const cookieToken = ctokenData.data?.cookie_token
  const accountUid = ctokenData.data?.uid
  if (!cookieToken) {
    return { ok: false, status: 'failed', error: '换取 cookie_token 成功但缺少 cookie_token' }
  }

  const uidFinal = accountUid ?? aid ?? mid
  // 同时保存成 cookieMap，让 authCookie 能按完整键名发送（含 ID 别名补齐）
  const cookieMap = {
    account_mid_v2: mid,
    account_id_v2: uidFinal,
    cookie_token_v2: cookieToken,
    stoken,
  }
  const payload = { phase: 'ready', mid, stoken, cookieToken, uid: uidFinal, deviceId, cookieMap }
  await writeAccount(ctx, payload)

  return {
    ok: true,
    status: 'confirmed',
    uid: uidFinal,
    midMasked: maskMid(mid),
    note: '登录成功，凭据已保存。接下来可调用 miyoushe_checkin 执行每日签到。',
  }
}

function sleep (ms) {
  return new Promise(resolve => setTimeout(resolve, ms))
}

// ---------------------------------------------------------------------------
// Sign-in flow
// ---------------------------------------------------------------------------

/** List bound roles for one game via cookie token. */
async function listRoles (account, game) {
  const data = await requestJson('GET', withQuery(`${TAKUMI}/binding/api/getUserGameRolesByCookie`, { game_biz: game.biz }), {
    referer: REFERER_ACT,
    deviceId: account.deviceId,
    cookie: authCookie(account),
  })
  if (data.retcode !== 0) {
    throw new Error(`获取「${game.label}」角色失败（retcode ${data.retcode}）：${data.message}`)
  }
  return (data.data?.list ?? []).map(role => ({
    uid: role.game_uid,
    region: role.region,
    nickname: role.nickname,
    level: role.level,
  }))
}

/** Check one role's sign-in status. */
async function signInfo (account, game, role) {
  const data = await requestJson('GET', withQuery(`${game.base}${game.info}`, {
    lang: 'zh-cn', act_id: game.actId, region: role.region, uid: role.uid,
  }), {
    referer: REFERER_ACT,
    deviceId: account.deviceId,
    signgame: game.sendSigngame ? game.signgame : undefined,
    cookie: authCookie(account),
  })
  if (data.retcode !== 0) {
    throw new Error(`查询「${game.label}」签到状态失败（retcode ${data.retcode}）：${data.message}`)
  }
  return data.data
}

/** Perform the sign-in POST for one role. */
async function doSign (account, game, role) {
  const data = await requestJson('POST', `${game.base}${game.sign}`, {
    referer: REFERER_ACT,
    deviceId: account.deviceId,
    signgame: game.sendSigngame ? game.signgame : undefined,
    cookie: authCookie(account),
    body: { lang: 'zh-cn', act_id: game.actId, region: role.region, uid: role.uid },
  })
  return data
}

/** 当月奖励表（30 天），查不到返回空数组。 */
async function listAwards (account, game) {
  try {
    const data = await requestJson('GET', withQuery(`${game.base}${game.home}`, {
      lang: 'zh-cn', act_id: game.actId,
    }), {
      referer: REFERER_ACT,
      deviceId: account.deviceId,
      signgame: game.sendSigngame ? game.signgame : undefined,
      cookie: authCookie(account),
    })
    const arr = data.data?.awards
    if (!Array.isArray(arr)) return []
    return arr
      .filter(a => a && typeof a.name === 'string' && a.name !== '')
      .map(a => ({ name: a.name, cnt: typeof a.cnt === 'number' ? a.cnt : 1 }))
  } catch {
    return []
  }
}

/**
 * 组装 Cookie 头。
 *
 * 只镜像 **ID**（v1/v2 的账号 id 可以互通），**绝不镜像 token**：
 * v1 token（cookie_token / ltoken）与 v2 token 是两种格式，
 * 把 `v2_` 前缀的值填进 v1 名字会被服务端按 v1 解析而判为无效（签到 -100）。
 */
function authCookie (account) {
  const map = { ...(account.cookieMap ?? {}) }

  const aid = map.account_id_v2 ?? map.account_id ?? map.ltuid_v2 ?? map.ltuid
    ?? map.stuid ?? account.uid
  const mid = map.account_mid_v2 ?? map.mid ?? map.ltmid_v2 ?? account.mid

  if (typeof aid === 'string' && aid !== '') {
    for (const k of ['account_id', 'account_id_v2', 'ltuid', 'ltuid_v2', 'stuid']) {
      if (map[k] === undefined) map[k] = aid
    }
  }
  if (typeof mid === 'string' && mid !== '') {
    for (const k of ['mid', 'account_mid_v2', 'ltmid_v2', 'stmid']) {
      if (map[k] === undefined) map[k] = mid
    }
  }

  // 剔除历史版本留下的错误 token 镜像
  for (const v1 of ['cookie_token', 'ltoken']) {
    if (typeof map[v1] === 'string' && map[v1].startsWith('v2_')) delete map[v1]
  }

  const parts = []
  for (const [k, v] of Object.entries(map)) {
    if (k === 'aliyungf_tc' || k === 'uni_web_token') continue
    if (typeof v !== 'string' || v === '') continue
    parts.push(`${k}=${v}`)
  }
  if (parts.length === 0) {
    return `account_mid_v2=${account.mid}; account_id_v2=${account.uid}; cookie_token_v2=${account.cookieToken}`
  }
  return parts.join('; ')
}

// ---------------------------------------------------------------------------
// Tools
// ---------------------------------------------------------------------------

function objectSchema (spec) {
  const properties = {}
  const required = []
  for (const [key, value] of Object.entries(spec)) {
    const { required: isRequired, ...rest } = value
    properties[key] = rest
    if (isRequired) required.push(key)
  }
  const schema = { type: 'object', properties, additionalProperties: false }
  if (required.length > 0) schema.required = required
  return schema
}

const render = (_args, value) => [{ type: 'text', text: JSON.stringify(value, null, 2) }]

export async function apply (ctx) {
  // --- miyoushe_login -------------------------------------------------------
  ctx.tools.register({
    name: 'miyoushe_login',
    description:
      '登录米游社以启用自动签到。两种方式：扫码（action=start 生成二维码，用户用米游社 App 扫码确认后用 action=poll 完成登录）；'
      + '手机验证码（action=send_code 发送验证码到手机，用户收到后用 action=verify_code 完成登录）。'
      + 'action=status 查看当前登录状态；action=logout 清除已保存的凭据。',
    parameters: objectSchema({
      action: {
        type: 'string',
        required: true,
        enum: ['start', 'poll', 'send_code', 'verify_code', 'status', 'logout'],
        description: 'start/poll 扫码登录；send_code/verify_code 手机验证码登录；status 查询状态；logout 登出。',
      },
      ticket: { type: 'string', description: 'start 返回的 ticket，poll 时必填。' },
      phone: { type: 'string', description: 'send_code 时的手机号（大陆 11 位，不带区号）。' },
      code: { type: 'string', description: 'verify_code 时用户收到的短信验证码。' },
      waitSeconds: {
        type: 'integer',
        description: 'poll 时最多等待的秒数，默认 240（覆盖二维码有效期，建议在生成二维码后立即调用 poll）。',
      },
      dir: {
        type: 'string',
        description: 'start 时二维码 SVG 的输出目录，默认为系统临时目录。',
      },
    }),
    output: {
      schema: {
        type: 'object',
        additionalProperties: false,
        required: ['ok', 'status'],
        properties: {
          ok: { type: 'boolean' },
          status: { type: 'string', enum: ['waiting', 'confirmed', 'failed'] },
          ticket: { type: 'string' },
          qrPath: { type: 'string' },
          pngPath: { type: 'string' },
          uid: { type: 'string' },
          midMasked: { type: 'string' },
          note: { type: 'string' },
          error: { type: 'string' },
        },
      },
      render,
    },
    async execute (args, exec) {
      try {
        let result
        if (args.action === 'start') {
          result = await loginStart(ctx, args.dir)
        } else if (args.action === 'poll') {
          if (!args.ticket) result = { ok: false, status: 'failed', error: 'poll 需要 ticket 参数' }
          else result = await loginPoll(ctx, args.ticket, args.waitSeconds)
        } else if (args.action === 'send_code') {
          if (!args.phone) result = { ok: false, status: 'failed', error: 'send_code 需要 phone 参数（11 位大陆手机号）' }
          else result = await phoneSendCode(ctx, args.phone)
        } else if (args.action === 'verify_code') {
          if (!args.code) result = { ok: false, status: 'failed', error: 'verify_code 需要 code 参数（短信验证码）' }
          else result = await phoneVerifyCode(ctx, args.code)
        } else if (args.action === 'logout') {
          await clearAccount(ctx)
          result = { ok: true, status: 'confirmed', note: '已清除登录凭据。' }
        } else {
          // status
          const account = await readAccount(ctx)
          if (!account || account.phase !== 'ready') {
            result = { ok: true, status: 'waiting', note: '尚未登录，先用扫码（start）或手机验证码（send_code）登录。' }
          } else {
            result = { ok: true, status: 'confirmed', uid: account.uid, midMasked: maskMid(account.mid), note: '已登录。' }
          }
        }
        return JSON.parse(JSON.stringify(result))
      } catch (error) {
        return { ok: false, status: 'failed', error: String(error?.message ?? error) }
      }
    },
    presentCall: args => ({ card: 'generic', title: `米游社登录（${args.action}）`, kind: 'other', rawInput: args.ticket ?? args.phone }),
  })

  // --- miyoushe_checkin -----------------------------------------------------
  ctx.tools.register({
    name: 'miyoushe_checkin',
    description:
      '执行米游社每日签到：为已绑定的游戏角色完成签到（原神/星穹铁道/绝区零/崩坏3），'
      + '返回每个角色的签到结果与奖励。需要先通过 miyoushe_login 登录。',
    parameters: objectSchema({
      games: {
        type: 'array',
        items: { type: 'string' },
        description: '要签到的游戏列表（genshin/star_rail/zzz/honkai3），省略则全部尝试。',
      },
    }),
    output: {
      schema: {
        type: 'object',
        additionalProperties: false,
        required: ['ok'],
        properties: {
          ok: { type: 'boolean' },
          error: { type: 'string' },
          results: {
            type: 'array',
            items: {
              type: 'object',
              additionalProperties: false,
              properties: {
                game: { type: 'string' },
                label: { type: 'string' },
                role: { type: 'string' },
                uid: { type: 'string' },
                signed: { type: 'boolean' },
                totalSignDay: { type: 'integer' },
                reward: { type: 'string' },
                alreadySigned: { type: 'boolean' },
                message: { type: 'string' },
              },
            },
          },
        },
      },
      render,
    },
    async execute (args, exec) {
      const account = await readAccount(ctx)
      if (!account || account.phase !== 'ready') {
        return { ok: false, error: '尚未登录米游社，请先调用 miyoushe_login 完成扫码登录。' }
      }

      const requested = args.games?.length
        ? args.games.filter(key => GAME_KEYS.includes(key))
        : GAME_KEYS
      if (requested.length === 0) {
        return { ok: false, error: `games 必须是 ${GAME_KEYS.join('/')} 之一。` }
      }

      const results = []
      for (const key of requested) {
        const game = GAMES[key]
        let roles
        try {
          roles = await listRoles(account, game)
        } catch (error) {
          results.push({ game: key, label: game.label, message: String(error?.message ?? error) })
          continue
        }
        if (roles.length === 0) {
          results.push({ game: key, label: game.label, message: '该游戏没有绑定角色。' })
          continue
        }

        // 当月奖励表：每个游戏查一次，按累计天数取模定位
        let awards = null
        const rewardAt = async (day) => {
          if (awards === null) awards = await listAwards(account, game)
if (awards.length === 0) return `${defaultReward(key)}（奖励表未取到）`
          // total_sign_day 是「累计」天数，远超 30；
          // 必须取模，否则会永远停在同一项，每天的奖励看起来一模一样。
// total_sign_day 是「当月」已签天数（1-based），对应 awards[day - 1]
          const idx = Math.min(Math.max(day - 1, 0), awards.length - 1)
          const a = awards[idx]
          return `${a.name} ×${a.cnt}`
        }

        for (const role of roles) {
          try {
            const info = await signInfo(account, game, role)
            if (info.is_sign) {
              results.push({
                game: key, label: game.label, role: role.nickname, uid: role.uid,
                signed: true, alreadySigned: true, totalSignDay: info.total_sign_day,
                reward: await rewardAt(info.total_sign_day ?? 1),
                message: '今天已签到。',
              })
              continue
            }
            const sign = await doSign(account, game, role)
            if (sign.retcode === 0 && sign.data?.success === 0) {
              const newTotal = sign.data?.total_sign_day
              // 优先用签到接口返回的真实奖励，取不到再按天数推算
              const reward = describeReward(sign.data) ?? await rewardAt(newTotal ?? 1)
              results.push({
                game: key, label: game.label, role: role.nickname, uid: role.uid,
                signed: true, alreadySigned: false, totalSignDay: newTotal,
                reward,
                message: '签到成功。',
              })
            } else if (sign.retcode === 0 && sign.data?.is_risk) {
              results.push({
                game: key, label: game.label, role: role.nickname, uid: role.uid,
                signed: false, message: '触发风控验证码，请稍后在米游社 App 手动签到一次。',
              })
            } else {
              results.push({
                game: key, label: game.label, role: role.nickname, uid: role.uid,
                signed: false, message: `签到失败（retcode ${sign.retcode}）：${sign.message}`,
              })
            }
          } catch (error) {
            results.push({
              game: key, label: game.label, role: role.nickname, uid: role.uid,
              signed: false, message: String(error?.message ?? error),
            })
          }
        }
        // Respect the agent-loop rate; a short pause between games is harmless.
        await sleep(1200)
      }

      // 丢弃 undefined 字段，保证返回值是 lossless JSON。
      return JSON.parse(JSON.stringify({ ok: true, results }))
    },
    presentCall: args => ({
      card: 'generic',
      title: '米游社每日签到',
      kind: 'other',
      rawInput: args.games?.length ? args.games.join(', ') : '全部游戏',
    }),
  })
}

/** 从签到响应的 data.awards 取本次实际领取的奖励。 */
function describeReward (signData) {
  if (!signData) return undefined
  const arr = signData.awards
  if (Array.isArray(arr) && arr.length > 0) {
    const a = arr[0]
    if (a && typeof a.name === 'string' && a.name !== '') {
      const cnt = typeof a.cnt === 'number' ? a.cnt : 1
      return `${a.name} ×${cnt}`
    }
  }
  // 兼容旧字段
  const reward = signData.award ?? signData.today_rewards
  if (!reward) return undefined
  try {
    const text = typeof reward === 'string' ? reward : JSON.stringify(reward)
    return text.length > 200 ? `${text.slice(0, 200)}…` : text
  } catch {
    return undefined
  }
}

/** 各游戏签到的兜底奖励名（查不到奖励表时用）。 */
function defaultReward (gameKey) {
  switch (gameKey) {
    case 'genshin': return '原石 ×60'
    case 'star_rail': return '星琼 ×20'
    case 'zzz': return '菲林 ×20'
    case 'honkai3': return '水晶 ×30'
    default: return '已领取'
  }
}
