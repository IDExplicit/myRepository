<script setup lang="ts">
import { computed, ref } from 'vue'
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app'
import { apiListSessions } from '@/api/training'
import type { SessionSummary } from '@/api/types'
import { useTheme } from '@/theme/useTheme'
import { guardLogin } from '@/utils/auth'
import { ApiError } from '@/utils/request'
import { heatmap, groupByMonth, recentWeeksRange, weekOverview } from '@/utils/trainingStats'
import { toastError } from '@/utils/format'

const { themeClass, pageBg, dark } = useTheme()
const items = ref<SessionSummary[]>([])
const loading = ref(false)
const loadFailed = ref(false)

/** 看近 12 周：热力图和「连续周」都需要比 30 天更长的范围 */
const RANGE_TEXT = '近 12 周'
/** 热力图左边一列的星期几：只标一、三、五、日，免得太挤 */
const WEEKDAY_LABELS = ['一', '', '三', '', '五', '', '日']
const HEAT_LEVELS = [0, 1, 2, 3]

onShow(() => {
  if (!guardLogin()) return
  load()
})

onPullDownRefresh(async () => {
  await load()
  uni.stopPullDownRefresh()
})

async function load() {
  loading.value = true
  try {
    const res = await apiListSessions(recentWeeksRange(12))
    items.value = res.items
    loadFailed.value = false
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) {
      loadFailed.value = true
      toastError(err, '加载失败')
    }
  } finally {
    loading.value = false
  }
}

/* ---------------- 由记录算出来的展示数据 ---------------- */

const overview = computed(() => weekOverview(items.value))

const totalMinutes = computed(() => items.value.reduce((n, item) => n + (item.durationMin || 0), 0))

const heatCells = computed(() => heatmap(items.value))

const groups = computed(() => groupByMonth(items.value))

/** 页头的一句话：练得多的时候顺口夸一句 */
const headline = computed(() => {
  const count = items.value.length
  if (!count) return ''
  return count >= 4 ? `${count} 次训练，坚持得不错` : `${count} 次训练`
})

function goDetail(id: number) {
  uni.navigateTo({ url: `/pages/detail/detail?id=${id}` })
}
function goLog() {
  uni.navigateTo({ url: '/pages/log-input/log-input' })
}
</script>

<template>
  <!-- #ifdef MP-WEIXIN -->
  <!-- 这一页有下拉刷新：露出的底色和加载点的颜色在小程序上是页面级的配置，不跟着风格走的话，
       夜训风格下深色的点落在近黑的底上，看不出正在刷新 -->
  <page-meta :background-color="pageBg" :background-text-style="dark ? 'light' : 'dark'" />
  <!-- #endif -->
  <view :class="themeClass">
    <view class="page">
      <view v-if="loading && !items.length" class="card list-card">
        <view class="loading"><view class="spinner" />加载中…</view>
      </view>

      <view v-else-if="loadFailed" class="card list-card">
        <EmptyState icon="alert" title="加载失败" text="网络好像不太顺">
          <view class="link" @tap="load">点此重试</view>
        </EmptyState>
      </view>

      <view v-else-if="!items.length" class="card list-card">
        <EmptyState icon="dumbbell" title="还没有训练记录" text="记一笔，让 AI 私教看到你的坚持">
          <button class="btn btn-primary btn-sm" @tap="goLog">去记一笔训练</button>
        </EmptyState>
      </view>

      <template v-else>
        <view class="page-head row-between">
          <view>
            <view class="eyebrow">{{ RANGE_TEXT }}</view>
            <view class="page-title">{{ headline }}</view>
          </view>
          <button class="btn btn-soft btn-sm" @tap="goLog">
            <view class="ic ic-plus ic-sm" />
            <text>记一笔</text>
          </button>
        </view>

        <!-- 概览 + 热力图：一列一周，颜色越深练得越多 -->
        <view class="card">
          <view class="stat-grid">
            <view class="stat">
              <view class="stat-num">{{ items.length }}</view>
              <view class="stat-label">训练次数</view>
            </view>
            <view class="stat">
              <view class="stat-num">{{ totalMinutes }}</view>
              <view class="stat-label">总分钟</view>
            </view>
            <view class="stat stat-accent">
              <view class="stat-num">{{ overview.streakWeeks }}</view>
              <view class="stat-label">连续周</view>
            </view>
          </view>

          <view class="heatmap">
            <view class="heatmap-body">
              <view class="heatmap-weekdays">
                <text v-for="(label, i) in WEEKDAY_LABELS" :key="i">{{ label }}</text>
              </view>
              <view class="heatmap-grid">
                <view
                  v-for="cell in heatCells"
                  :key="cell.date"
                  class="heat-cell"
                  :class="'heat-' + cell.level"
                />
              </view>
            </view>
            <view class="heatmap-foot">
              <text>11 周前</text>
              <view class="heatmap-legend">
                <text>少</text>
                <view v-for="level in HEAT_LEVELS" :key="level" class="heat-dot" :class="'heat-' + level" />
                <text>多</text>
              </view>
              <text>本周</text>
            </view>
          </view>
        </view>

        <!-- 按月分组 -->
        <view v-for="g in groups" :key="g.key">
          <view class="month-head">
            <text class="month-title">{{ g.title }}</text>
            <text class="month-count">{{ g.count }} 次 · {{ g.minutes }} 分钟</text>
          </view>
          <view class="card list-card">
            <SessionItem
              v-for="item in g.items"
              :key="item.id"
              :item="item"
              :max-parts="3"
              @select="goDetail(item.id)"
            />
          </view>
        </view>
      </template>
    </view>
  </view>
</template>
