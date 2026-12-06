/**
 * 训练记录相关接口。
 */
import { request } from '@/utils/request'
import type {
  ExerciseCandidate,
  ExerciseEntry,
  ExerciseMatch,
  ExtractResult,
  Feedback,
  MatchStatus,
  SessionDetail,
  SessionSummary,
  SetEntry,
  SetType,
  TrainingRecord,
} from './types'

/* ---------------- 响应规整 ---------------- */

/**
 * extract 的响应里，后端把 AI 结果原样透传：bodyParts、muscles、warnings、feedback 等
 * 可能是 null。这里统一补成空数组 / 默认对象，页面拿到的就是完整的 ExtractResult。
 */
function list<T>(v: T[] | null | undefined): T[] {
  return Array.isArray(v) ? v : []
}

function normalizeSet(s: SetEntry | null | undefined): SetEntry {
  return {
    weightKg: s?.weightKg ?? null,
    unitConverted: !!s?.unitConverted,
    reps: s?.reps ?? null,
    rpe: s?.rpe ?? null,
    setType: (s?.setType ?? 'normal') as SetType,
    durationSec: s?.durationSec ?? null,
    distanceM: s?.distanceM ?? null,
    note: s?.note ?? null,
  }
}

/** 候选带「选了它之后该入库的」muscles / caution；旧后端不带这两项，补成 [] / null */
function normalizeCandidate(c: Partial<ExerciseCandidate> | null | undefined): ExerciseCandidate {
  return {
    id: c?.id ?? '',
    name: c?.name ?? '',
    muscles: list(c?.muscles),
    caution: c?.caution ?? null,
  }
}

function normalizeExercise(ex: ExerciseEntry | null | undefined): ExerciseEntry {
  const match = (ex?.match ?? null) as ExerciseMatch | null
  return {
    rawName: ex?.rawName ?? '',
    exerciseId: ex?.exerciseId ?? null,
    name: ex?.name ?? null,
    match: {
      id: match?.id ?? null,
      name: match?.name ?? '',
      status: (match?.status ?? 'unknown') as MatchStatus,
      score: match?.score ?? null,
      candidates: list(match?.candidates).map(normalizeCandidate),
    },
    muscles: list(ex?.muscles),
    caution: ex?.caution ?? null,
    note: ex?.note ?? null,
    sets: list(ex?.sets).map(normalizeSet),
  }
}

function normalizeExtract(raw: Partial<ExtractResult> | null | undefined): ExtractResult {
  const src = raw ?? {}
  const fb = src.feedback as Feedback | null | undefined
  return {
    date: src.date ?? null,
    dateText: src.dateText ?? null,
    name: src.name ?? null,
    durationMin: src.durationMin ?? null,
    sessionRpe: src.sessionRpe ?? null,
    bodyParts: list(src.bodyParts),
    location: src.location ?? null,
    note: src.note ?? null,
    exercises: list(src.exercises).map(normalizeExercise),
    feedback: {
      soreness: list(fb?.soreness),
      energy: fb?.energy ?? null,
      sleepHours: fb?.sleepHours ?? null,
      sleepQuality: fb?.sleepQuality ?? null,
      notes: fb?.notes ?? null,
    },
    requestId: src.requestId ?? '',
    warnings: list(src.warnings),
    unresolved: list(src.unresolved),
    safetyFlags: list(src.safetyFlags),
    advisories: list(src.advisories),
  }
}

/* ---------------- 接口 ---------------- */

/** POST /training/extract：自然语言 → 确认卡片（不入库）。date 传手机上的今天，用来解析「昨天」这类说法 */
export async function apiExtract(payload: { text: string; date?: string }): Promise<ExtractResult> {
  const raw = await request<Partial<ExtractResult>>('POST', '/training/extract', payload)
  return normalizeExtract(raw)
}

/** POST /training/sessions：确认后的记录入库，响应带 id / createdAt / updatedAt */
export function apiCreateSession(record: TrainingRecord): Promise<SessionDetail> {
  return request('POST', '/training/sessions', record)
}

export interface ListSessionsParams {
  /** 起始日期（含），默认 30 天前 */
  from?: string
  /** 结束日期（含），默认今天 */
  to?: string
}

/** GET /training/sessions?from&to：按日期区间列出，新的在前；区间最长 366 天，最多 200 条 */
export async function apiListSessions(params: ListSessionsParams = {}): Promise<{
  items: SessionSummary[]
}> {
  const query: string[] = []
  if (params.from) query.push(`from=${encodeURIComponent(params.from)}`)
  if (params.to) query.push(`to=${encodeURIComponent(params.to)}`)
  const qs = query.length ? `?${query.join('&')}` : ''
  const res = await request<{ items?: SessionSummary[] | null } | null>('GET', `/training/sessions${qs}`)
  return { items: list(res?.items) }
}

/** GET /training/sessions/{id} */
export function apiGetSession(id: number): Promise<SessionDetail> {
  return request('GET', `/training/sessions/${id}`)
}

/** DELETE /training/sessions/{id}：响应 204 */
export function apiDeleteSession(id: number): Promise<null> {
  return request('DELETE', `/training/sessions/${id}`)
}
