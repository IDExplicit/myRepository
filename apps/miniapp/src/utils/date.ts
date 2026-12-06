/**
 * 日期工具：本地时区 YYYY-MM-DD 与展示格式。
 */

export function pad2(n: number): string {
  return n < 10 ? `0${n}` : String(n)
}

/** Date → 本地时区 YYYY-MM-DD */
export function toDateStr(d: Date): string {
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`
}

export function todayStr(): string {
  return toDateStr(new Date())
}

/** n 天前的日期（n=1 即昨天） */
export function daysAgoStr(n: number): string {
  const d = new Date()
  d.setDate(d.getDate() - n)
  return toDateStr(d)
}

const WEEK_LABELS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

/** YYYY-MM-DD → 「12月3日 周四」；空值/非法值返回「—」 */
export function formatDateDisplay(date: string | null | undefined): string {
  if (!date) return '—'
  const d = parseDateStr(date)
  if (!d) return date
  return `${d.getMonth() + 1}月${d.getDate()}日 ${WEEK_LABELS[d.getDay()]}`
}

/** YYYY-MM-DD → 「今天 / 昨天 / 12月1日 周六」 */
export function formatRelativeDate(date: string): string {
  const today = todayStr()
  if (date === today) return '今天'
  if (date === daysAgoStr(1)) return '昨天'
  return formatDateDisplay(date)
}

/**
 * 带时区的 ISO 时间戳（2026-12-04T10:00:00Z）→ 「今天 14:05」「昨天 14:05」「12月3日」「2025年12月3日」。
 * 空值或解析不了（iOS 不认不带时区的写法）返回空串，调用方自己决定显示什么。
 */
export function formatChatTime(iso: string | null | undefined): string {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  const day = toDateStr(d)
  const hm = `${pad2(d.getHours())}:${pad2(d.getMinutes())}`
  if (day === todayStr()) return `今天 ${hm}`
  if (day === daysAgoStr(1)) return `昨天 ${hm}`
  if (d.getFullYear() !== new Date().getFullYear()) return `${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日`
  return `${d.getMonth() + 1}月${d.getDate()}日`
}

function parseDateStr(s: string): Date | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s)
  if (!m) return null
  const d = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]))
  return Number.isNaN(d.getTime()) ? null : d
}
