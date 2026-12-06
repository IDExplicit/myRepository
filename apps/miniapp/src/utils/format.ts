/**
 * 展示文案与小工具。
 * 训练记录专用的（组类型文案、匹配状态文案、1–5 评分）在 utils/trainingDraft.ts 里，
 * 那个模块不依赖 uni，能在 Node 里直接测；这里不重复定义。
 */
import { ApiError } from '@/utils/request'
import type { ExperienceLevel, Goal, InjuryStatus, Sex } from '@/api/types'
import { toNum } from '@/utils/trainingDraft'

// 页面一直从 utils/format 引 toNum，这里转出保持引用路径不变
export { toNum }

/* ---------------- 错误提示 ---------------- */

/** 把任意异常转成可读文案；登录态类错误由拦截层处理，这里不再弹 */
export function errorText(err: unknown, fallback = '操作失败，请稍后重试'): string {
  if (err instanceof ApiError) {
    if (err.code === 'unauthorized') return ''
    // 后端的 validation_error 用 details 逐项说明，比兜底的「参数不合法」具体
    if (err.details && err.details.length) return err.details[0].message || err.message
    return err.message || fallback
  }
  if (err instanceof Error && err.message) return err.message
  return fallback
}

/** 统一 toast 错误（登录态错误不弹，避免与跳转提示重复） */
export function toastError(err: unknown, fallback?: string): void {
  const text = errorText(err, fallback || '操作失败，请稍后重试')
  if (text) uni.showToast({ title: text, icon: 'none' })
}

export function toast(title: string): void {
  uni.showToast({ title, icon: 'none' })
}

/* ---------------- 安全标记 ---------------- */

/** 安全标记的文案。词表来自 AI 服务的 core/safety.py；以后新增的标记不认识时原样显示编码 */
const SAFETY_FLAG_LABELS: Record<string, string> = {
  pain_or_injury_mentioned: '提到了疼痛或伤病',
  medical_topic: '涉及医疗话题',
}

export function safetyFlagLabel(flag: string): string {
  return SAFETY_FLAG_LABELS[flag] || flag
}

/* ---------------- 文本 ---------------- */

/** 连续两个及以上的汉字 */
const CJK_NAME = /^[\u4e00-\u9fa5]{2,}$/

/** 头像里放一个字：两个以上汉字的名字取最后一个字（「阿浩」→「浩」），其它的取第一个字 */
export function avatarText(name: string): string {
  const chars = Array.from(name)
  if (!chars.length) return '友'
  return CJK_NAME.test(name) ? chars[chars.length - 1] : chars[0]
}

/** 文本域 → 每行一项的数组（去掉空行） */
export function linesToArray(text: string): string[] {
  return text
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter((s) => s.length > 0)
}

/* ---------------- 档案里的枚举选项 ---------------- */

export const SEX_OPTIONS: Array<{ value: Sex | null; label: string }> = [
  { value: null, label: '未填写' },
  { value: 'male', label: '男' },
  { value: 'female', label: '女' },
  { value: 'other', label: '其他' },
]

export const GOAL_OPTIONS: readonly Goal[] = ['增肌', '减脂', '力量', '体能', '体态改善']
export const LEVEL_OPTIONS: readonly ExperienceLevel[] = ['新手', '初级', '中级', '高级']

export const INJURY_STATUS_OPTIONS: Array<{ value: InjuryStatus; label: string }> = [
  { value: 'active', label: '当前存在' },
  { value: 'history', label: '既往' },
]
