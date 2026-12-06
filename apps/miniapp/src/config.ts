/**
 * 全局配置
 * 后端地址按 app-api.md 的约定，根路径都是 /api/v1，默认值按平台区分：
 * - 微信小程序：跑在手机上，127.0.0.1 指向手机自己，所以默认连局域网里的服务器。
 *   地址是 Windows 主机在局域网里的 IP（见 infra/README.md 第 5、6 节），主机 IP 变了就改这里再重新构建。
 * - H5：在电脑浏览器里调试，默认连本机后端；部署到服务器时由构建环境变量覆盖（infra/docker/web.Dockerfile）。
 *
 * 两个平台都可以用环境变量 VITE_API_BASE_URL 覆盖（H5 与小程序构建都生效）。
 */

let DEFAULT_BASE_URL: string
// #ifdef MP-WEIXIN
DEFAULT_BASE_URL = 'http://192.168.0.100/api/v1'
// #endif
// #ifndef MP-WEIXIN
DEFAULT_BASE_URL = 'http://127.0.0.1:8080/api/v1'
// #endif

export const BASE_URL: string =
  (import.meta.env.VITE_API_BASE_URL as string | undefined) || DEFAULT_BASE_URL

/** 请求超时（毫秒）。AI 抽取较慢，放宽到 60s。 */
export const REQUEST_TIMEOUT = 60000

/**
 * 流式对话的超时（毫秒）。要比业务后端等 AI 的时间长（后端配的是 180 秒）：
 * 后端先超时才能给出「AI 服务超时」这种可读的错误，客户端自己先断掉的话用户只会看到连接中断。
 */
export const STREAM_TIMEOUT = 240000

/** 本地存储 key */
export const STORAGE_KEYS = {
  /** accessToken（JWT），每个请求放在 Authorization 里 */
  token: 'af_token',
  /** refreshToken：accessToken 失效时用它换新的一对令牌，和 accessToken 一起保存、一起清掉 */
  refreshToken: 'af_refresh_token',
  user: 'af_user',
  authHint: 'af_auth_hint',
  /** 视觉风格（theme/themes.ts 的 ThemeId） */
  theme: 'af_theme',
} as const
