<script setup lang="ts">
/**
 * 等 AI 的遮罩：识别训练、识别器械要等几秒，比系统的 loading 更能说清楚「在干什么」。
 * 样式在 styles/components.css 的 .processing。
 */
defineOptions({
  options: { styleIsolation: 'apply-shared', virtualHost: true },
})

withDefaults(
  defineProps<{
    title: string
    text?: string
    /** 图标名 */
    icon?: string
  }>(),
  { text: '', icon: 'sparkles' },
)
</script>

<template>
  <view class="processing">
    <view class="processing-card">
      <view class="processing-icon"><view class="ic ic-lg" :class="'ic-' + icon" /></view>
      <view class="processing-title">{{ title }}</view>
      <view v-if="text" class="processing-text">{{ text }}</view>
      <view class="processing-bar" />
    </view>
  </view>
</template>
