<script setup lang="ts">
import { computed } from 'vue'
import type { SessionSummary } from '@/api/types'
import { todayStr } from '@/utils/date'

/**
 * 训练记录条目：首页「最近训练」和训练记录列表共用。
 * 样式在 styles/components.css 的 .session-item。
 */
defineOptions({
  options: { styleIsolation: 'apply-shared', virtualHost: true },
})

const props = defineProps<{
  item: SessionSummary
  /** 最多显示几个部位 */
  maxParts?: number
}>()

/** 点了这一条。事件名不用 tap：组件里再抛一个叫 tap 的自定义事件，和原生点击同名，容易混 */
const emit = defineEmits<{
  (e: 'select'): void
}>()

const WEEK_LABELS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

const dateParts = computed(() => {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(props.item.date)
  if (!m) return { day: '', week: '' }
  const d = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]))
  return { day: m[3], week: Number.isNaN(d.getTime()) ? '' : WEEK_LABELS[d.getDay()] }
})

const isToday = computed(() => props.item.date === todayStr())

const shownParts = computed(() => props.item.bodyParts.slice(0, props.maxParts || 2))
</script>

<template>
  <view class="session-item" @tap="emit('select')">
    <view class="date-block" :class="{ 'is-today': isToday }">
      <text class="date-day">{{ dateParts.day }}</text>
      <text class="date-week">{{ dateParts.week }}</text>
    </view>
    <view class="session-main">
      <view class="session-name">{{ item.name || '未命名训练' }}</view>
      <view v-if="shownParts.length" class="session-tags tags">
        <text v-for="p in shownParts" :key="p" class="tag">{{ p }}</text>
        <text v-if="item.bodyParts.length > shownParts.length" class="tag tag-muted">
          +{{ item.bodyParts.length - shownParts.length }}
        </text>
      </view>
      <view v-else class="session-tags tags">
        <text class="tag tag-muted">未标注部位</text>
      </view>
      <view class="session-meta">
        <view class="meta-item"><view class="ic ic-layers ic-sm" /><text>{{ item.exerciseCount }} 动作</text></view>
        <view class="meta-item"><view class="ic ic-list ic-sm" /><text>{{ item.setCount }} 组</text></view>
        <view v-if="item.durationMin != null" class="meta-item">
          <view class="ic ic-clock ic-sm" /><text>{{ item.durationMin }} 分钟</text>
        </view>
      </view>
    </view>
    <view class="ic ic-chevron-right session-arrow" />
  </view>
</template>
