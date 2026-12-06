/**
 * 私教对话的流式请求（SSE，app-api.md「私教对话」里的 POST /coach/conversations/{id}/messages）。
 * 上层只用 streamChat()，平台差异都收在这个文件里：
 * - H5：fetch + ReadableStream 逐块读。不用 EventSource——它带不了 Authorization 头。
 * - 微信小程序：uni.request 开 enableChunked，正文从 onChunkReceived 一块一块拿到（ArrayBuffer）。
 *
 * 两边拿到的都是可能被拦腰截断的字节块：先做 UTF-8 增量解码（一个汉字的 3 个字节可能拆在两块里），
 * 再按 SSE 的行规则切事件（sseParser.ts），最后按 start / delta / meta / error 分发。
 *
 * 登录态和 request() 保持一致：没有 accessToken 先登录，收到 401 时刷新登录态（刷新不了再登录）后重试一次。
 */
import { BASE_URL, STREAM_TIMEOUT } from '@/config'
import type { CoachDeltaEvent, CoachErrorEvent, CoachMetaEvent, CoachStartEvent } from '@/api/types'
import { normalizeMeta } from '@/api/coach'
import { ApiError, httpError, logApi, logApiFailure, networkError, newRequestId, withAuthRetry } from '@/utils/request'
import { createUtf8StreamDecoder, SseParser } from './sseParser'
import type { SseEvent } from './sseParser'

export interface StreamHandlers {
  /** 流开始了。advisories 是就医提醒，非空时必须醒目展示 */
  onStart?: (advisories: string[]) => void
  /** 助手回复的一小段文字，追加到气泡上 */
  onDelta?: (text: string) => void
  /** 这一轮正常结束：用户消息和助手消息都已入库 */
  onMeta?: (meta: CoachMetaEvent) => void
  /** 这一轮失败：流里的 error 事件，或者网络中断。登录失效不在这里报，由登录层跳登录页 */
  onError?: (err: ApiError) => void
}

export type StreamOutcome = { ok: true; meta: CoachMetaEvent } | { ok: false; error: ApiError }

export interface ChatStream {
  /** 流结束（或被 abort）后出结果。失败也走 resolve，看 ok 和 error */
  done: Promise<StreamOutcome>
  /** 中断请求。中断后 done 里是 code 为 aborted 的结果，之后的回调都不会再来 */
  abort: () => void
}

function strList(v: unknown): string[] {
  return Array.isArray(v) ? v.filter((s): s is string => typeof s === 'string') : []
}

function abortedError(): ApiError {
  return new ApiError('aborted', '已中断')
}

/**
 * 流开始之后断线、或者没等到 meta 就结束了：用户消息多半已经入库，所以提示「重发」，
 * 而不是「网络异常」（那是请求根本没发出去时用的）。
 */
function disconnectedError(): ApiError {
  return new ApiError('network_error', '连接中断了，没有收到完整的回复，请重发')
}

/** 响应体可能是 JSON，也可能不是（网关直接返回的 HTML 之类）：能解析就给对象，不能就给原文 */
function parseBody(text: string): unknown {
  try {
    return JSON.parse(text)
  } catch {
    return text
  }
}

/**
 * 把收到的字节变成一个个事件，并记着这一轮的结果。
 * HTTP 出错时收到的文本不丢：小程序端要等请求结束才知道状态码，那时它就是错误响应体。
 */
class EventSink {
  private readonly decoder = createUtf8StreamDecoder()
  private readonly parser: SseParser
  private readonly handlers: StreamHandlers
  /** 收到的全部文本 */
  private text = ''
  private meta: CoachMetaEvent | null = null
  private failure: ApiError | null = null
  /** 流结束之后，迟到的数据块一律丢掉 */
  private sealed = false

  constructor(handlers: StreamHandlers) {
    this.handlers = handlers
    this.parser = new SseParser((ev) => this.onEvent(ev))
  }

  /** 一块字节（小程序给 ArrayBuffer，fetch 给 Uint8Array），或者已经解码好的文本 */
  push(chunk: ArrayBuffer | Uint8Array | string): void {
    if (this.sealed) return
    if (typeof chunk === 'string') {
      this.pushText(chunk)
    } else {
      const bytes = ArrayBuffer.isView(chunk) ? (chunk as Uint8Array) : new Uint8Array(chunk)
      this.pushText(this.decoder.push(bytes))
    }
  }

  private pushText(text: string): void {
    if (!text) return
    this.text += text
    this.parser.push(text)
  }

  /** 到现在为止收到的文本。HTTP >= 400 时它就是错误响应体 */
  rawText(): string {
    return this.text
  }

  /** 流是不是已经开始（至少收到过 start 事件）：之后断线按「没收到完整回复」处理 */
  hasStarted(): boolean {
    return this.text !== ''
  }

  /** 流结束：补完最后一个字符、最后半行，然后看这一轮的结果 */
  finish(): StreamOutcome {
    if (!this.sealed) {
      this.sealed = true
      this.pushText(this.decoder.end())
      this.parser.end()
    }
    if (this.meta) return { ok: true, meta: this.meta }
    // meta 和 error 都没来连接就断了
    if (this.failure) return { ok: false, error: this.failure }
    return { ok: false, error: disconnectedError() }
  }

  private onEvent(ev: SseEvent): void {
    // meta / error 到了这一轮就定了，后面再来的事件（比如残缺的半行）不再处理
    if (this.meta || this.failure) return
    const data = ev.json
    if (!data || typeof data !== 'object') return
    const type = (data as { type?: unknown }).type

    if (type === 'start') {
      this.handlers.onStart?.(strList((data as CoachStartEvent).advisories))
    } else if (type === 'delta') {
      const text = (data as CoachDeltaEvent).text
      if (typeof text === 'string' && text) this.handlers.onDelta?.(text)
    } else if (type === 'meta') {
      this.meta = normalizeMeta(data as CoachMetaEvent)
      this.handlers.onMeta?.(this.meta)
    } else if (type === 'error') {
      const { code, message } = data as CoachErrorEvent
      const known: CoachErrorEvent['code'] | 'internal_error' =
        code === 'ai_service_error' || code === 'ai_service_timeout' ? code : 'internal_error'
      this.failure = new ApiError(known, message || '回复失败，请稍后重试')
      this.handlers.onError?.(this.failure)
    }
  }
}

interface OpenArgs {
  url: string
  body: string
  headers: Record<string, string>
  sink: EventSink
}

interface RawStream {
  done: Promise<StreamOutcome>
  abort: () => void
}

function openStream(args: OpenArgs): RawStream {
  let stream: RawStream
  // #ifdef H5
  stream = openStreamH5(args)
  // #endif
  // #ifndef H5
  stream = openStreamMp(args)
  // #endif
  return stream
}

// #ifdef H5
function openStreamH5(args: OpenArgs): RawStream {
  const controller = new AbortController()
  let timedOut = false
  let aborted = false
  // fetch 自己不会超时：整轮超过 STREAM_TIMEOUT 就当作超时中断
  const timer = setTimeout(() => {
    timedOut = true
    controller.abort()
  }, STREAM_TIMEOUT)

  const failed = (fallback: string): ApiError => {
    if (timedOut) return networkError('timeout')
    if (aborted) return abortedError()
    return networkError(fallback)
  }

  const done = (async (): Promise<StreamOutcome> => {
    let res: Response
    try {
      res = await fetch(args.url, {
        method: 'POST',
        headers: args.headers,
        body: args.body,
        signal: controller.signal,
        cache: 'no-store',
      })
    } catch {
      // 连接都没建立起来：请求多半没发出去
      throw failed('request:fail')
    }

    // 输出开始之前的错误（会话不存在、参数不合法、登录失效）是普通的 HTTP 错误，不进入流
    if (res.status >= 400) {
      const text = await res.text().catch(() => '')
      throw httpError(res.status, parseBody(text))
    }

    try {
      if (res.body && typeof res.body.getReader === 'function') {
        const reader = res.body.getReader()
        for (;;) {
          const { done: finished, value } = await reader.read()
          if (finished) break
          args.sink.push(value)
        }
      } else {
        // 读不了流（极老的浏览器）：整段读完再解析，事件还是一个一个派发，只是看不到逐字输出
        args.sink.push(await res.text())
      }
    } catch {
      if (timedOut) throw networkError('timeout')
      if (aborted) throw abortedError()
      // 流读到一半断了：和「没等到 meta 就结束」走同一个结果
      throw args.sink.hasStarted() ? disconnectedError() : networkError('request:fail')
    }
    return args.sink.finish()
  })().finally(() => clearTimeout(timer))

  return {
    done,
    abort: () => {
      aborted = true
      controller.abort()
    },
  }
}
// #endif

// #ifndef H5
/** uni.request 的类型里没有 onChunkReceived（微信基础库 2.20.2+ 的 RequestTask 才有），这里按实际用到的成员声明 */
interface ChunkedRequestTask {
  abort: () => void
  onChunkReceived?: (callback: (res: { data: ArrayBuffer | string }) => void) => void
}

function openStreamMp(args: OpenArgs): RawStream {
  let task: ChunkedRequestTask | null = null
  let aborted = false

  const done = new Promise<StreamOutcome>((resolve, reject) => {
    task = uni.request({
      url: args.url,
      method: 'POST',
      // 直接给序列化好的字符串，发出去的请求体和 H5 的 fetch 一致
      data: args.body,
      header: args.headers,
      enableChunked: true,
      timeout: STREAM_TIMEOUT,
      success: (res) => {
        // 开了 enableChunked 之后正文是分块从 onChunkReceived 来的，这里只看状态码
        if (aborted) {
          resolve({ ok: false, error: abortedError() })
          return
        }
        if (res.statusCode >= 400) {
          // 错误响应体也是分块来的，这时已经全部交给 sink 了
          reject(httpError(res.statusCode, parseBody(args.sink.rawText())))
          return
        }
        // 最后一块的回调和 success 谁先谁后没有保证，晚一拍再收尾，免得把 meta 丢在后面
        setTimeout(() => resolve(args.sink.finish()), 0)
      },
      fail: (err) => {
        if (aborted) {
          resolve({ ok: false, error: abortedError() })
          return
        }
        const errMsg = err?.errMsg || ''
        // 已经开始收正文了才断掉：按「没收到完整回复」处理，提示重发
        reject(/timeout/i.test(errMsg) ? networkError(errMsg) : args.sink.hasStarted() ? disconnectedError() : networkError(errMsg))
      },
    }) as unknown as ChunkedRequestTask

    if (typeof task.onChunkReceived !== 'function') {
      task.abort()
      reject(new ApiError('internal_error', '当前微信版本不支持流式接收，请升级微信后重试'))
      return
    }
    task.onChunkReceived((res) => args.sink.push(res.data))
  })

  return {
    done,
    abort: () => {
      aborted = true
      if (task) task.abort()
    },
  }
}
// #endif

/**
 * 发一句话，流式接收回复。content 1–4000 字。
 *
 * 返回的 done 一定会出结果：
 * - ok: true —— 收到 meta，这一轮正常结束（delta 已经通过 onDelta 给过了）
 * - ok: false —— error 是失败原因：
 *   - statusCode >= 400：流还没开始就被拒（会话不存在 404、内容不合法 400），用户消息没有入库
 *   - code 为 ai_service_error / ai_service_timeout / internal_error：流里的 error 事件，message 可以直接给用户看
 *   - code 为 network_error / timeout：网络中断或超时
 *   - code 为 unauthorized：登录失效，登录层已经跳登录页
 *   - code 为 aborted：调用了 abort()
 */
export function streamChat(conversationId: number, content: string, handlers: StreamHandlers = {}): ChatStream {
  let current: RawStream | null = null
  // 登录还没准备好时就被 abort() 了：等流真正建起来立刻中断
  let abortWanted = false
  const path = `/coach/conversations/${conversationId}/messages`
  const startedAt = Date.now()

  // 每次尝试一个新的 sink：401 重试时不能把上一次收到的错误响应体混进来
  const done = withAuthRetry(async (auth) => {
    const sink = new EventSink(handlers)
    const headers: Record<string, string> = {
      ...auth,
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      'Cache-Control': 'no-cache',
      'X-Request-Id': newRequestId(),
    }
    current = openStream({
      url: `${BASE_URL}${path}`,
      body: JSON.stringify({ content }),
      headers,
      sink,
    })
    if (abortWanted) current.abort()
    return await current.done
  })
    .catch((err: unknown): StreamOutcome => {
      // 走到这里的一定是「流还没开始就被拒」的 HTTP 错误或登录失效：流里的错误在 sink 里已经报过了。
      // 登录失效由登录层跳登录页、中断是调用方自己要的，这两种都不用再报给页面
      const error =
        err instanceof ApiError ? err : new ApiError('internal_error', '发送失败，请稍后重试')
      if (error.code !== 'unauthorized' && error.code !== 'aborted') handlers.onError?.(error)
      return { ok: false, error }
    })
    .then((outcome: StreamOutcome) => {
      // 调试日志：这一轮是正常收完还是失败了、用了多久（收到多少字在 delta 里，这里不重复统计）
      const seconds = ((Date.now() - startedAt) / 1000).toFixed(1)
      if (outcome.ok) logApi(`[API] POST ${path} 完成 ${seconds}s`)
      else if (outcome.error.code !== 'aborted') logApiFailure('POST', path, outcome.error)
      return outcome
    })

  return {
    done,
    abort: () => {
      abortWanted = true
      if (current) current.abort()
    },
  }
}
