<script setup lang="ts">
/**
 * 空状态 / 加载失败：一个图标、一句标题、一句说明， slot 里可以放按钮。
 * 样式在 styles/components.css 的 .empty。
 */
defineOptions({
  options: { styleIsolation: 'apply-shared', virtualHost: true },
})

withDefaults(
  defineProps<{
    /** 图标名（styles/icons.css 里的 .ic-xxx） */
    icon?: string
    title?: string
    text?: string
  }>(),
  { icon: '', title: '', text: '' },
)
</script>

<template>
  <view class="empty">
    <view v-if="icon" class="empty-icon"><view class="ic ic-lg" :class="'ic-' + icon" /></view>
    <view v-if="title" class="empty-title">{{ title }}</view>
    <view v-if="text" class="empty-text">{{ text }}</view>
    <slot />
  </view>
</template>
