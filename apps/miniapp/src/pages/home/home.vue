<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { useUserStore } from '@/stores/user'
import { useTheme } from '@/theme/useTheme'
import { apiListSessions } from '@/api/training'
import type { SessionSummary } from '@/api/types'
import { guardLogin } from '@/utils/auth'
import { ApiError } from '@/utils/request'
import { formatDateDisplay, todayStr } from '@/utils/date'
import { recentWeeksRange, weekOverview } from '@/utils/trainingStats'
import { avatarText, toastError } from '@/utils/format'

const { themeClass } = useTheme()
const userStore = useUserStore()
const recent = ref<SessionSummary[]>([])
const loading = ref(false)
const loadFailed = ref(false)
/** 近 12 周的记录：本周数据和「连续周」要用到比 30 天更长的范围 */
const sessions = ref<SessionSummary[]>([])

const greeting = computed(() => {
  const h = new Date().getHours()
  if (h < 5) return '夜深了'
  if (h < 11) return '早上好'
  if (h < 14) return '中午好'
  if (h < 18) return '下午好'
  return '晚上好'
})

const todayDisplay = computed(() => formatDateDisplay(todayStr()))

const week = computed(() => weekOverview(sessions.value))

const avatar = computed(() => avatarText(userStore.displayName))

onShow(() => {
  if (!guardLogin()) return
  // 昵称只有从登录页登录时才会写进 store；令牌失效后静默重新登录（包括旧版本升级）时没人写，
  // 问候语就会一直显示占位的「健身者」。这里补取一次档案，取过之后就不再请求
  if (!userStore.me) userStore.fetchMe().catch(() => {})
  loadRecent()
})

async function loadRecent() {
  loading.value = true
  try {
    const res = await apiListSessions(recentWeeksRange(12))
    sessions.value = res.items
    recent.value = res.items.slice(0, 3)
    loadFailed.value = false
  } catch (err) {
    // 未登录/登录过期由拦截层跳登录页，这里只处理其它错误
    if (!(err instanceof ApiError && err.code === 'unauthorized')) {
      loadFailed.value = true
      toastError(err, '加载失败')
    }
  } finally {
    loading.value = false
  }
}

function goLog() {
  uni.navigateTo({ url: '/pages/log-input/log-input' })
}
function goHistory() {
  uni.switchTab({ url: '/pages/history/history' })
}
function goProfile() {
  uni.switchTab({ url: '/pages/profile/profile' })
}
function goDetail(id: number) {
  uni.navigateTo({ url: `/pages/detail/detail?id=${id}` })
}
function goCoach() {
  uni.navigateTo({ url: '/pages/coach/coach' })
}
function goEquipment() {
  uni.navigateTo({ url: '/pages/equipment/equipment' })
}
</script>

<template>
  <view :class="themeClass">
    <view class="page">
      <view class="home-head">
        <view>
          <view class="eyebrow">{{ todayDisplay }}</view>
          <view class="home-title">{{ greeting }}，{{ userStore.displayName }}</view>
        </view>
        <view class="avatar" @tap="goProfile">{{ avatar }}</view>
      </view>

      <!-- 本周概览 -->
      <view class="card week-card">
        <view class="stat-grid">
          <view class="stat">
            <view class="stat-num">{{ week.count }}</view>
            <view class="stat-label">本周训练</view>
          </view>
          <view class="stat">
            <view class="stat-num">{{ week.minutes }}</view>
            <view class="stat-label">分钟</view>
          </view>
          <view class="stat">
            <view class="stat-num">{{ week.sets }}</view>
            <view class="stat-label">组</view>
          </view>
          <view class="stat stat-accent">
            <view class="stat-num">{{ week.streakWeeks }}</view>
            <view class="stat-label">连续周</view>
          </view>
        </view>
      </view>

      <!-- 最主要的入口：记一笔 -->
      <view class="hero-card" @tap="goLog">
        <view class="icon-tint icon-tint-lg tint-solid"><view class="ic ic-edit ic-lg" /></view>
        <view class="hero-text">
          <text class="hero-title">记一笔训练</text>
          <text class="hero-sub">一句话，AI 帮你整理成记录</text>
        </view>
        <view class="ic ic-arrow-right hero-arrow" />
      </view>

      <view class="action-grid">
        <view class="card action-card" @tap="goCoach">
          <view class="icon-tint tint-2"><view class="ic ic-chat" /></view>
          <text class="action-name">问私教</text>
          <text class="action-sub">训练疑问随时问</text>
        </view>
        <view class="card action-card" @tap="goEquipment">
          <view class="icon-tint tint-info"><view class="ic ic-camera" /></view>
          <text class="action-name">识别器械</text>
          <text class="action-sub">拍一张就知道怎么用</text>
        </view>
      </view>

      <view class="section-head">
        <text class="section-title">最近训练</text>
        <view v-if="recent.length" class="section-link" @tap="goHistory">
          <text>全部记录</text>
          <view class="ic ic-chevron-right ic-sm" />
        </view>
      </view>

      <view v-if="loading && !recent.length" class="card list-card">
        <view class="loading"><view class="spinner" />加载中…</view>
      </view>

      <view v-else-if="loadFailed" class="card list-card">
        <EmptyState icon="alert" title="加载失败" text="网络好像不太顺">
          <view class="link" @tap="loadRecent">点此重试</view>
        </EmptyState>
      </view>

      <view v-else-if="!recent.length" class="card list-card">
        <EmptyState icon="dumbbell" title="还没有训练记录" text="从「记一笔训练」开始，一句话就行">
          <button class="btn btn-primary btn-sm" @tap="goLog">去记一笔</button>
        </EmptyState>
      </view>

      <view v-else class="card list-card">
        <SessionItem v-for="item in recent" :key="item.id" :item="item" @select="goDetail(item.id)" />
      </view>
    </view>
  </view>
</template>
