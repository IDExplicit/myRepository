/**
 * 接口类型定义 —— 字段名以 docs/architecture/app-api.md 为准。
 */

/* ---------------- 通用 ---------------- */

/**
 * 统一响应外壳（app-api.md「通用约定」）。/api/v1 的 JSON 响应不论成功失败都是这个形状：
 * 成功时 HTTP 2xx、code 是 ok、接口自己的数据在 data 里；失败时 HTTP >= 400、data 是 null。
 * utils/request 的 request() 已经把它解掉了，接口函数和页面拿到的直接是 data。
 * 不带外壳的只有三种：204 没有响应体、流式对话的 SSE 事件流、GET /healthz。
 */
export interface ApiEnvelope<T> {
  /** 成功固定是 ok，失败是 ApiErrorCode */
  code: 'ok' | ApiErrorCode
  message: string
  /** 失败时是 null */
  data: T | null
  requestId: string
  /** 只有 validation_error 带 */
  details?: FieldError[]
}

/**
 * 错误码表（app-api.md「通用约定」）。请求没发到后端时由客户端自己产生的
 * network_error / timeout 不在其中，见 utils/request.ts 的 ClientErrorCode。
 */
export type ApiErrorCode =
  | 'validation_error' // 400 参数不合法，带 details
  | 'unauthorized' // 401 没带 accessToken，或者它的签名不对、已过期
  | 'invalid_refresh_token' // 401 刷新令牌没带、已过期、已被用过或已登出（只出现在 POST /auth/refresh）
  | 'wx_login_failed' // 401 微信登录失败
  | 'dev_login_disabled' // 403 当前环境不允许开发者登录
  | 'not_found' // 404 资源不存在，或不属于当前用户
  | 'method_not_allowed' // 405 路径对但请求方法不对
  | 'rate_limited' // 429 当天调用 AI 的次数已到上限
  | 'ai_service_error' // 502 AI 服务返回错误或返回的内容不合格
  | 'ai_service_timeout' // 504 AI 服务超时
  | 'internal_error' // 500 其他错误

/**
 * 失败的外壳里前端用到的字段。utils/request 的 parseErrorBody 解析出来就是它，
 * 外壳里的 data 此时是 null，不在这里。只有 validation_error 带 details。
 */
export interface ApiErrorBody {
  code: ApiErrorCode
  message: string
  requestId?: string
  details?: FieldError[]
}

export interface FieldError {
  field: string
  message: string
}

/* ---------------- 登录 / 我 ---------------- */

export type Sex = 'male' | 'female' | 'other'

export interface UserSummary {
  id: number
  displayName: string
  nickname: string | null
}

/**
 * 登录（wx-login / dev-login）和刷新（refresh）响应的 data：一对令牌 + 用户摘要。
 * accessToken 短期有效；refreshToken 长期有效，每次刷新都重新计时。
 */
export interface AuthResponse {
  /** JWT，放在 Authorization: Bearer 里 */
  accessToken: string
  /** 不可猜测的随机串，只用来调 POST /auth/refresh 换新的一对令牌；同一个只能换一次 */
  refreshToken: string
  /** accessToken 的有效期（秒） */
  expiresIn: number
  user: UserSummary
}

export type InjuryStatus = 'active' | 'history'

export interface Injury {
  area: string
  description: string
  status: InjuryStatus
  medicalAdvice: string | null
}

/** 训练目标；后端只接受这五个值之一（UserService.GOALS） */
export type Goal = '增肌' | '减脂' | '力量' | '体能' | '体态改善'

/** 经验水平；后端只接受这四个值之一（UserService.LEVELS） */
export type ExperienceLevel = '新手' | '初级' | '中级' | '高级'

export interface BodyMetrics {
  heightCm: number | null
  weightKg: number | null
  bodyFatPct: number | null
  measuredOn: string | null
}

export interface Me {
  id: number
  displayName: string
  nickname: string | null
  sex: Sex | null
  birthDate: string | null
  goal: Goal | null
  experienceLevel: ExperienceLevel | null
  trainingDaysPerWeek: number | null
  sessionLengthMin: number | null
  availableEquipment: string[]
  preferences: string[]
  injuries: Injury[]
  bodyMetrics: BodyMetrics | null
  /** 用户行还没写入时间时后端返回 null */
  createdAt: string | null
}

/** PUT /me/profile 的请求体（字段子集，null 表示清空） */
export interface ProfilePatch {
  nickname?: string | null
  sex?: Sex | null
  birthDate?: string | null
  goal?: Goal | null
  experienceLevel?: ExperienceLevel | null
  trainingDaysPerWeek?: number | null
  sessionLengthMin?: number | null
  availableEquipment?: string[] | null
  preferences?: string[] | null
}

/* ---------------- 训练记录 ---------------- */

export type MatchStatus = 'exact' | 'alias' | 'fuzzy' | 'ambiguous' | 'unknown'

export type SetType =
  | 'normal'
  | 'warmup'
  | 'bodyweight'
  | 'dropset'
  | 'failure'
  | 'timed'
  | 'distance'

/**
 * ambiguous 时候选的标准动作。带 id：用户选中后前端把 exerciseId 设成它，业务后端照此入库。
 * muscles / caution 是「选了它之后该入库的值」，选中后也一并取用。
 * 旧后端、旧数据里的候选可能没有这两项，所以按可选处理：没有就当成 [] / null。
 */
export interface ExerciseCandidate {
  id: string
  name: string
  muscles?: string[] | null
  caution?: string | null
}

export interface ExerciseMatch {
  id: string | null
  name: string
  status: MatchStatus
  score: number | null
  /** ambiguous 时的候选，每项带 id、name，以及选中后该入库的 muscles / caution */
  candidates: ExerciseCandidate[]
}

export interface SetEntry {
  weightKg: number | null
  /** true 表示这一组原本是磅，已经换算成公斤 */
  unitConverted: boolean
  /** 次数、秒数、米数在后端是整数列（AI 契约里也是 integer），带小数会被悄悄截断 */
  reps: number | null
  rpe: number | null
  setType: SetType
  durationSec: number | null
  distanceM: number | null
  note: string | null
}

export interface ExerciseEntry {
  rawName: string
  exerciseId: string | null
  name: string | null
  match: ExerciseMatch
  muscles: string[]
  caution: string | null
  note: string | null
  sets: SetEntry[]
}

export interface SorenessEntry {
  area: string
  /** 1–5；AI 没给出程度时是 null（后端校验允许为空，展示时要兼容） */
  severity: number | null
  note: string | null
}

export interface Feedback {
  /** 后端把酸痛备注当作「疼痛出现的时机」放进用户上下文，入库时不能弄丢 */
  soreness: SorenessEntry[]
  energy: number | null
  sleepHours: number | null
  sleepQuality: number | null
  notes: string | null
}

/** 训练记录结构（确认卡片与入库后的数据同构） */
export interface TrainingRecord {
  /** 训练日期。抽取时原话没提日期就是 null，入库时必填 */
  date: string | null
  /** 用户原话里的日期说法，仅展示用 */
  dateText: string | null
  name: string | null
  /** 整数分钟 */
  durationMin: number | null
  /** 1–10，可以带小数（如 7.5） */
  sessionRpe: number | null
  bodyParts: string[]
  location: string | null
  note: string | null
  exercises: ExerciseEntry[]
  feedback: Feedback
}

/**
 * POST /training/extract 响应：训练记录 + 抽取信息。
 * 后端把 AI 结果里的数组/feedback 原样透传，可能为 null；apiExtract() 会把它们规整成
 * 空数组 / 默认对象，所以页面拿到的 ExtractResult 一定是下面这个完整形状。
 */
export interface ExtractResult extends TrainingRecord {
  requestId: string
  warnings: string[]
  unresolved: string[]
  safetyFlags: string[]
  advisories: string[]
}

/** GET /training/sessions 列表项 */
export interface SessionSummary {
  id: number
  date: string
  name: string | null
  durationMin: number | null
  sessionRpe: number | null
  bodyParts: string[]
  exerciseCount: number
  setCount: number
}

/** GET /training/sessions/{id} / POST /training/sessions 响应 */
export interface SessionDetail extends TrainingRecord {
  id: number
  /** 入库时校验过日期必填，所以已入库的记录一定有日期 */
  date: string
  createdAt: string
  updatedAt: string
}

/* ---------------- 私教对话 ---------------- */

/** GET /coach/conversations 列表项、POST /coach/conversations 响应 */
export interface CoachConversationSummary {
  id: number
  /** 第一条用户消息的前 20 个字；会话里还没有消息时为 null */
  title: string | null
  /** 新建的空会话还没用过时为 null */
  updatedAt: string | null
  messageCount: number
}

export type CoachRole = 'user' | 'assistant'

/** GET /coach/conversations/{id}/messages 列表项 */
export interface CoachMessage {
  id: number
  role: CoachRole
  content: string
  createdAt: string
  /** 助手消息：那一次回复的安全标记；用户消息是 [] */
  safetyFlags: string[]
  /** 助手消息：涉及疼痛或医疗话题时的免责声明；用户消息是 null */
  disclaimer: string | null
}

/** 流里 error 事件的 code（app-api.md「私教对话」） */
export type CoachStreamErrorCode = 'ai_service_error' | 'ai_service_timeout' | 'internal_error'

/**
 * POST /coach/conversations/{id}/messages 的流事件。
 * 响应是 text/event-stream，每个事件一行 `data: <json>`；顺序 start → 若干 delta → meta，出错时以 error 结束。
 */
export type CoachStreamEvent = CoachStartEvent | CoachDeltaEvent | CoachMetaEvent | CoachErrorEvent

export interface CoachStartEvent {
  type: 'start'
  requestId: string | null
  /** 就医提醒，非空时必须醒目展示 */
  advisories: string[]
}

export interface CoachDeltaEvent {
  type: 'delta'
  text: string
}

/** meta 表示这一轮结束：用户消息和助手消息都已入库 */
export interface CoachMetaEvent {
  type: 'meta'
  requestId: string | null
  userMessage: CoachMessage
  assistantMessage: CoachMessage
  /** 更新后的会话信息 */
  conversation: CoachConversationSummary
  /** 业务后端是否更新了滚动摘要，前端忽略 */
  summaryUpdated: boolean
  /** 这次新提到的疼痛部位（档案里还没有的），非空时提示去档案补充伤病 */
  newPainAreas: string[]
}

export interface CoachErrorEvent {
  type: 'error'
  code: CoachStreamErrorCode
  /** 可以直接给用户看的中文 */
  message: string
}

/* ---------------- 器械识别 ---------------- */

/** `knowledge_base` 器械库里有、guide 有值；`model_only` 模型认出了但库里没收录、guide 为 null；`unknown` 没认出 */
export type EquipmentSource = 'knowledge_base' | 'model_only' | 'unknown'

export interface EquipmentCandidate {
  name: string
  confidence: number | null
}

/** 视觉模型的识别结果；没认出时 name 通常是「无法识别」，description 说明原因 */
export interface EquipmentIdentification {
  name: string
  category: string | null
  /** 识别把握 0–1 */
  confidence: number | null
  /** 画面中能确认的结构特征 */
  visibleParts: string[]
  /** 不确定时的候选器械 */
  candidates: EquipmentCandidate[]
  description: string | null
}

export interface EquipmentCommonError {
  /** 错误动作 */
  error: string
  /** 纠正方法 */
  fix: string
  /** 短期不适风险 */
  shortTermRisk: string | null
  /** 长期慢性损伤隐患 */
  longTermRisk: string | null
}

export interface EquipmentAlternative {
  name: string
  reason: string
}

/** 来自器械库的使用资料 */
export interface EquipmentGuide {
  setup: string[]
  steps: string[]
  breathing: string | null
  commonErrors: EquipmentCommonError[]
  alternatives: EquipmentAlternative[]
  /** 难度变式，键是 easier / harder 这类；app-api.md 的示例里没列这个字段，有值才展示 */
  variations: Record<string, string>
}

/** 结合用户档案的个性化提示 */
export interface EquipmentPersonalization {
  /** 以用户目前的伤病情况是否适合使用 */
  suitable: boolean
  personalNotes: string[]
  /** 针对用户的调整建议 */
  modifications: string[]
  /** 需要立即停止并注意的情况 */
  cautions: string[]
}

/** POST /equipment/recognize 响应 */
export interface EquipmentRecognizeResult {
  requestId: string
  identification: EquipmentIdentification | null
  /** source 不是 knowledge_base 时为 null */
  equipmentId: string | null
  /** 知识库标准名称；未收录时等于识别名称 */
  canonicalName: string
  source: EquipmentSource
  match: ExerciseMatch | null
  category: string | null
  targetMuscles: string[]
  guide: EquipmentGuide | null
  /** 没有用户档案、或个性化生成失败时为 null */
  personalization: EquipmentPersonalization | null
  warnings: string[]
  safetyFlags: string[]
  advisories: string[]
}
