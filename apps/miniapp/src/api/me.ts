/**
 * 「我」相关接口。
 */
import { request } from '@/utils/request'
import type { BodyMetrics, Injury, Me, ProfilePatch } from './types'

/** GET /me */
export function apiGetMe(): Promise<Me> {
  return request('GET', '/me')
}

/** PUT /me/profile：字段子集，null 表示清空。响应是更新后的 /me */
export function apiUpdateProfile(patch: ProfilePatch): Promise<Me> {
  return request('PUT', '/me/profile', patch)
}

/** PUT /me/injuries：整体替换伤病列表 */
export function apiUpdateInjuries(injuries: Injury[]): Promise<Me> {
  return request('PUT', '/me/injuries', { injuries })
}

/** PUT /me/body-metrics：新增一次身体指标 */
export function apiUpdateBodyMetrics(metrics: BodyMetrics): Promise<Me> {
  return request('PUT', '/me/body-metrics', metrics)
}
