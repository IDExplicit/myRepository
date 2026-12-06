/**
 * 私教对话的状态：会话列表、每个会话的消息、进行中的一轮。
 *
 * 流式回复放在 store 里而不是页面里：用户退出对话页（返回、去历史会话页）时这一轮不中断，
 * 后端会把回复存完；回到页面还能接着看到正在输出的内容。
 */
import { defineStore } from 'pinia'
import {
  apiCreateConversation,
  apiDeleteConversation,
  apiListConversations,
  apiListMessages,
} from '@/api/coach'
import type { CoachConversationSummary, CoachMessage, CoachMetaEvent } from '@/api/types'
import { ApiError } from '@/utils/request'
import { errorText } from '@/utils/format'
import { streamChat } from '@/utils/sse'
import type { ChatStream } from '@/utils/sse'

export type TurnPhase = 'streaming' | 'failed'

/** 进行中或刚失败的一轮。收到 meta（正常结束）就清掉 */
export interface CoachTurn {
  phase: TurnPhase
  /** 这一轮用户发的原话，「重发」用 */
  content: string
  /** 助手已经输出的文字；失败时可能只有一部分 */
  text: string
  /** 失败原因，已经是可读文案 */
  error: string
}

export interface CoachConversationState {
  messages: CoachMessage[]
  loading: boolean
  /** 历史消息加载失败的文案；加载成功后清空 */
  loadError: string
  /** 会话不存在（404）：在别处被删了 */
  missing: boolean
  /** 就医提醒（流里的 start 事件）。历史消息接口不返回它，所以只在这次使用期间保留 */
  advisories: string[]
  /** 助手消息 id → 那次回复新提到的疼痛部位。同样只在本次使用期间保留 */
  painAreas: Record<number, string[]>
  /** 进行中或失败的一轮；正常结束后为 null */
  turn: CoachTurn | null
}

export type SendResult =
  | { kind: 'ok' }
  /** 这一会话正在回复，没有发 */
  | { kind: 'busy' }
  /** 用户消息已经入库，但没收到回复（页面上显示「没收到回复」和重发） */
  | { kind: 'failed' }
  /** 流还没开始就被拒（会话不存在、内容不合法、登录失效），用户消息没有入库 */
  | { kind: 'not-sent'; error: string }
  /** 被中断（比如会话被删除） */
  | { kind: 'aborted' }

/** 正在进行的流，按会话 id。不是要渲染的数据，所以不放 state */
const streams = new Map<number, ChatStream>()

/** 本地占位消息用的 id（负数），不会和后端的正数 id 撞 */
let tempIdSeq = 0

/** delta 攒多久写进 state 一次：逐字写会让每个字都触发一次渲染 */
const FLUSH_INTERVAL_MS = 60

export const useCoachStore = defineStore('coach', {
  state: () => ({
    /** 最近用过的在前 */
    conversations: [] as CoachConversationSummary[],
    convs: {} as Record<number, CoachConversationState>,
    /**
     * 历史会话页点了某一条或「新建」之后，对话页要切过去的会话 id，对话页 onShow 时取走。
     * 用它而不用全局事件：两个页面本来就共用这个 store。
     */
    pendingId: null as number | null,
  }),

  actions: {
    conv(id: number): CoachConversationState {
      if (!this.convs[id]) {
        this.convs[id] = {
          messages: [],
          loading: false,
          loadError: '',
          missing: false,
          advisories: [],
          painAreas: {},
          turn: null,
        }
      }
      return this.convs[id]
    },

    /* ---------------- 会话列表 ---------------- */

    async loadConversations(): Promise<void> {
      this.conversations = await apiListConversations()
    },

    /** 新建一个会话，返回 id。已经有一个还没说话的会话时就直接用它，不攒一堆空会话 */
    async createConversation(): Promise<number> {
      // 列表拉不下来不影响新建
      try {
        await this.loadConversations()
      } catch (err) {
        if (err instanceof ApiError && err.code === 'unauthorized') throw err
      }
      const empty = this.conversations.find((c) => c.messageCount === 0)
      if (empty) return empty.id
      const created = await apiCreateConversation()
      this.conversations.unshift(created)
      return created.id
    },

    async deleteConversation(id: number): Promise<void> {
      // 这个会话的回复不用再等了
      streams.get(id)?.abort()
      await apiDeleteConversation(id)
      this.conversations = this.conversations.filter((c) => c.id !== id)
      // 对话页可能正开着这个会话：状态留着、标成「不存在」，它 onShow 时会换到别的会话
      if (this.convs[id]) {
        this.convs[id].missing = true
        this.convs[id].turn = null
      }
    },

    /** 从首页进对话页、没指定会话时用：打开最近用过的会话，一个都没有就新建 */
    async openLatestOrCreate(): Promise<number> {
      await this.loadConversations()
      if (this.conversations.length) return this.conversations[0].id
      const created = await apiCreateConversation()
      this.conversations.unshift(created)
      return created.id
    },

    /* ---------------- 消息 ---------------- */

    /** 拉一个会话的历史消息。失败不抛：写进 loadError / missing，由页面展示 */
    async loadMessages(id: number): Promise<void> {
      const st = this.conv(id)
      st.loading = true
      try {
        st.messages = await apiListMessages(id)
        st.loadError = ''
        st.missing = false
      } catch (err) {
        if (err instanceof ApiError && err.code === 'not_found') {
          // 不是自己的会话、或已被删除，后端都返回 404
          st.messages = []
          st.missing = true
          st.loadError = ''
        } else if (!(err instanceof ApiError && err.code === 'unauthorized')) {
          st.loadError = errorText(err, '加载失败，请稍后重试')
        }
      } finally {
        st.loading = false
      }
    },

    /**
     * 发一句话并流式接收回复。返回这一轮的结果；回复内容在 conv(id).turn / messages 里。
     * 同一会话正在回复时不会再发（返回 busy）。
     */
    async send(id: number, content: string): Promise<SendResult> {
      const st = this.conv(id)
      if (st.turn && st.turn.phase === 'streaming') return { kind: 'busy' }

      const placeholderId = --tempIdSeq
      st.turn = { phase: 'streaming', content, text: '', error: '' }
      // 要从 state 上重新取：上面赋进去的是原始对象，改它不会触发更新
      const turn = st.turn
      // 用户消息先占个位：后端在请求一开始就把它入库了，meta 来了再换成入库后的那条
      st.messages.push({
        id: placeholderId,
        role: 'user',
        content,
        createdAt: new Date().toISOString(),
        safetyFlags: [],
        disclaimer: null,
      })

      let buffered = ''
      let timer: ReturnType<typeof setTimeout> | null = null
      const flush = () => {
        if (timer) {
          clearTimeout(timer)
          timer = null
        }
        if (buffered) {
          turn.text += buffered
          buffered = ''
        }
      }

      const stream = streamChat(id, content, {
        onStart: (advisories) => {
          for (const a of advisories) {
            if (a && !st.advisories.includes(a)) st.advisories.push(a)
          }
        },
        onDelta: (text) => {
          if (turn.phase !== 'streaming') return
          buffered += text
          if (!timer) timer = setTimeout(flush, FLUSH_INTERVAL_MS)
        },
      })
      streams.set(id, stream)

      const result = await stream.done
      flush()
      if (streams.get(id) === stream) streams.delete(id)

      if (result.ok) {
        this.applyMeta(id, result.meta, placeholderId)
        return { kind: 'ok' }
      }

      const err = result.error
      // 会话被删了：占位的消息和这一轮都不用留
      if (err.code === 'aborted') return { kind: 'aborted' }

      if (err.code === 'unauthorized') {
        removeMessage(st, placeholderId)
        st.turn = null
        return { kind: 'not-sent', error: '' }
      }

      if (err.statusCode >= 400) {
        // 流还没开始就被拒：用户消息没有入库，把占位的那条撤掉，页面会把文字放回输入框
        removeMessage(st, placeholderId)
        st.turn = null
        if (err.code === 'not_found') st.missing = true
        return { kind: 'not-sent', error: errorText(err, '发送失败，请稍后重试') }
      }

      // 流里的 error 事件，或者中途断线：用户消息已经入库，但没有完整的回复
      turn.phase = 'failed'
      turn.error = errorText(err, '没有收到回复，请重发')
      return { kind: 'failed' }
    },

    /** 这一轮正常结束：用 meta 里入库后的两条消息替换占位，清掉 turn */
    applyMeta(id: number, meta: CoachMetaEvent, placeholderId: number): void {
      const st = this.conv(id)
      st.turn = null
      // 等回复的时候会话被删了：结果不要了
      if (st.missing) return

      const userMsg = meta.userMessage
      const asstMsg = meta.assistantMessage
      const has = (m: CoachMessage) => st.messages.some((x) => x.id === m.id)
      const idx = st.messages.findIndex((m) => m.id === placeholderId)
      if (idx >= 0) {
        // 期间页面可能重新拉过历史（里面已经有入库后的这条用户消息），那就别重复放
        if (has(userMsg)) st.messages.splice(idx, 1)
        else st.messages.splice(idx, 1, userMsg)
      } else if (!has(userMsg)) {
        st.messages.push(userMsg)
      }
      if (!has(asstMsg)) st.messages.push(asstMsg)

      if (meta.newPainAreas.length) st.painAreas[asstMsg.id] = meta.newPainAreas

      // 会话列表里的标题、时间、条数跟着更新，历史会话页不用再拉一次就是新的；
      // 刚说过话的会话也是最常用的，排回最前面
      const conv = this.conversations.find((c) => c.id === id)
      if (conv) Object.assign(conv, meta.conversation)
      else this.conversations.unshift(meta.conversation)
      this.conversations.sort((a, b) => (b.updatedAt || '').localeCompare(a.updatedAt || ''))
    },
  },
})

function removeMessage(st: CoachConversationState, messageId: number): void {
  const idx = st.messages.findIndex((m) => m.id === messageId)
  if (idx >= 0) st.messages.splice(idx, 1)
}
