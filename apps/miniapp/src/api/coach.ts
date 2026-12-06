/**
 * 私教对话相关接口（app-api.md「私教对话」）：会话列表、新建、删除、历史消息。
 * 发消息是流式的，在 utils/sse.ts 里——要带 Authorization 头读流，走不了 request()。
 */
import { request } from '@/utils/request'
import type {
  CoachConversationSummary,
  CoachMessage,
  CoachMetaEvent,
} from './types'

function list<T>(v: T[] | null | undefined): T[] {
  return Array.isArray(v) ? v : []
}

function strList(v: unknown): string[] {
  return list(v as string[]).filter((s): s is string => typeof s === 'string')
}

/**
 * 历史消息接口和流里的 meta 事件是同一个结构。后端把 AI 结果原样透传，
 * 数组可能是 null，这里统一补成 []，页面拿到的就是完整的 CoachMessage。
 */
export function normalizeCoachMessage(raw: Partial<CoachMessage> | null | undefined): CoachMessage {
  return {
    id: raw?.id ?? 0,
    role: raw?.role === 'assistant' ? 'assistant' : 'user',
    content: typeof raw?.content === 'string' ? raw.content : '',
    createdAt: raw?.createdAt ?? '',
    safetyFlags: strList(raw?.safetyFlags),
    disclaimer: typeof raw?.disclaimer === 'string' ? raw.disclaimer : null,
  }
}

export function normalizeConversation(
  raw: Partial<CoachConversationSummary> | null | undefined,
): CoachConversationSummary {
  return {
    id: raw?.id ?? 0,
    title: typeof raw?.title === 'string' ? raw.title : null,
    updatedAt: typeof raw?.updatedAt === 'string' ? raw.updatedAt : null,
    messageCount: raw?.messageCount ?? 0,
  }
}

/** 流里 meta 事件的规整版（utils/sse.ts 用） */
export function normalizeMeta(raw: Partial<CoachMetaEvent>): CoachMetaEvent {
  return {
    type: 'meta',
    requestId: raw.requestId ?? null,
    userMessage: normalizeCoachMessage(raw.userMessage),
    assistantMessage: normalizeCoachMessage(raw.assistantMessage),
    conversation: normalizeConversation(raw.conversation),
    summaryUpdated: !!raw.summaryUpdated,
    newPainAreas: strList(raw.newPainAreas),
  }
}

/** GET /coach/conversations：当前用户的会话，最近用过的在前 */
export async function apiListConversations(): Promise<CoachConversationSummary[]> {
  const res = await request<{ items?: CoachConversationSummary[] | null } | null>('GET', '/coach/conversations')
  return list(res?.items).map(normalizeConversation)
}

/** POST /coach/conversations：新建一个空会话，响应 201 */
export async function apiCreateConversation(): Promise<CoachConversationSummary> {
  const res = await request<Partial<CoachConversationSummary> | null>('POST', '/coach/conversations')
  return normalizeConversation(res)
}

/** DELETE /coach/conversations/{id}：删除整个会话，响应 204。不是自己的返回 404 */
export function apiDeleteConversation(id: number): Promise<null> {
  return request('DELETE', `/coach/conversations/${id}`)
}

/** GET /coach/conversations/{id}/messages：按时间正序返回全部消息 */
export async function apiListMessages(id: number): Promise<CoachMessage[]> {
  const res = await request<{ items?: CoachMessage[] | null } | null>('GET', `/coach/conversations/${id}/messages`)
  return list(res?.items)
    .filter((m) => m && typeof m === 'object')
    .map((m) => normalizeCoachMessage(m))
}
