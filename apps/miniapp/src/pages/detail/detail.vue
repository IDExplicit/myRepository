<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad, onShow } from '@dcloudio/uni-app'
import { apiDeleteSession, apiGetSession } from '@/api/training'
import type { SessionDetail, SetEntry, SorenessEntry } from '@/api/types'
import { useTheme } from '@/theme/useTheme'
import { guardLogin } from '@/utils/auth'
import { ApiError } from '@/utils/request'
import { formatDateDisplay } from '@/utils/date'
import { toast, toastError } from '@/utils/format'
import { SCALE_1_5, setTypeLabel } from '@/utils/trainingDraft'

const { themeClass } = useTheme()
const session = ref<SessionDetail | null>(null)
const loading = ref(false)
const loadFailed = ref(false)
const deleting = ref(false)
let sessionId = 0

onLoad((query) => {
  const id = Number(query && query.id)
  sessionId = Number.isFinite(id) ? id : 0
})

onShow(() => {
  if (!guardLogin()) return
  load()
})

async function load() {
  if (!sessionId) {
    toast('缺少记录 ID')
    return
  }
  loading.value = true
  try {
    session.value = await apiGetSession(sessionId)
    loadFailed.value = false
  } catch (err) {
    // 不是自己的记录、或已被删除，后端都返回 404 not_found：按「没有这条记录」展示
    if (err instanceof ApiError && err.code === 'not_found') {
      session.value = null
      loadFailed.value = false
    } else if (!(err instanceof ApiError && err.code === 'unauthorized')) {
      loadFailed.value = true
      toastError(err, '加载失败')
    }
  } finally {
    loading.value = false
  }
}

/* ---------------- 展示辅助 ---------------- */

interface SetSegment {
  /** 数值，加粗显示 */
  num: string
  /** 数值后面的单位（前面带一个空格） */
  unit: string
  /** 和下一段之间的连接符：× 或 · */
  sep: string
}

/** 秒数 → 一段「数字 + 单位」：620 → 620 秒，3600 → 60 分钟，620 秒 → 10 分 20 秒 */
function durationSegment(sec: number): SetSegment {
  if (sec < 60) return { num: String(sec), unit: ' 秒', sep: '·' }
  const minutes = Math.floor(sec / 60)
  const rest = sec % 60
  if (rest === 0) return { num: String(minutes), unit: ' 分钟', sep: '·' }
  return { num: `${minutes} 分 ${rest}`, unit: ' 秒', sep: '·' }
}

/**
 * 一组的数值，拆成几段给模板分段显示。
 * 有值的都列出来，不按组类型藏字段：有氧距离通常同时记了用时，按类型藏会把记下来的用时吞掉。
 */
function setSegments(s: SetEntry): SetSegment[] {
  const segs: SetSegment[] = []
  if (s.distanceM != null) segs.push({ num: String(s.distanceM), unit: ' 米', sep: '·' })
  if (s.durationSec != null) segs.push(durationSegment(s.durationSec))
  if (s.weightKg != null) segs.push({ num: String(s.weightKg), unit: ' kg', sep: s.reps != null ? '×' : '·' })
  else if (s.reps != null && s.setType === 'bodyweight') segs.push({ num: '自重', unit: '', sep: '×' })
  if (s.reps != null) segs.push({ num: String(s.reps), unit: ' 次', sep: '' })
  return segs.map((seg, i) => (i === segs.length - 1 ? { ...seg, sep: '' } : seg))
}

const totalSets = computed(() => session.value?.exercises.reduce((n, e) => n + e.sets.length, 0) || 0)

/** 一条酸痛记录的文案。程度可能没有（AI 没给、后端允许为空），有备注也带上 */
function sorenessText(s: SorenessEntry): string {
  const severity = s.severity != null ? `（${s.severity}/5）` : ''
  return `${s.area}${severity}${s.note ? `：${s.note}` : ''}`
}

/** 反馈里任何一项有值才显示整张卡片 */
const hasFeedback = computed(() => {
  const fb = session.value?.feedback
  if (!fb) return false
  return fb.soreness.length > 0 || fb.energy != null || fb.sleepHours != null || fb.sleepQuality != null || !!fb.notes
})

/** 概要行：几月几日 周几 · 地点 */
const whenAndWhere = computed(() => {
  const s = session.value
  if (!s) return ''
  return [formatDateDisplay(s.date), s.location].filter(Boolean).join(' · ')
})

function onDelete() {
  if (!sessionId || deleting.value) return
  uni.showModal({
    title: '删除这条训练记录？',
    content: '删除后无法恢复',
    confirmText: '删除',
    confirmColor: '#dc2626',
    success: (res) => {
      if (!res.confirm) return
      doDelete()
    },
  })
}

async function doDelete() {
  deleting.value = true
  try {
    await apiDeleteSession(sessionId)
    uni.showToast({ title: '已删除', icon: 'success' })
    setTimeout(() => uni.switchTab({ url: '/pages/history/history' }), 500)
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) {
      toastError(err, '删除失败，请稍后重试')
    }
  } finally {
    deleting.value = false
  }
}
</script>

<template>
  <view :class="themeClass">
    <view class="page">
      <view v-if="loading && !session" class="card list-card">
        <view class="loading"><view class="spinner" />加载中…</view>
      </view>

      <view v-else-if="loadFailed" class="card list-card">
        <EmptyState icon="alert" title="加载失败" text="网络好像不太顺">
          <view class="link" @tap="load">点此重试</view>
        </EmptyState>
      </view>

      <view v-else-if="!session" class="card list-card">
        <EmptyState icon="dumbbell" title="没有这条记录" text="它可能已被删除" />
      </view>

      <template v-else>
        <!-- 概要 -->
        <view class="detail-hero">
          <view class="eyebrow">{{ whenAndWhere }}</view>
          <view class="detail-title">{{ session.name || '未命名训练' }}</view>
          <view v-if="session.bodyParts.length" class="tags">
            <text v-for="p in session.bodyParts" :key="p" class="tag">{{ p }}</text>
          </view>
        </view>

        <view class="card">
          <view class="stat-grid">
            <view class="stat">
              <view class="stat-num">{{ session.durationMin != null ? session.durationMin : '—' }}</view>
              <view class="stat-label">分钟</view>
            </view>
            <view class="stat">
              <view class="stat-num">{{ session.sessionRpe != null ? session.sessionRpe : '—' }}</view>
              <view class="stat-label">整体 RPE</view>
            </view>
            <view class="stat">
              <view class="stat-num">{{ session.exercises.length }}</view>
              <view class="stat-label">动作</view>
            </view>
            <view class="stat">
              <view class="stat-num">{{ totalSets }}</view>
              <view class="stat-label">组</view>
            </view>
          </view>
        </view>

        <view v-if="session.note" class="detail-note">{{ session.note }}</view>

        <!-- 动作 -->
        <view class="section-head"><text class="section-title">动作明细</text></view>
        <view v-for="(ex, i) in session.exercises" :key="i" class="card exercise">
          <view class="exercise-head">
            <text class="exercise-index">{{ i + 1 }}</text>
            <view class="exercise-name-wrap">
              <view class="exercise-name">{{ ex.name || ex.rawName }}</view>
              <view v-if="ex.name && ex.name !== ex.rawName" class="exercise-raw">原话：{{ ex.rawName }}</view>
            </view>
            <text v-if="ex.match.status === 'ambiguous'" class="badge badge-info">已确认</text>
          </view>

          <view v-if="ex.muscles.length" class="tags exercise-tags">
            <text v-for="m in ex.muscles" :key="m" class="tag tag-muted">{{ m }}</text>
          </view>
          <view v-if="ex.caution" class="caution">
            <view class="ic ic-shield ic-sm" />
            <text>伤病提醒：{{ ex.caution }}</text>
          </view>

          <view v-if="ex.sets.length" class="set-list">
            <view v-for="(s, si) in ex.sets" :key="si" class="setline">
              <text class="setline-idx">{{ si + 1 }}</text>
              <text v-if="s.setType !== 'normal'" class="setline-type">
                <text class="tag tag-muted">{{ setTypeLabel(s.setType) }}</text>
              </text>
              <view class="setline-val">
                <text v-if="setSegments(s).length === 0" class="muted">—</text>
                <text v-for="(seg, k) in setSegments(s)" :key="k" class="setline-seg">
                  <text class="setline-num">{{ seg.num }}</text>
                  <text v-if="seg.unit" class="setline-unit">{{ seg.unit }}</text>
                  <text v-if="seg.sep" class="setline-sep">{{ seg.sep }}</text>
                </text>
              </view>
              <text v-if="s.unitConverted" class="setline-flag">磅已换算</text>
              <text v-if="s.rpe != null" class="setline-rpe">RPE {{ s.rpe }}</text>
            </view>
          </view>
          <view v-else class="set-empty">没有记录组数</view>

          <view v-if="ex.note" class="exercise-note">备注：{{ ex.note }}</view>
        </view>

        <!-- 身体反馈 -->
        <view v-if="hasFeedback" class="card">
          <view class="card-head"><text class="card-title">身体反馈</text></view>

          <view v-if="session.feedback.soreness.length" class="feedback-row">
            <view class="feedback-label"><view class="ic ic-heart ic-sm" /><text>酸痛</text></view>
            <view class="feedback-val">
              <text v-for="(s, i) in session.feedback.soreness" :key="i" class="soreness-item">
                {{ sorenessText(s) }}
              </text>
            </view>
          </view>
          <view v-if="session.feedback.energy != null" class="feedback-row">
            <view class="feedback-label"><view class="ic ic-zap ic-sm" /><text>精力</text></view>
            <view class="feedback-val">
              <text class="feedback-num">{{ session.feedback.energy }}</text>
              <text class="feedback-unit">/ 5</text>
              <view class="feedback-dots">
                <view
                  v-for="n in SCALE_1_5"
                  :key="n"
                  class="feedback-dot"
                  :class="{ 'is-on': session.feedback.energy != null && n <= session.feedback.energy }"
                />
              </view>
            </view>
          </view>
          <view v-if="session.feedback.sleepHours != null" class="feedback-row">
            <view class="feedback-label"><view class="ic ic-moon ic-sm" /><text>睡眠</text></view>
            <view class="feedback-val">
              <text class="feedback-num">{{ session.feedback.sleepHours }}</text>
              <text class="feedback-unit">小时</text>
              <view class="feedback-dots">
                <view
                  v-for="n in SCALE_1_5"
                  :key="n"
                  class="feedback-dot"
                  :class="{ 'is-on': session.feedback.sleepQuality != null && n <= session.feedback.sleepQuality }"
                />
              </view>
            </view>
          </view>
          <view v-if="session.feedback.notes" class="feedback-row">
            <view class="feedback-label"><text>备注</text></view>
            <view class="feedback-val">{{ session.feedback.notes }}</view>
          </view>
        </view>

        <button class="btn btn-quiet-danger btn-block detail-delete" :disabled="deleting" @tap="onDelete">
          <view class="ic ic-trash ic-sm" />
          <text>删除这条记录</text>
        </button>
      </template>
    </view>
  </view>
</template>
