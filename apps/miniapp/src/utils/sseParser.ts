/**
 * SSE 文本解析和 UTF-8 增量解码。不依赖 uni 和任何平台 API，可以在 Node 里直接测。
 * utils/sse.ts 用它们把分块到达的字节变成一个个事件：
 * 字节块 → UTF-8 增量解码（一个汉字的字节可能被拆在两块里）→ 按行切 SSE 事件。
 */

export interface SseEvent {
  /** `event:` 字段的值；没写就没有这个属性 */
  event?: string
  /** `data:` 字段的内容，多行时用 \n 连接 */
  data: string
  /** data 能 JSON.parse 时放解析结果 */
  json?: unknown
}

/**
 * 按 SSE 的行规则切事件（https://html.spec.whatwg.org/multipage/server-sent-events.html#event-stream-interpretation）：
 * `data:` 行累积，空行表示一个事件结束；`:` 开头是注释（后端常用来发心跳）。
 *
 * 另外兼容一种写法：事件之间不空行、每个事件就是一行 `data: <json>`（app-api.md 就是这么描述的）。
 * 做法是每来一行 data 都试着自己 JSON.parse，能解析就立即派发——多行的 data 第一行通常是不完整的 JSON
 * （比如单独一个 `{`），不会误判，仍然等到空行再派发。
 */
export class SseParser {
  /** 还没遇到换行符的半行 */
  private buffer = ''
  private dataLines: string[] = []
  private eventName: string | undefined
  private readonly onEvent: (ev: SseEvent) => void

  constructor(onEvent: (ev: SseEvent) => void) {
    this.onEvent = onEvent
  }

  /** 喂一段文本。可以是半行、半个事件，内部每切出一个完整事件就回调一次 */
  push(text: string): void {
    this.buffer += text
    let nl = this.buffer.indexOf('\n')
    if (nl < 0) return
    let rest = this.buffer
    while (nl >= 0) {
      const line = rest.slice(0, nl)
      rest = rest.slice(nl + 1)
      // 规范里行尾是 CRLF；只要 \r 后面跟着 \n 就要去掉，单独的 \r 不当换行（JSON 字符串里不会出现裸 \r）
      this.onLine(line.endsWith('\r') ? line.slice(0, -1) : line)
      nl = rest.indexOf('\n')
    }
    this.buffer = rest
  }

  /** 流结束：处理掉最后半行和攒着没派发的 data */
  end(): void {
    if (this.buffer) {
      const last = this.buffer
      this.buffer = ''
      this.onLine(last.replace(/\r$/, ''))
    }
    this.dispatch()
  }

  private onLine(line: string): void {
    if (line === '') {
      this.dispatch()
      return
    }
    if (line.startsWith(':')) return
    const colon = line.indexOf(':')
    const field = colon < 0 ? line : line.slice(0, colon)
    let value = colon < 0 ? '' : line.slice(colon + 1)
    if (value.startsWith(' ')) value = value.slice(1)

    if (field === 'data') {
      this.dataLines.push(value)
      if (this.dataLines.length === 1) {
        let json: unknown
        try {
          json = JSON.parse(value)
        } catch {
          return
        }
        this.dataLines = []
        this.emit(value, json)
      }
    } else if (field === 'event') {
      this.eventName = value
    }
    // id / retry 用不到，忽略
  }

  /** 空行或流结束时：把攒下的 data 行合成一个事件 */
  private dispatch(): void {
    if (!this.dataLines.length) {
      this.eventName = undefined
      return
    }
    const data = this.dataLines.join('\n')
    this.dataLines = []
    let json: unknown
    try {
      json = JSON.parse(data)
    } catch {
      // 不是 JSON（比如 [DONE] 这种哨兵）：只给 data，交给调用方决定要不要理
    }
    this.emit(data, json)
  }

  private emit(data: string, json: unknown): void {
    const ev: SseEvent = { data, json }
    if (this.eventName !== undefined) ev.event = this.eventName
    this.eventName = undefined
    this.onEvent(ev)
  }
}

/** 分片拼接，避免 fromCharCode 一次传太多参数爆栈 */
const CODE_UNIT_CHUNK = 0x8000

function fromCodeUnits(units: number[]): string {
  let out = ''
  for (let i = 0; i < units.length; i += CODE_UNIT_CHUNK) {
    out += String.fromCharCode.apply(null, units.slice(i, i + CODE_UNIT_CHUNK))
  }
  return out
}

/**
 * 增量 UTF-8 解码器：decode() 可以喂任意切断的字节块，一个字符的字节跨块时先记着，
 * 等下一块来了再拼；流结束时调 end()，把剩下的不完整字节换成 U+FFFD。
 * 非法序列（孤立的后续字节、过长编码、超出 U+10FFFF、代理区码点）按 WHATWG Encoding 的规则替换成 U+FFFD。
 */
export class Utf8StreamDecoder {
  /** 上一块末尾没凑齐的几个字节 */
  private pending = new Uint8Array(0)

  decode(chunk: Uint8Array, stream = true): string {
    let bytes = chunk
    if (this.pending.length) {
      bytes = new Uint8Array(this.pending.length + chunk.length)
      bytes.set(this.pending)
      bytes.set(chunk, this.pending.length)
      this.pending = new Uint8Array(0)
    }

    const out: number[] = []
    const n = bytes.length
    let i = 0
    while (i < n) {
      const b0 = bytes[i]
      if (b0 < 0x80) {
        out.push(b0)
        i++
        continue
      }
      let cp: number
      let need: number
      // 第二个字节的允许范围。E0 / F0 有下限（排除过长编码），ED / F4 有上限（排除代理区、超出 U+10FFFF）：
      // 不在范围里的字节不算这个序列的一部分，头字节自己就是一个坏字符
      let lower = 0x80
      let upper = 0xbf
      if (b0 < 0xc2) {
        // 0x80–0xBF 是孤立的后续字节，0xC0 / 0xC1 是过长编码
        out.push(0xfffd)
        i++
        continue
      } else if (b0 < 0xe0) {
        cp = b0 & 0x1f
        need = 1
      } else if (b0 < 0xf0) {
        cp = b0 & 0x0f
        need = 2
        if (b0 === 0xe0) lower = 0xa0
        else if (b0 === 0xed) upper = 0x9f
      } else if (b0 < 0xf5) {
        cp = b0 & 0x07
        need = 3
        if (b0 === 0xf0) lower = 0x90
        else if (b0 === 0xf4) upper = 0x8f
      } else {
        // 0xF5 以上超过 U+10FFFF
        out.push(0xfffd)
        i++
        continue
      }

      if (i + 1 >= n) {
        if (stream) {
          // 第二个字节还没来：留给下一块
          this.pending = bytes.slice(i)
          break
        }
        out.push(0xfffd)
        i = n
        continue
      }

      const b1 = bytes[i + 1]
      if (b1 < lower || b1 > upper) {
        out.push(0xfffd)
        i++
        continue
      }

      if (i + need >= n) {
        if (stream) {
          // 剩下的字节不够一个字符：连同已经确认的后续字节一起留给下一块
          this.pending = bytes.slice(i)
          break
        }
        // 流已经结束还不完整：头字节和后面连续的后续字节算一个坏字符，换成 ONE U+FFFD
        out.push(0xfffd)
        i += 2
        while (i < n && (bytes[i] & 0xc0) === 0x80) i++
        continue
      }

      // 第三个及以后的字节必须是 10xxxxxx；k 停在第一个出错的字节上
      let k = 2
      for (; k <= need; k++) {
        if ((bytes[i + k] & 0xc0) !== 0x80) break
      }
      if (k <= need) {
        // 序列在这里断了：已经确认是后续字节的连同头字节算一个坏字符，
        // 然后从出错的那个字节重新开始认，后面完整的字符还能正常解出来
        out.push(0xfffd)
        i += k
        continue
      }

      cp = (cp << 6) | (b1 & 0x3f)
      for (let j = 2; j <= need; j++) cp = (cp << 6) | (bytes[i + j] & 0x3f)
      if (cp < 0x10000) {
        out.push(cp)
      } else {
        cp -= 0x10000
        out.push(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff))
      }
      i += need + 1
    }
    return fromCodeUnits(out)
  }

  /** 流结束：把还没凑齐的字节收尾，返回剩下的文本 */
  end(): string {
    return this.decode(new Uint8Array(0), false)
  }
}

export interface Utf8StreamDecoderLike {
  push(chunk: Uint8Array): string
  end(): string
}

/**
 * 有全局 TextDecoder 就用它（浏览器、较新的微信版本都有）；没有就用上面自己写的。
 * 两者对合法 UTF-8 的输出完全一样，所以不用关心到底用了哪个。
 */
export function createUtf8StreamDecoder(): Utf8StreamDecoderLike {
  const Native =
    typeof globalThis !== 'undefined' ? (globalThis as { TextDecoder?: unknown }).TextDecoder : undefined
  if (typeof Native === 'function') {
    const decoder = new (Native as new (label?: string) => TextDecoder)('utf-8')
    return {
      push: (chunk) => decoder.decode(chunk, { stream: true }),
      end: () => decoder.decode(),
    }
  }
  const fallback = new Utf8StreamDecoder()
  return {
    push: (chunk) => fallback.decode(chunk, true),
    end: () => fallback.end(),
  }
}
