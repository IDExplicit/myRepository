/**
 * 器械识别接口（app-api.md「器械识别」）。
 *
 * 请求是 multipart 上传，走不了 utils/request（它封装的是 uni.request），用 uni.uploadFile：
 * 登录态、X-Request-Id、401 刷新登录态再试一次、错误解析、解外壳，都按 request() 的约定自己带齐。
 */
import { BASE_URL, REQUEST_TIMEOUT } from '@/config'
import type {
  EquipmentCommonError,
  EquipmentGuide,
  EquipmentIdentification,
  EquipmentPersonalization,
  EquipmentRecognizeResult,
  EquipmentSource,
  ExerciseMatch,
  MatchStatus,
} from './types'
import {
  ApiError,
  httpError,
  logApi,
  logApiFailure,
  networkError,
  newRequestId,
  unwrapData,
  withAuthRetry,
} from '@/utils/request'

function list<T>(v: T[] | null | undefined): T[] {
  return Array.isArray(v) ? v : []
}

function strList(v: unknown): string[] {
  return list(v as string[]).filter((s): s is string => typeof s === 'string')
}

function text(v: unknown): string | null {
  return typeof v === 'string' ? v : null
}

function num(v: unknown): number | null {
  return typeof v === 'number' && Number.isFinite(v) ? v : null
}

function normalizeIdentification(raw: Partial<EquipmentIdentification> | null | undefined): EquipmentIdentification | null {
  if (!raw || typeof raw !== 'object') return null
  return {
    name: raw.name ?? '',
    category: text(raw.category),
    confidence: num(raw.confidence),
    visibleParts: strList(raw.visibleParts),
    candidates: list(raw.candidates)
      .filter((c) => !!c && typeof c === 'object')
      .map((c) => ({ name: c.name ?? '', confidence: num(c.confidence) })),
    description: text(raw.description),
  }
}

function normalizeGuide(raw: Partial<EquipmentGuide> | null | undefined): EquipmentGuide | null {
  if (!raw || typeof raw !== 'object') return null
  const commonErrors: EquipmentCommonError[] = list(raw.commonErrors)
    .filter((e) => !!e && typeof e === 'object')
    .map((e) => ({
      error: e.error ?? '',
      fix: e.fix ?? '',
      shortTermRisk: text(e.shortTermRisk),
      longTermRisk: text(e.longTermRisk),
    }))
  const variations: Record<string, string> = {}
  if (raw.variations && typeof raw.variations === 'object') {
    for (const key of Object.keys(raw.variations)) {
      const value = text(raw.variations[key])
      if (value) variations[key] = value
    }
  }
  return {
    setup: strList(raw.setup),
    steps: strList(raw.steps),
    breathing: text(raw.breathing),
    commonErrors,
    alternatives: list(raw.alternatives)
      .filter((a) => !!a && typeof a === 'object')
      .map((a) => ({ name: a.name ?? '', reason: a.reason ?? '' })),
    variations,
  }
}

function normalizePersonalization(
  raw: Partial<EquipmentPersonalization> | null | undefined,
): EquipmentPersonalization | null {
  if (!raw || typeof raw !== 'object') return null
  return {
    suitable: raw.suitable !== false,
    personalNotes: strList(raw.personalNotes),
    modifications: strList(raw.modifications),
    cautions: strList(raw.cautions),
  }
}

function normalizeMatch(raw: Partial<ExerciseMatch> | null | undefined): ExerciseMatch | null {
  if (!raw || typeof raw !== 'object') return null
  return {
    id: text(raw.id),
    name: raw.name ?? '',
    status: (raw.status ?? 'unknown') as MatchStatus,
    score: num(raw.score),
    candidates: list(raw.candidates)
      .filter((c) => !!c && typeof c === 'object')
      .map((c) => ({ id: c.id ?? '', name: c.name ?? '' })),
  }
}

/**
 * 后端把 AI 结果原样透传，数组、嵌套对象都可能是 null。这里统一补成 [] / null，
 * 页面拿到的 EquipmentRecognizeResult 一定是完整形状。
 */
export function normalizeRecognize(raw: Partial<EquipmentRecognizeResult> | null | undefined): EquipmentRecognizeResult {
  const src = raw ?? {}
  // 不认识的 source 当成 model_only：宁可少一分信任，也不要把没核对过的内容显示成核对过
  const source: EquipmentSource =
    src.source === 'knowledge_base' || src.source === 'unknown' ? src.source : 'model_only'
  return {
    requestId: src.requestId ?? '',
    identification: normalizeIdentification(src.identification),
    equipmentId: text(src.equipmentId),
    canonicalName: src.canonicalName ?? '',
    source,
    match: normalizeMatch(src.match),
    category: text(src.category),
    targetMuscles: strList(src.targetMuscles),
    guide: normalizeGuide(src.guide),
    personalization: normalizePersonalization(src.personalization),
    warnings: strList(src.warnings),
    safetyFlags: strList(src.safetyFlags),
    advisories: strList(src.advisories),
  }
}

function uploadOnce(filePath: string, hint: string, auth: Record<string, string>): Promise<EquipmentRecognizeResult> {
  return new Promise((resolve, reject) => {
    uni.uploadFile({
      url: `${BASE_URL}/equipment/recognize`,
      filePath,
      // 后端按这个名字取文件
      name: 'file',
      // 不填就不带这个字段（后端的 hint 是可选项，空串未必算「没填」）
      formData: hint ? { hint } : {},
      // 不能自己设 Content-Type：multipart 的 boundary 要由运行时生成
      header: {
        ...auth,
        Accept: 'application/json',
        'X-Request-Id': newRequestId(),
      },
      timeout: REQUEST_TIMEOUT,
      success: (res) => {
        // uploadFile 拿到的 data 是字符串，要自己解析；网关返回的错误页之类解析不了就当原文
        let body: unknown
        try {
          body = JSON.parse(res.data)
        } catch {
          body = res.data
        }
        try {
          if (res.statusCode >= 400) throw httpError(res.statusCode, body)
          // 先解外壳再规整：外壳里没有 data 的响应不能当成识别成功
          const data: unknown = unwrapData(res.statusCode, body)
          if (!data || typeof data !== 'object') {
            throw new ApiError('internal_error', '识别结果格式不对，请稍后重试', res.statusCode)
          }
          resolve(normalizeRecognize(data as Partial<EquipmentRecognizeResult>))
        } catch (err) {
          reject(err)
        }
      },
      fail: (err) => reject(networkError(err?.errMsg || '')),
    })
  })
}

/** POST /equipment/recognize：上传照片（可选一句提示），返回识别结果和资料 */
export function apiRecognizeEquipment(filePath: string, hint: string): Promise<EquipmentRecognizeResult> {
  const path = '/equipment/recognize'
  const startedAt = Date.now()
  return withAuthRetry((auth) => uploadOnce(filePath, hint.trim(), auth)).then(
    (result) => {
      logApi(`[API] POST ${path} 200 ${Date.now() - startedAt}ms`)
      return result
    },
    (err: unknown) => {
      logApiFailure('POST', path, err)
      throw err
    },
  )
}
