/**
 * uni.request 封装：
 * - 自动拼接 BASE_URL，带 Content-Type / Authorization / X-Request-Id
 * - 解统一响应外壳 { code, message, data, requestId }：成功把 data 交给调用方，失败抛出 ApiError
 * - accessToken 失效（401 unauthorized）时先刷新登录态（刷新不了就重新登录），再重试一次
 */
import { BASE_URL, REQUEST_TIMEOUT } from '@/config'
import type { ApiEnvelope, ApiErrorBody, ApiErrorCode, FieldError } from '@/api/types'

/**
 * 登录态钩子，由 utils/auth 在加载时注册。
 * request 不能反过来 import auth（auth 要用 request 调登录、刷新接口），否则形成循环引用。
 */
export interface AuthHooks {
  getToken: () => string | null
  /** force = true 用于收到 401 之后：accessToken 已失效，刷新或重新登录后再返回 */
  ensureLogin: (force?: boolean) => Promise<boolean>
  redirectToLogin: (message?: string) => void
}

let authHooks: AuthHooks | null = null

export function registerAuthHooks(hooks: AuthHooks): void {
  authHooks = hooks
}

function requireAuthHooks(): AuthHooks {
  if (!authHooks) {
    throw new ApiError('internal_error', '登录模块没有加载（入口需要 import utils/auth）', 500)
  }
  return authHooks
}

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'DELETE'

/**
 * 请求根本没发到后端时由客户端自己产生的错误码，不在 app-api.md 的错误码表里。
 * aborted：客户端自己中断了请求（例如删除正在回复的会话）。
 */
export type ClientErrorCode = 'timeout' | 'network_error' | 'aborted'

export class ApiError extends Error {
  readonly code: ApiErrorCode | ClientErrorCode
  readonly statusCode: number
  readonly requestId?: string
  readonly details?: FieldError[]

  constructor(
    code: ApiErrorCode | ClientErrorCode,
    message: string,
    statusCode = 0,
    requestId?: string,
    details?: FieldError[],
  ) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.statusCode = statusCode
    this.requestId = requestId
    this.details = details
  }
}

/** 生成请求追踪 ID（X-Request-Id，后端会把同一个 ID 透传给 AI 服务） */
export function newRequestId(): string {
  return `req-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
}

/* ---------------- 调试日志 ---------------- */

let apiLogger: ((message: string, error: boolean) => void) | null = null

/**
 * 把接口的请求和结果打到控制台。开发版、体验版在真机上打开调试模式后，vConsole 的 Log 面板里
 * 按「[API]」过滤就能看到每个接口的状态码和耗时；正式版不打，H5 用浏览器自己的网络面板。
 * 只打方法、路径、状态码、耗时、请求 ID 和出错时的错误码、文案：请求头里有 accessToken，请求体是用户的数据，都不打。
 */
export function logApi(message: string, error = false): void {
  // #ifdef MP-WEIXIN
  try {
    apiLogger ??=
      uni.getAccountInfoSync().miniProgram.envVersion !== 'release'
        ? (msg, isError) => (isError ? console.warn(msg) : console.info(msg))
        : () => {}
  } catch {
    apiLogger = () => {}
  }
  apiLogger(message, error)
  // #endif
}

/** 请求失败时的一行日志。带上请求 ID，拿它能到后端日志里对上同一次请求 */
export function logApiFailure(method: string, path: string, error: unknown): void {
  if (error instanceof ApiError) {
    const rid = error.requestId ? ` rid=${error.requestId}` : ''
    logApi(`[API] ${method} ${path} 失败 ${error.statusCode || '-'} ${error.code} ${error.message}${rid}`, true)
  } else {
    logApi(`[API] ${method} ${path} 失败 ${String(error)}`, true)
  }
}

export interface RequestOptions {
  /** 是否走登录态逻辑，默认 true。登录接口本身传 false。 */
  auth?: boolean
}

interface RawResponse {
  statusCode: number
  header?: Record<string, string>
  data?: unknown
}

function sendRaw(
  method: HttpMethod,
  path: string,
  data: unknown,
  extraHeaders: Record<string, string>,
): Promise<RawResponse> {
  const header: Record<string, string> = {
    Accept: 'application/json',
    'X-Request-Id': newRequestId(),
    ...extraHeaders,
  }
  if (data !== undefined) header['Content-Type'] = 'application/json'

  const requestId = header['X-Request-Id']
  const startedAt = Date.now()
  return new Promise((resolve, reject) => {
    uni.request({
      url: `${BASE_URL}${path}`,
      method,
      data: data === undefined ? undefined : (data as Record<string, unknown>),
      header,
      timeout: REQUEST_TIMEOUT,
      success: (res) => {
        if (res.statusCode >= 200 && res.statusCode < 300) {
          logApi(`[API] ${method} ${path} ${res.statusCode} ${Date.now() - startedAt}ms rid=${requestId}`)
        }
        resolve(res as unknown as RawResponse)
      },
      fail: (err) =>
        reject(
          new ApiError(
            /timeout/i.test(err.errMsg || '') ? 'timeout' : 'network_error',
            /timeout/i.test(err.errMsg || '')
              ? '请求超时了，请稍后重试'
              : '网络异常，请检查网络连接或稍后重试',
          ),
        ),
    })
  })
}

function parseErrorBody(res: RawResponse): ApiErrorBody | null {
  const body = res.data as Partial<ApiErrorBody> | null | undefined
  if (body && typeof body === 'object' && typeof body.code === 'string') {
    // 后端以后新增了错误码也不会出错：这里只是收窄类型，页面只拿 code 做 === 比较
    return {
      code: body.code as ApiErrorCode,
      message: typeof body.message === 'string' ? body.message : '请求失败',
      requestId: typeof body.requestId === 'string' ? body.requestId : undefined,
      details: Array.isArray(body.details) ? body.details : undefined,
    }
  }
  return null
}

/**
 * 2xx 响应解外壳，返回外壳里的 data；204、或没有响应体时是 null。
 * data 是响应体：普通请求里是已解析的对象，uploadFile 里要先 JSON.parse 出来。
 * 2xx 但 code 不是 ok 的响应按失败处理，抛 ApiError（契约里后端不会这样返回，防的是以后的改动）；
 * 不带外壳的响应体（没有字符串 code）原样返回。
 */
export function unwrapData(statusCode: number, data: unknown): unknown {
  // uploadFile 遇到 204 时 data 是空串
  if (data === undefined || data === null || data === '') return null
  if (data && typeof data === 'object' && typeof (data as { code?: unknown }).code === 'string') {
    const envelope = data as Partial<ApiEnvelope<unknown>>
    if (envelope.code === 'ok') return envelope.data ?? null
    throw httpError(statusCode, data)
  }
  return data
}

/**
 * 请求入口。
 * - `auth !== false` 且本地无 accessToken 时，先静默登录再发请求
 * - 响应 401 `unauthorized` 时刷新登录态并重试一次（仅一次）
 * - 成功响应已经解过外壳，拿到的是外壳里的 data；失败抛 ApiError
 */
export async function request<T>(
  method: HttpMethod,
  path: string,
  data?: unknown,
  options: RequestOptions = {},
): Promise<T> {
  try {
    return await requestWithRetry<T>(method, path, data, options)
  } catch (err) {
    // 成功的请求在 sendRaw 里已经打过一行了；这里只记失败的，带错误码和请求 ID
    logApiFailure(method, path, err)
    throw err
  }
}

async function requestWithRetry<T>(
  method: HttpMethod,
  path: string,
  data?: unknown,
  options: RequestOptions = {},
): Promise<T> {
  const useAuth = options.auth !== false
  const auth = useAuth ? requireAuthHooks() : null

  if (auth && !auth.getToken()) {
    const ok = await auth.ensureLogin()
    if (!ok) {
      auth.redirectToLogin('请先登录')
      throw new ApiError('unauthorized', '请先登录', 401)
    }
  }

  const token = auth ? auth.getToken() : null
  const extraHeaders: Record<string, string> = token ? { Authorization: `Bearer ${token}` } : {}

  let res: RawResponse
  try {
    res = await sendRaw(method, path, data, extraHeaders)
  } catch (err) {
    // 网络层失败（含超时），直接抛出，由页面提示
    throw err
  }

  // 401：accessToken 缺失或失效 —— 刷新登录态（用 refreshToken 换新的，换不了就静默重登）后重试一次。
  // 同时有多个请求 401 时 auth 那边只走一轮，不会把同一个 refreshToken 用两次
  if (res.statusCode === 401 && auth) {
    const errBody = parseErrorBody(res)
    if (errBody && errBody.code !== 'unauthorized') {
      // 例如 wx_login_failed，属于登录流程自身的错误，直接抛
      throw new ApiError(errBody.code, errBody.message, res.statusCode, errBody.requestId, errBody.details)
    }
    const ok = await auth.ensureLogin(true)
    if (!ok) {
      auth.redirectToLogin('登录已过期，请重新登录')
      throw new ApiError('unauthorized', '登录已过期，请重新登录', 401)
    }
    const retryHeaders: Record<string, string> = {}
    const newToken = auth.getToken()
    if (newToken) retryHeaders.Authorization = `Bearer ${newToken}`
    res = await sendRaw(method, path, data, retryHeaders)
    if (res.statusCode === 401) {
      auth.redirectToLogin('登录已过期，请重新登录')
      throw new ApiError('unauthorized', '登录已过期，请重新登录', 401)
    }
  }

  // 重试成功后 res 已经换成第二次的响应，状态码必须在这里重新取
  const status = res.statusCode

  if (status >= 200 && status < 300) {
    return unwrapData(status, res.data) as T
  }

  const errBody = parseErrorBody(res)
  if (errBody) {
    throw new ApiError(errBody.code, errBody.message, status, errBody.requestId, errBody.details)
  }
  throw new ApiError('internal_error', `请求失败（HTTP ${status}）`, status)
}

/* ---------------- 给 uploadFile / 流式请求用的登录态与错误解析 ---------------- */
// uni.uploadFile 和带 Authorization 的流式请求没法走 request()，这里把它用到的几步单独暴露出来，
// 让它们和普通请求保持同样的约定：先登录、401 刷新登录态再试一次、同样的错误文案、同样的解外壳。

/**
 * 带 Authorization 的请求头。本地没有 accessToken 时先静默登录；
 * force = true 用于收到 401 之后：刷新登录态（刷新不了就重新登录）再重试。登录失败时跳登录页并抛 unauthorized。
 */
export async function authHeaders(force = false): Promise<Record<string, string>> {
  const auth = requireAuthHooks()
  if (force || !auth.getToken()) {
    const message = force ? '登录已过期，请重新登录' : '请先登录'
    const ok = await auth.ensureLogin(force)
    if (!ok) {
      auth.redirectToLogin(message)
      throw new ApiError('unauthorized', message, 401)
    }
  }
  const token = auth.getToken()
  return token ? { Authorization: `Bearer ${token}` } : {}
}

/**
 * 发一个带登录态的请求，响应 401 unauthorized 时刷新登录态再发一次（仅一次）。
 * send 负责真正发请求；它拿到的请求头只含 Authorization，其余的自己加。
 */
export async function withAuthRetry<T>(
  send: (headers: Record<string, string>) => Promise<T>,
): Promise<T> {
  try {
    return await send(await authHeaders())
  } catch (err) {
    // 例如 wx_login_failed，属于登录流程自身的错误，直接抛
    if (!(err instanceof ApiError && err.statusCode === 401 && err.code === 'unauthorized')) throw err
    // 登录态恢复不了时 authHeaders 自己会跳登录页并抛出，这里不用再管
    const headers = await authHeaders(true)
    try {
      return await send(headers)
    } catch (retryErr) {
      // 换了新令牌还是 401：和 request() 一致，跳登录页；不然用户点了没有任何反馈
      if (retryErr instanceof ApiError && retryErr.statusCode === 401 && retryErr.code === 'unauthorized') {
        requireAuthHooks().redirectToLogin('登录已过期，请重新登录')
      }
      throw retryErr
    }
  }
}

/** 请求没发到后端（断网、超时）时，由 fail 回调里的 errMsg 生成错误 */
export function networkError(errMsg: string): ApiError {
  const timeout = /timeout/i.test(errMsg || '')
  return new ApiError(
    timeout ? 'timeout' : 'network_error',
    timeout ? '请求超时了，请稍后重试' : '网络异常，请检查网络连接或稍后重试',
  )
}

/**
 * HTTP >= 400 的响应转成 ApiError。
 * data 是响应体：普通请求里是已解析的对象，uploadFile 里要先 JSON.parse 出来。
 */
export function httpError(statusCode: number, data: unknown): ApiError {
  const errBody = parseErrorBody({ statusCode, data })
  if (errBody) {
    return new ApiError(errBody.code, errBody.message, statusCode, errBody.requestId, errBody.details)
  }
  return new ApiError('internal_error', `请求失败（HTTP ${statusCode}）`, statusCode)
}
