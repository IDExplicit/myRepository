/**
 * 确认卡片的编辑模型：把 extract 的结果变成可编辑的表单（输入框用字符串），
 * 再转回入库用的训练记录结构。纯函数，不依赖 uni，可以在 Node 里直接测。
 *
 * 后端入库时不重新匹配动作——前端回传什么就存什么（TrainingService.save）。
 * 所以用户改名、选候选、切组类型之后，要由这里把 exerciseId / name / match / muscles
 * 这些字段改成一致的状态，不能带着过期的匹配信息入库。
 */
import type {
  ExerciseCandidate,
  ExerciseEntry,
  ExtractResult,
  MatchStatus,
  SetEntry,
  SetType,
  TrainingRecord,
} from '@/api/types'

export type EditSet = {
  key: number
  setType: SetType
  weightKg: string
  reps: string
  rpe: string
  durationSec: string
  distanceM: string
  unitConverted: boolean
  /** 抽取出来的每组备注：页面上只展示、不编辑，原样带回 */
  note: string | null
}

export type EditSoreness = {
  key: number
  area: string
  severity: number
  /** 什么时候酸、什么感觉 */
  note: string
}

export type EditExercise = {
  key: number
  /** 识别时的原话；手动添加的动作是空串。用来判断用户有没有改名 */
  originalRawName: string
  rawName: string
  /** ambiguous 时用户选中的候选；入库后 exerciseId / name / muscles / caution 都取它的 */
  chosen: ExerciseCandidate | null
  /** ambiguous 时用户点了「都不是，按原话记录」 */
  dismissed: boolean
  exerciseId: string | null
  name: string | null
  matchStatus: MatchStatus
  matchName: string
  matchScore: number | null
  candidates: ExerciseCandidate[]
  muscles: string[]
  caution: string | null
  /** 动作备注，如「与卧推超级组」 */
  note: string
  sets: EditSet[]
}

export type EditRecord = {
  date: string | null
  dateText: string | null
  name: string
  durationMin: string
  /** 整体 RPE，字符串是为了允许 7.5 这样的值；空串表示没填 */
  sessionRpe: string
  bodyParts: string[]
  location: string
  note: string
  exercises: EditExercise[]
  feedback: {
    soreness: EditSoreness[]
    energy: number | null
    sleepHours: string
    sleepQuality: number | null
    notes: string
  }
}

/* ---------------- 常量 ---------------- */

/** 组类型的顺序，picker 的下标按它来 */
export const SET_TYPE_ORDER: SetType[] = [
  'normal',
  'warmup',
  'bodyweight',
  'dropset',
  'failure',
  'timed',
  'distance',
]

export const SET_TYPE_LABELS: Record<SetType, string> = {
  normal: '正式组',
  warmup: '热身组',
  bodyweight: '自重',
  dropset: '递减组',
  failure: '力竭组',
  timed: '计时',
  distance: '有氧距离',
}

/** picker 的 range：标签按 SET_TYPE_ORDER 排好 */
export const SET_TYPE_OPTIONS: string[] = SET_TYPE_ORDER.map((t) => SET_TYPE_LABELS[t])

export function setTypeLabel(t: SetType): string {
  return SET_TYPE_LABELS[t] || t
}

/** 组类型在 picker 里的下标；约定之外的值当成第一项 */
export function setTypeIndex(t: SetType): number {
  return Math.max(SET_TYPE_ORDER.indexOf(t), 0)
}

export const MATCH_STATUS_LABELS: Record<MatchStatus, string> = {
  exact: '完全匹配',
  alias: '别名匹配',
  fuzzy: '近似匹配',
  ambiguous: '待确认',
  unknown: '未收录',
}

export const SCALE_1_5 = [1, 2, 3, 4, 5]

/** 用户新增一条酸痛记录时的默认程度 */
const DEFAULT_SORENESS = 2

/* ---------------- 小工具 ---------------- */

function toInput(v: number | null | undefined): string {
  return v === null || v === undefined ? '' : String(v)
}

/** 字符串 → number；空串或非法返回 null */
export function toNum(v: string | number | null | undefined): number | null {
  if (v === null || v === undefined) return null
  const s = String(v).trim()
  if (!s) return null
  const n = Number(s)
  return Number.isFinite(n) ? n : null
}

/** 输入框里填了几位小数 */
function decimals(text: string): number {
  const value = text.trim()
  const dot = value.indexOf('.')
  return dot < 0 ? 0 : value.length - dot - 1
}

/**
 * 小数位上限，和后端数据库列的精度一致。列只留这么多位，入库时会悄悄四舍五入
 * （填 60.125 会存成 60.13），不如在这里拦住让用户改。
 */
const MAX_DECIMALS = { weightKg: 2, rpe: 1, sleepHours: 1 }

/** 重量的上限，同样是列的上限（DECIMAL(6,2)） */
const MAX_WEIGHT_KG = 9999.99

function clean(v: string): string | null {
  const s = v.trim()
  return s ? s : null
}

/** 任意值 → 去掉首尾空白的非空字符串或 null。接口里的文本字段可能是 null、缺失，或者类型不对 */
function textOrNull(v: unknown): string | null {
  return typeof v === 'string' ? clean(v) : null
}

function list<T>(v: T[] | null | undefined): T[] {
  return Array.isArray(v) ? v : []
}

/** 字符串数组：去掉空白项 */
function strList(v: string[] | null | undefined): string[] {
  return list(v)
    .map((s) => clean(s))
    .filter((s): s is string => s !== null)
}

/**
 * 候选动作：id 和 name 都是字符串的才算。后端原样透传 AI 的结果，
 * 这里不替它补 id——没有 id 的候选选了也没法按 ID 入库。
 * muscles / caution 是「选了它之后该入库的值」，一并带上；旧后端的候选没有这两项，存成空的。
 */
function candidateList(v: unknown): ExerciseCandidate[] {
  if (!Array.isArray(v)) return []
  const out: ExerciseCandidate[] = []
  for (const item of v) {
    if (!item || typeof item !== 'object') continue
    const c = item as Partial<ExerciseCandidate>
    const id = typeof c.id === 'string' ? c.id.trim() : ''
    const name = typeof c.name === 'string' ? c.name.trim() : ''
    if (id && name) out.push({ id, name, muscles: strList(c.muscles), caution: textOrNull(c.caution) })
  }
  return out
}

/** 1–5 的整数才保留，其它（越界、小数、非数字）当作没填 */
function scale15(v: unknown): number | null {
  return typeof v === 'number' && Number.isInteger(v) && v >= 1 && v <= 5 ? v : null
}

/** 用户手动添加的动作：没有识别时的原话 */
export function isManual(ex: EditExercise): boolean {
  return ex.originalRawName.trim() === ''
}

/** 用户有没有改过动作名字（手动添加的不算改名） */
export function isRenamed(ex: EditExercise): boolean {
  return !isManual(ex) && ex.rawName.trim() !== ex.originalRawName.trim()
}

/** 有候选可选的动作卡：改过名之后就按新名字走，不再让用户选 */
export function showCandidates(ex: EditExercise): boolean {
  return ex.matchStatus === 'ambiguous' && ex.candidates.length > 0 && !isRenamed(ex)
}

/** ambiguous 但用户还没处理（没选候选、没点「都不是」）：保存前必须先处理 */
export function needsChoice(ex: EditExercise): boolean {
  return showCandidates(ex) && !ex.chosen && !ex.dismissed
}

/** 用户选中某个候选：入库时 exerciseId 取它的 id、name 取它的 name，muscles / caution 也取它带的
 * （rawName 保留原话）。存拷贝而不是 candidates 里的那个对象：候选列表以后怎么变，选中的这一个都不该跟着变 */
export function chooseCandidate(ex: EditExercise, candidate: ExerciseCandidate): void {
  ex.chosen = {
    id: candidate.id,
    name: candidate.name,
    muscles: strList(candidate.muscles),
    caution: textOrNull(candidate.caution),
  }
  ex.dismissed = false
}

export function isChosen(ex: EditExercise, candidate: ExerciseCandidate): boolean {
  return !!ex.chosen && ex.chosen.id === candidate.id && ex.chosen.name === candidate.name
}

/** 候选都不对：按原话记录（unknown），不再拦着保存 */
export function dismissCandidates(ex: EditExercise): void {
  ex.chosen = null
  ex.dismissed = true
}

/* ---------------- 识别结果 → 编辑态 ---------------- */

let keySeq = 1
function nextKey(): number {
  return keySeq++
}

export function createEditRecord(src: ExtractResult): EditRecord {
  const fb = src.feedback
  return {
    date: src.date ?? null,
    dateText: src.dateText ?? null,
    name: src.name || '',
    durationMin: toInput(src.durationMin),
    sessionRpe: toInput(src.sessionRpe),
    bodyParts: strList(src.bodyParts),
    location: src.location || '',
    note: src.note || '',
      exercises: list(src.exercises).map((ex) => {
        const match = ex.match
        return {
          ...createEditExercise(),
          originalRawName: ex.rawName || '',
          rawName: ex.rawName || '',
          exerciseId: ex.exerciseId ?? null,
          name: ex.name ?? null,
          matchStatus: match?.status ?? 'unknown',
          matchName: match?.name ?? '',
          matchScore: match?.score ?? null,
          candidates: candidateList(match?.candidates),
          muscles: strList(ex.muscles),
        caution: ex.caution ?? null,
        note: ex.note || '',
        sets: list(ex.sets).map((s) => createEditSet(s)),
      }
    }),
    feedback: {
      soreness: list(fb?.soreness).map((s) => createSoreness(s.area, s.severity, s.note)),
      energy: scale15(fb?.energy),
      sleepHours: toInput(fb?.sleepHours),
      sleepQuality: scale15(fb?.sleepQuality),
      notes: fb?.notes || '',
    },
  }
}

export function createEditSet(src?: SetEntry | null, fallbackType: SetType = 'normal'): EditSet {
  return {
    key: nextKey(),
    setType: src?.setType ?? fallbackType,
    weightKg: toInput(src?.weightKg),
    reps: toInput(src?.reps),
    rpe: toInput(src?.rpe),
    durationSec: toInput(src?.durationSec),
    distanceM: toInput(src?.distanceM),
    unitConverted: !!src?.unitConverted,
    note: src?.note ?? null,
  }
}

/** 加一组：类型沿用最后一组的，数值留空让用户填 */
export function appendSet(ex: EditExercise): void {
  const last = ex.sets[ex.sets.length - 1]
  ex.sets.push(createEditSet(null, last ? last.setType : 'normal'))
}

export function createEditExercise(): EditExercise {
  return {
    key: nextKey(),
    originalRawName: '',
    rawName: '',
    chosen: null,
    dismissed: false,
    exerciseId: null,
    name: null,
    matchStatus: 'unknown',
    matchName: '',
    matchScore: null,
    candidates: [],
    muscles: [],
    caution: null,
    note: '',
    sets: [],
  }
}

export function createSoreness(
  area: string | null | undefined = '',
  severity: number | null | undefined = null,
  note: string | null | undefined = null,
): EditSoreness {
  return {
    key: nextKey(),
    area: (area || '').trim(),
    severity: scale15(severity) ?? DEFAULT_SORENESS,
    note: note || '',
  }
}

/* ---------------- 编辑态 → 入库 payload ---------------- */

/** 这一组类型下显示哪些输入框；没显示的字段入库时清空，做到所见即所存 */
export function setShows(s: { setType: SetType }): {
  weight: boolean
  reps: boolean
  rpe: boolean
  duration: boolean
  distance: boolean
} {
  const timed = s.setType === 'timed'
  const distance = s.setType === 'distance'
  return {
    // 自重组也可能是负重引体向上，所以只有计时、距离两种类型不显示重量
    weight: !timed && !distance,
    reps: !timed && !distance,
    rpe: true,
    // 有氧距离通常也记用时，所以 distance 类型同时显示秒数
    duration: timed || distance,
    distance,
  }
}

export type SetField = {
  key: 'weightKg' | 'reps' | 'durationSec' | 'distanceM' | 'rpe'
  /** 输入框前面的单位 */
  unit: string
  placeholder: string
  /** uni input 的 type：digit 带小数点 */
  inputType: 'digit' | 'number'
}

/** 这一组在页面上要显示的输入框，顺序即显示顺序。和 setShows 一致，页面只认这一个 */
export function setFields(s: { setType: SetType }): SetField[] {
  const show = setShows(s)
  const fields: Array<SetField | false> = [
    show.weight && { key: 'weightKg', unit: 'kg', placeholder: '重量', inputType: 'digit' },
    show.reps && { key: 'reps', unit: '次', placeholder: '次数', inputType: 'number' },
    show.duration && { key: 'durationSec', unit: '秒', placeholder: '时长', inputType: 'number' },
    show.distance && { key: 'distanceM', unit: '米', placeholder: '距离', inputType: 'number' },
    { key: 'rpe', unit: 'RPE', placeholder: '1-10', inputType: 'digit' },
  ]
  return fields.filter((f): f is SetField => f !== false)
}

function toSetEntry(s: EditSet): SetEntry {
  const show = setShows(s)
  return {
    weightKg: show.weight ? toNum(s.weightKg) : null,
    unitConverted: show.weight && s.unitConverted,
    reps: show.reps ? toNum(s.reps) : null,
    rpe: toNum(s.rpe),
    setType: s.setType,
    durationSec: show.duration ? toNum(s.durationSec) : null,
    distanceM: show.distance ? toNum(s.distanceM) : null,
    note: s.note,
  }
}

function toExerciseEntry(ex: EditExercise): ExerciseEntry {
  const rawName = ex.rawName.trim()
  const sets = ex.sets.map(toSetEntry)
  const note = clean(ex.note)

  // 改过名字，或者用户认定候选都不对：按约定当成动作库里没有的动作（unknown：name 等于
  // rawName）照样入库。原来的 exerciseId / 部位 / 伤病提醒都是针对识别时那个动作的，不能再带过去
  if (isRenamed(ex) || ex.dismissed) {
    return {
      rawName,
      exerciseId: null,
      name: rawName,
      match: { id: null, name: rawName, status: 'unknown', score: null, candidates: [] },
      muscles: [],
      caution: null,
      note,
      sets,
    }
  }

  // ambiguous 且用户选了候选：按 app-api.md，exerciseId 设成候选的 id、name 设成候选的 name，
  // 入库时业务后端照此记录。status 仍然是 ambiguous（枚举里没有「用户已确认」这个值）
  if (ex.chosen) {
    return {
      rawName,
      exerciseId: ex.chosen.id,
      name: ex.chosen.name,
      match: {
        id: ex.chosen.id,
        name: ex.chosen.name,
        status: ex.matchStatus,
        score: ex.matchScore,
        candidates: ex.candidates,
      },
      // 部位和伤病提醒也取所选候选带的值，和卡片上显示的是同一份。候选没带就是空：
      // 动作在 ambiguous 时没有归到任何条目上，识别结果里没有可以退回去用的值
      muscles: shownMuscles(ex),
      caution: shownCaution(ex),
      note,
      sets,
    }
  }

  const name = ex.matchStatus === 'unknown' ? rawName : ex.name || ex.matchName || rawName
  return {
    rawName,
    exerciseId: ex.exerciseId,
    name,
    match: {
      id: ex.exerciseId,
      name: ex.matchName || rawName,
      status: ex.matchStatus,
      score: ex.matchScore,
      candidates: ex.candidates,
    },
    muscles: strList(ex.muscles),
    caution: ex.caution,
    note,
    sets,
  }
}

/** 入库请求体：训练记录的结构（不带 requestId / warnings 等抽取信息） */
export function toTrainingRecord(e: EditRecord): TrainingRecord {
  return {
    date: e.date,
    // dateText 只用来展示，后端的列只有 30 个字：原话里的日期说法太长时截断，免得入库被拒
    dateText: e.dateText && e.dateText.length > 30 ? e.dateText.slice(0, 30) : e.dateText,
    name: clean(e.name),
    durationMin: toNum(e.durationMin),
    sessionRpe: toNum(e.sessionRpe),
    bodyParts: strList(e.bodyParts),
    location: clean(e.location),
    note: clean(e.note),
    exercises: e.exercises.map(toExerciseEntry),
    feedback: {
      // 部位没填的条目不入库（后端会拒掉空部位）
      soreness: e.feedback.soreness
        .map((s) => ({ area: clean(s.area), severity: s.severity, note: clean(s.note) }))
        .filter((s): s is { area: string; severity: number; note: string | null } => s.area !== null),
      energy: e.feedback.energy,
      sleepHours: toNum(e.feedback.sleepHours),
      sleepQuality: e.feedback.sleepQuality,
      notes: clean(e.feedback.notes),
    },
  }
}

/* ---------------- 校验 ---------------- */

/**
 * 返回第一条问题的文案；没有问题返回 null。
 * 数值范围与后端 TrainingService.validate 一致；整数检查比后端严——reps / 秒数 / 米数在后端
 * 是整数列，小数会被悄悄截断，不如在这里拦住让用户改。
 */
export function validateRecord(e: EditRecord): string | null {
  if (!e.date) return '请选择训练日期'
  const sessionRpe = toNum(e.sessionRpe)
  if (sessionRpe !== null && (sessionRpe < 1 || sessionRpe > 10)) {
    return '整体 RPE 需在 1–10 之间'
  }
  if (decimals(e.sessionRpe) > MAX_DECIMALS.rpe) return '整体 RPE 最多一位小数'
  const durationMin = toNum(e.durationMin)
  if (durationMin !== null && (durationMin < 0 || !Number.isInteger(durationMin))) {
    return '时长需是 0 或正整数（分钟）'
  }
  if (e.exercises.length === 0) return '至少要有一个动作'

  for (let i = 0; i < e.exercises.length; i++) {
    const ex = e.exercises[i]
    const rawName = ex.rawName.trim()
    if (!rawName) return `第 ${i + 1} 个动作没填名称`
    if (rawName.length > 100) return `「${rawName.slice(0, 12)}…」名称最长 100 字`
    if (needsChoice(ex)) {
      return `「${rawName}」识别不确定，请选一个标准名称，或点「都不是，按原话记录」`
    }
    for (const s of ex.sets) {
      const show = setShows(s)
      const rpe = toNum(s.rpe)
      if (rpe !== null && (rpe < 1 || rpe > 10)) return `「${rawName}」有组的 RPE 不在 1–10 之间`
      if (decimals(s.rpe) > MAX_DECIMALS.rpe) return `「${rawName}」有组的 RPE 最多一位小数`
      if (show.weight) {
        const v = toNum(s.weightKg)
        if (v !== null && v < 0) return `「${rawName}」的重量不能为负数`
        if (v !== null && v > MAX_WEIGHT_KG) return `「${rawName}」的重量不能超过 ${MAX_WEIGHT_KG} kg`
        if (decimals(s.weightKg) > MAX_DECIMALS.weightKg) return `「${rawName}」的重量最多两位小数`
      }
      if (show.reps) {
        const v = toNum(s.reps)
        if (v !== null && (v < 0 || !Number.isInteger(v))) return `「${rawName}」的次数需是 0 或正整数`
      }
      if (show.duration) {
        const v = toNum(s.durationSec)
        if (v !== null && (v < 0 || !Number.isInteger(v))) return `「${rawName}」的秒数需是 0 或正整数`
      }
      if (show.distance) {
        const v = toNum(s.distanceM)
        if (v !== null && (v < 0 || !Number.isInteger(v))) return `「${rawName}」的距离需是 0 或正整数（米）`
      }
    }
  }

  const sleepHours = toNum(e.feedback.sleepHours)
  if (sleepHours !== null && (sleepHours < 0 || sleepHours > 24)) {
    return '睡眠时长需在 0–24 小时之间'
  }
  if (decimals(e.feedback.sleepHours) > MAX_DECIMALS.sleepHours) return '睡眠时长最多一位小数'
  return null
}

/* ---------------- 展示辅助 ---------------- */

/** 动作卡片右上角的徽标 */
/** 徽标配色类名（styles/components.css 的 .badge-xxx）；空串是默认的中性色 */
export function matchBadge(ex: EditExercise): { text: string; cls: string } {
  if (isManual(ex)) return { text: '手动添加', cls: '' }
  if (isRenamed(ex)) return { text: '已改名', cls: '' }
  if (ex.chosen) return { text: '已确认', cls: 'badge-info' }
  if (ex.dismissed) return { text: '按原话记录', cls: '' }
  switch (ex.matchStatus) {
    case 'exact':
    case 'alias':
    case 'fuzzy':
      return { text: MATCH_STATUS_LABELS[ex.matchStatus], cls: 'badge-ok' }
    case 'ambiguous':
      return { text: '待确认', cls: 'badge-warn' }
    default:
      return { text: '未收录', cls: '' }
  }
}

/** 卡片上显示的部位：选了候选就是候选带的（入库的也是它），否则是识别结果里的 */
export function shownMuscles(ex: EditExercise): string[] {
  return strList(ex.chosen ? ex.chosen.muscles : ex.muscles)
}

/** 卡片上显示的伤病提醒，取值规则同 shownMuscles */
export function shownCaution(ex: EditExercise): string | null {
  return textOrNull(ex.chosen ? ex.chosen.caution : ex.caution)
}

/** 动作卡片里「对应哪个标准动作」那一行的文案 */
export function matchLineText(ex: EditExercise): string {
  if (isManual(ex)) return '手动添加的动作，按输入的名称记录'
  if (isRenamed(ex)) return '已改名：按新名称记录，不沿用原动作的匹配信息'
  if (ex.chosen) return `已确认：${ex.chosen.name}`
  if (ex.dismissed) return '已选「都不是」：按原话记录'
  if (ex.matchStatus === 'ambiguous') {
    return ex.candidates.length ? '识别不确定，请从候选里选一个' : '识别不太确定，请核对动作名称'
  }
  if (ex.matchStatus === 'unknown') return '动作库未收录，按原话记录'
  const score = ex.matchScore === null ? '' : `（${Math.round(ex.matchScore * 100)}%）`
  return `标准动作：${ex.matchName || ex.rawName}${score}`
}
