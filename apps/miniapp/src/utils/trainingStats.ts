/**
 * 训练记录的统计：本周概览、连续周、近几周的热力图、按月分组。
 * 纯函数，不依赖 uni。日期都是本地时区的 YYYY-MM-DD；一周从周一开始。
 */
import type { SessionSummary } from '@/api/types'
import { toDateStr } from '@/utils/date'

export interface DateRange {
  from: string
  to: string
}

const MS_PER_DAY = 24 * 60 * 60 * 1000

/** 某一天所在那一周的周一 00:00 */
export function startOfWeek(date: Date): Date {
  const d = new Date(date.getFullYear(), date.getMonth(), date.getDate())
  // getDay() 周日是 0；换成周一 = 0
  d.setDate(d.getDate() - ((d.getDay() + 6) % 7))
  return d
}

/** 最近 n 周（含本周）：从 n-1 周前的周一到今天。给 GET /training/sessions 的 from / to */
export function recentWeeksRange(weeks: number, today: Date = new Date()): DateRange {
  const start = startOfWeek(today)
  start.setDate(start.getDate() - 7 * (weeks - 1))
  return { from: toDateStr(start), to: toDateStr(today) }
}

/** 一条记录相对本周是第几周：0 = 本周，-1 = 上周 */
function weekIndexOf(dateStr: string, thisMonday: Date): number {
  const [y, m, d] = dateStr.split('-').map(Number)
  if (!y || !m || !d) return NaN
  const monday = startOfWeek(new Date(y, m - 1, d))
  // 用 round：有夏令时的地区一周不一定正好 7×24 小时
  return Math.round((monday.getTime() - thisMonday.getTime()) / (7 * MS_PER_DAY))
}

function groupByWeek(items: SessionSummary[], today: Date): Map<number, SessionSummary[]> {
  const thisMonday = startOfWeek(today)
  const byWeek = new Map<number, SessionSummary[]>()
  for (const item of items) {
    const week = weekIndexOf(item.date, thisMonday)
    if (Number.isNaN(week)) continue
    const list = byWeek.get(week)
    if (list) list.push(item)
    else byWeek.set(week, [item])
  }
  return byWeek
}

function sum(items: SessionSummary[], pick: (item: SessionSummary) => number | null): number {
  return items.reduce((total, item) => total + (pick(item) || 0), 0)
}

export interface WeekOverview {
  /** 本周练了几次 */
  count: number
  /** 本周总分钟 */
  minutes: number
  /** 本周总组数 */
  sets: number
  /** 连续几周都有训练。本周还没练不算断，从上周开始数 */
  streakWeeks: number
}

export function weekOverview(items: SessionSummary[], today: Date = new Date()): WeekOverview {
  const byWeek = groupByWeek(items, today)
  const thisWeek = byWeek.get(0) || []
  let streakWeeks = 0
  for (let week = thisWeek.length ? 0 : -1; (byWeek.get(week) || []).length > 0; week--) {
    streakWeeks++
  }
  return {
    count: thisWeek.length,
    minutes: sum(thisWeek, (item) => item.durationMin),
    sets: sum(thisWeek, (item) => item.setCount),
    streakWeeks,
  }
}

export type HeatLevel = 0 | 1 | 2 | 3

export interface HeatCell {
  date: string
  /** 当天练了几次 */
  count: number
  level: HeatLevel
  /** 今天之后（本周还没到的日子） */
  future: boolean
}

/** 当天次数 → 颜色深浅 */
function levelOf(count: number): HeatLevel {
  if (count <= 0) return 0
  if (count === 1) return 1
  return count === 2 ? 2 : 3
}

/**
 * 近 n 周的热力图：一列一周、一行一天（周一到周日），最旧的一周在前，
 * 所以按顺序放进「按列填充、7 行」的网格里就是日历的样子。
 */
export function heatmap(items: SessionSummary[], weeks = 12, today: Date = new Date()): HeatCell[] {
  const counts = new Map<string, number>()
  for (const item of items) {
    counts.set(item.date, (counts.get(item.date) || 0) + 1)
  }
  const start = startOfWeek(today)
  start.setDate(start.getDate() - 7 * (weeks - 1))
  const todayStr = toDateStr(today)

  const cells: HeatCell[] = []
  for (let week = 0; week < weeks; week++) {
    for (let day = 0; day < 7; day++) {
      const date = new Date(start)
      date.setDate(start.getDate() + week * 7 + day)
      const dateStr = toDateStr(date)
      const count = counts.get(dateStr) || 0
      cells.push({ date: dateStr, count, level: levelOf(count), future: dateStr > todayStr })
    }
  }
  return cells
}

export interface MonthGroup {
  /** YYYY-MM */
  key: string
  title: string
  count: number
  minutes: number
  items: SessionSummary[]
}

function monthTitle(key: string, today: Date): string {
  const [year, month] = key.split('-').map(Number)
  if (!year || !month) return key
  return year === today.getFullYear() ? `${month}月` : `${year}年${month}月`
}

/** 按月份分组，新的月份在前（要求传入的记录按日期从新到旧） */
export function groupByMonth(items: SessionSummary[], today: Date = new Date()): MonthGroup[] {
  const groups: MonthGroup[] = []
  const byKey = new Map<string, MonthGroup>()
  for (const item of items) {
    const key = item.date.slice(0, 7)
    let group = byKey.get(key)
    if (!group) {
      group = { key, title: monthTitle(key, today), count: 0, minutes: 0, items: [] }
      byKey.set(key, group)
      groups.push(group)
    }
    group.items.push(item)
    group.count++
    group.minutes += item.durationMin || 0
  }
  return groups
}
