/**
 * 登录相关接口。auth: false —— 这些接口本身不走「自动登录 / 401 重试」逻辑。
 * refresh 和 logout 不需要 Authorization，只带 refreshToken。
 */
import { request } from '@/utils/request'
import type { AuthResponse } from './types'

/** POST /auth/wx-login：小程序 code 换一对令牌（accessToken + refreshToken） */
export function apiWxLogin(code: string): Promise<AuthResponse> {
  return request('POST', '/auth/wx-login', { code }, { auth: false })
}

/** POST /auth/dev-login：开发者登录，displayName 可空（后端默认「开发者」） */
export function apiDevLogin(payload: { displayName?: string }): Promise<AuthResponse> {
  return request('POST', '/auth/dev-login', payload, { auth: false })
}

/**
 * POST /auth/refresh：用 refreshToken 换新的一对令牌，响应同登录接口。
 * 失败是 401 invalid_refresh_token；不论成败，传进来的 refreshToken 都作废了，同一个只能换一次。
 */
export function apiRefresh(refreshToken: string): Promise<AuthResponse> {
  return request('POST', '/auth/refresh', { refreshToken }, { auth: false })
}

/** POST /auth/logout：作废 refreshToken，响应 204。不论它原来是否有效都是 204 */
export function apiLogout(refreshToken: string): Promise<null> {
  return request('POST', '/auth/logout', { refreshToken }, { auth: false })
}
