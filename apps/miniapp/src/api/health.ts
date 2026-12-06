/**
 * 健康检查。
 *
 * app-api.md 只写了 `GET /healthz`（不需要登录，返回 { "status": "ok" }），没有写明带不带 /api/v1。
 * 业务后端的 HealthController 没有类级 @RequestMapping，所以它挂在域名根路径上
 * （http://127.0.0.1:8080/healthz），不在 /api/v1 下——这里从 BASE_URL 里去掉 /api/v1 再拼。
 * 不走 utils/request：那个会自动加 /api/v1 前缀，超时也是按 AI 抽取放的 60 秒，探活等不了那么久。
 */
import { BASE_URL } from '@/config'
import { ApiError } from '@/utils/request'

export interface HealthStatus {
  status: string
}

/** 探活超时（毫秒） */
const HEALTH_TIMEOUT = 5000

/** GET /healthz */
export function apiHealth(): Promise<HealthStatus> {
  const url = `${BASE_URL.replace(/\/api\/v1\/?$/, '')}/healthz`
  return new Promise((resolve, reject) => {
    uni.request({
      url,
      method: 'GET',
      timeout: HEALTH_TIMEOUT,
      success: (res) => {
        const body = res.data as Partial<HealthStatus> | null | undefined
        if (res.statusCode >= 200 && res.statusCode < 300 && body && typeof body.status === 'string') {
          resolve(body as HealthStatus)
        } else {
          reject(new ApiError('internal_error', `健康检查失败（HTTP ${res.statusCode}）`, res.statusCode))
        }
      },
      fail: (err) =>
        reject(
          new ApiError(/timeout/i.test(err.errMsg || '') ? 'timeout' : 'network_error', '连不上业务后端'),
        ),
    })
  })
}
