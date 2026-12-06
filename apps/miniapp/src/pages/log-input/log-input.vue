<script setup lang="ts">
import { computed, ref } from 'vue'
import { useDraftStore } from '@/stores/draft'
import { useTheme } from '@/theme/useTheme'
import { apiExtract } from '@/api/training'
import { ApiError } from '@/utils/request'
import { formatDateDisplay, todayStr } from '@/utils/date'
import { toast, toastError } from '@/utils/format'

const { themeClass } = useTheme()
const draftStore = useDraftStore()
const text = ref('')
const submitting = ref(false)
const today = todayStr()
const todayDisplay = formatDateDisplay(today)

/** 示例：点一下整句填进输入框。tag 是分类标签的配色类名 */
const EXAMPLES = [
  { label: '练胸', tag: '', text: '昨天练胸，卧推 60kg 5x5，最后力竭' },
  { label: '练背', tag: 'tag-info', text: '周二练背 70 分钟，引体向上 3 组每组 8 个，划船 50kg 4x10，RPE 7' },
  { label: '有氧', tag: 'tag-warn', text: '今天跑了 5 公里，用时 30 分钟' },
  { label: '练腿', tag: 'tag-muted', text: '前天练腿：深蹲 100kg 5x5，腿举 120kg 3x12，练完 RPE 8' },
]

const STEPS = [
  { name: '说一句话', desc: '不用管格式，日期、重量、组数 AI 都能认' },
  { name: '核对卡片', desc: '识别结果先给你看，哪里不对都可以改' },
  { name: '确认入库', desc: '核对无误后才保存到训练记录' },
]

const MAX_LEN = 4000
const charCount = computed(() => text.value.length)

function useExample(example: string) {
  text.value = example
}

async function onExtract() {
  const t = text.value.trim()
  if (!t) {
    toast('先描述一下这次训练')
    return
  }
  if (t.length > MAX_LEN) {
    toast(`最多 ${MAX_LEN} 字`)
    return
  }
  submitting.value = true
  try {
    const result = await apiExtract({ text: t, date: today })
    draftStore.setExtract(result)
    uni.navigateTo({ url: '/pages/confirm/confirm' })
  } catch (err) {
    // unauthorized：拦截层已跳登录页，不再弹错误
    if (!(err instanceof ApiError && err.code === 'unauthorized')) {
      toastError(err, '识别失败，请稍后重试')
    }
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <view :class="themeClass">
    <view class="page">
      <view class="page-head">
        <view class="page-title">这次练了什么？</view>
        <view class="page-sub">用你自己的话说，AI 整理成标准记录</view>
      </view>

      <view class="card composer">
        <textarea
          class="composer-input"
          v-model="text"
          :maxlength="MAX_LEN"
          placeholder="动作、重量、组数、感受，怎么顺口怎么说。比如：昨天练胸，卧推 60kg 5x5，最后两组力竭"
          placeholder-class="ph"
          auto-height
        />
        <view class="composer-foot">
          <text class="composer-count" :class="{ 'is-over': charCount > MAX_LEN }">
            {{ charCount }} / {{ MAX_LEN }}
          </text>
          <button class="btn btn-primary" :disabled="submitting" @tap="onExtract">
            <view class="ic ic-sparkles ic-sm" />
            <text>{{ submitting ? '识别中…' : '开始识别' }}</text>
          </button>
        </view>
      </view>
      <view class="inline-hint tight">
        <view class="ic ic-calendar ic-sm" />
        <text>今天是 {{ todayDisplay }}，「昨天」按这个日期推算</text>
      </view>

      <view class="section-head">
        <text class="section-title">不知道怎么写？点一句试试</text>
      </view>
      <view v-for="e in EXAMPLES" :key="e.text" class="example" @tap="useExample(e.text)">
        <text class="tag example-tag" :class="e.tag">{{ e.label }}</text>
        <text class="example-text">{{ e.text }}</text>
        <view class="ic ic-plus example-add" />
      </view>

      <view class="section-head">
        <text class="section-title">识别之后</text>
      </view>
      <view class="card steps">
        <view v-for="(s, i) in STEPS" :key="s.name" class="step">
          <text class="step-num">{{ i + 1 }}</text>
          <view class="step-text">
            <text class="step-name">{{ s.name }}</text>
            <text class="step-desc">{{ s.desc }}</text>
          </view>
        </view>
      </view>
    </view>

    <!-- 等 AI 的几秒：遮罩比系统的 loading 更能说清楚在干什么 -->
    <ProcessingOverlay v-if="submitting" title="AI 正在整理你的训练" text="识别动作、重量和组数，通常十几秒" />
  </view>
</template>
