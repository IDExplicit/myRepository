/**
 * 登录态管理：
 * - accessToken / refreshToken / 用户摘要 / 登录方式存本地存储（uni storage，H5 与小程序通用）
 * - 微信小程序端：uni.login 取 code 调 POST /auth/wx-login（静默登录）
 * - H5 端：调 POST /auth/dev-login（开发者登录，昵称可选）
 * - ensureLogin 供 request 层在无 accessToken / 401 时自动调用：
 *   401 时先用 refreshToken 换新的一对令牌，换不了再静默登录；并发调用共享同一轮
 */
import { STORAGE_KEYS } from '@/config'
import type { AuthResponse, UserSummary } from '@/api/types'
import { apiDevLogin, apiLogout, apiRefresh, apiWxLogin } from '@/api/auth'
import { registerAuthHooks } from './request'

export type AuthHint = { type: 'wx' } | { type: 'dev'; displayName: string }

/* ---------------- 本地存储 ---------------- */

export function getToken(): string | null {
  try {
    return (uni.getStorageSync(STORAGE_KEYS.token) as string) || null
  } catch {
    return null
  }
}

export function getRefreshToken(): string | null {
  try {
    return (uni.getStorageSync(STORAGE_KEYS.refreshToken) as string) || null
  } catch {
    return null
  }
}

export function getStoredUser(): UserSummary | null {
  try {
    const u = uni.getStorageSync(STORAGE_KEYS.user) as UserSummary | null
    return u && typeof u === 'object' && u.id ? u : null
  } catch {
    return null
  }
}

function getAuthHint(): AuthHint | null {
  try {
    return (uni.getStorageSync(STORAGE_KEYS.authHint) as AuthHint | null) || null
  } catch {
    return null
  }
}

/** 保存一对令牌和用户摘要。登录和刷新拿到的都是这一组，两个令牌要么都在、要么都不在 */
function saveTokens(resp: AuthResponse): void {
  uni.setStorageSync(STORAGE_KEYS.token, resp.accessToken)
  uni.setStorageSync(STORAGE_KEYS.refreshToken, resp.refreshToken)
  uni.setStorageSync(STORAGE_KEYS.user, resp.user)
}

/** 登录成功后持久化会话信息，并记下登录方式（之后静默重登用） */
export function saveSession(resp: AuthResponse, hint: AuthHint): void {
  saveTokens(resp)
  uni.setStorageSync(STORAGE_KEYS.authHint, hint)
}

/** 清掉本地的一对令牌和用户摘要。authHint 保留：之后还要靠它静默重登 */
export function clearAuth(): void {
  try {
    uni.removeStorageSync(STORAGE_KEYS.token)
    uni.removeStorageSync(STORAGE_KEYS.refreshToken)
    uni.removeStorageSync(STORAGE_KEYS.user)
  } catch {
    // ignore
  }
}

export function isLoggedIn(): boolean {
  return getToken() !== null
}

/* ---------------- 登录动作 ---------------- */

/** 微信小程序端登录：uni.login 拿 code 交给后端换一对令牌 */
export async function loginByWechat(): Promise<UserSummary> {
  const code = await promisifyUniLogin()
  const resp = await apiWxLogin(code)
  saveSession(resp, { type: 'wx' })
  return resp.user
}

/** H5 端开发者登录，昵称可空（后端默认「开发者」） */
export async function loginByDev(displayName: string): Promise<UserSummary> {
  const body = displayName ? { displayName } : {}
  const resp = await apiDevLogin(body)
  saveSession(resp, { type: 'dev', displayName })
  return resp.user
}

/** 退出登录：让后端作废 refreshToken（失败也照常清本地），再清掉本地的一对令牌 */
export async function logout(): Promise<void> {
  // 本地没有 refreshToken 就没有可作废的（比如老版本升级后还没换到双 token），不用调接口
  const refreshToken = getRefreshToken()
  if (refreshToken) {
    try {
      await apiLogout(refreshToken)
    } catch {
      // 后端登出失败也照常清本地
    }
  }
  clearAuth()
}

function promisifyUniLogin(): Promise<string> {
  return new Promise((resolve, reject) => {
    uni.login({
      provider: 'weixin',
      success: (res) => {
        if (res.code) resolve(res.code)
        else reject(new Error('uni.login 未返回 code'))
      },
      fail: (err) => reject(new Error(err?.errMsg || '微信登录失败')),
    })
  })
}

/* ---------------- 自动登录（供 request 层使用） ---------------- */

/** 进行中的那一轮恢复登录态，并发调用共享它 */
let ensurePromise: Promise<boolean> | null = null

/**
 * 确保已登录。
 * - force = false：本地有 accessToken 就算已登录，没有才登录
 * - force = true：收到 401 之后调用。accessToken 已失效，先用 refreshToken 换新的一对令牌，
 *   没有 refreshToken、或刷新失败，就回落到静默登录
 *
 * 并发调用共享同一轮，「刷新 + 回落登录」整个过程只走一遍：
 * 同一个 refreshToken 只能换一次，同时有多个请求 401 时不能各发一个 /auth/refresh。
 */
export function ensureLogin(force = false): Promise<boolean> {
  if (!force && getToken()) return Promise.resolve(true)
  if (!ensurePromise) {
    ensurePromise = restoreSession().finally(() => {
      ensurePromise = null
    })
  }
  return ensurePromise
}

/**
 * 恢复登录态：先用 refreshToken 换新的一对令牌，换不了再静默登录。
 * 刷新失败（过期、用过、已登出、网络不通）时先清掉本地令牌：这个 refreshToken 多半已经被后端作废；
 * 就算没有，响应丢了客户端也拿不到新的那一对，留着它只会被再用一次（必然失败）。
 */
async function restoreSession(): Promise<boolean> {
  const refreshToken = getRefreshToken()
  if (refreshToken) {
    try {
      saveTokens(await apiRefresh(refreshToken))
      return true
    } catch {
      clearAuth()
    }
  }
  return doSilentLogin()
}

async function doSilentLogin(): Promise<boolean> {
  // H5：之前用开发者登录记过昵称时，可以静默重登
  const hint = getAuthHint()
  if (hint && hint.type === 'dev' && hint.displayName) {
    try {
      await loginByDev(hint.displayName)
      return true
    } catch {
      clearAuth()
    }
  }
  // #ifdef MP-WEIXIN
  try {
    await loginByWechat()
    return true
  } catch {
    clearAuth()
  }
  // #endif
  clearAuth()
  return false
}

/* ---------------- 登录页跳转 ---------------- */

function isOnLoginPage(): boolean {
  const pages = getCurrentPages()
  const current = pages[pages.length - 1]
  return !!current && current.route === 'pages/login/login'
}

/** 踢回登录页（带提示）。已在登录页时只提示。 */
export function redirectToLogin(message?: string): void {
  if (message) uni.showToast({ title: message, icon: 'none' })
  if (isOnLoginPage()) return
  relaunchToLogin()
}

/** 页面守卫：未登录时跳登录页，返回 false 表示当前未登录 */
export function guardLogin(): boolean {
  if (getToken()) return true
  if (!isOnLoginPage()) relaunchToLogin()
  return false
}

/**
 * 跳到登录页。带上 fail：App 刚启动、路由还没就绪时（onLaunch 里）这个调用在 H5 上会失败，
 * 各页面 onShow 里的守卫会再跳一次；不接住的话控制台里会留一个未处理的 Promise 拒绝。
 */
function relaunchToLogin() {
  uni.reLaunch({ url: '/pages/login/login', fail: () => {} })
}

// App.vue 一加载就会 import 本文件，所以 request 层发请求前钩子一定已经就位
registerAuthHooks({ getToken, ensureLogin, redirectToLogin })
