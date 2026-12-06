<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { useCoachStore } from '@/stores/coach'
import { useTheme } from '@/theme/useTheme'
import type { CoachConversationSummary } from '@/api/types'
import { guardLogin } from '@/utils/auth'
import { ApiError } from '@/utils/request'
import { formatChatTime } from '@/utils/date'
import { toastError } from '@/utils/format'

const { themeClass } = useTheme()
const store = useCoachStore()
const loading = ref(false)
const loadFailed = ref(false)
const creating = ref(false)

onShow(() => {
  if (!guardLogin()) return
  load()
})

async function load() {
  loading.value = true
  try {
    await store.loadConversations()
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

/** 副标题：「最近的在前 · 共 3 个会话」 */
const subtitle = computed(() =>
  store.conversations.length ? `最近的在前 · 共 ${store.conversations.length} 个会话` : '最近的在前',
)

/** 「6 条消息 · 今天 14:05」 */
function convSub(c: CoachConversationSummary): string {
  const time = formatChatTime(c.updatedAt)
  return `${c.messageCount} 条消息${time ? ` · ${time}` : ''}`
}

/** 对话页就在上一页时回到它（它 onShow 时会切到 pendingId）；不是从对话页进来的就直接换成对话页 */
function backToChat() {
  const pages = getCurrentPages()
  const prev = pages[pages.length - 2]
  if (prev && prev.route === 'pages/coach/coach') uni.navigateBack()
  else uni.redirectTo({ url: `/pages/coach/coach?id=${store.pendingId}` })
}

function onPick(conv: CoachConversationSummary) {
  store.pendingId = conv.id
  backToChat()
}

async function onNew() {
  if (creating.value) return
  creating.value = true
  try {
    store.pendingId = await store.createConversation()
    backToChat()
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) toastError(err, '新建失败，请稍后重试')
  } finally {
    creating.value = false
  }
}

function onDelete(conv: CoachConversationSummary) {
  uni.showModal({
    title: '删除这个会话？',
    content: `「${conv.title || '新对话'}」里的 ${conv.messageCount} 条消息都会删除，无法恢复`,
    confirmText: '删除',
    confirmColor: '#dc2626',
    success: (res) => {
      if (res.confirm) doDelete(conv.id)
    },
  })
}

async function doDelete(id: number) {
  try {
    await store.deleteConversation(id)
    uni.showToast({ title: '已删除', icon: 'success' })
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) toastError(err, '删除失败，请稍后重试')
  }
}
</script>

<template>
  <view :class="themeClass">
    <view class="page">
      <view class="page-head row-between">
        <text class="page-sub">{{ subtitle }}</text>
        <button class="btn btn-soft btn-sm" :disabled="creating" @tap="onNew">
          <view class="ic ic-plus ic-sm" />
          <text>新对话</text>
        </button>
      </view>

      <view v-if="loading && !store.conversations.length" class="card list-card">
        <view class="loading"><view class="spinner" />加载中…</view>
      </view>

      <view v-else-if="loadFailed" class="card list-card">
        <EmptyState icon="alert" title="加载失败" text="网络好像不太顺">
          <view class="link" @tap="load">点此重试</view>
        </EmptyState>
      </view>

      <view v-else-if="!store.conversations.length" class="card list-card">
        <EmptyState icon="chat" title="还没有会话" text="点「新对话」开始问私教" />
      </view>

      <view v-else class="card list-card">
        <view v-for="c in store.conversations" :key="c.id" class="conv-item" @tap="onPick(c)">
          <view class="icon-tint tint-2"><view class="ic ic-chat" /></view>
          <view class="conv-main">
            <view class="conv-title">{{ c.title || '新对话' }}</view>
            <view class="conv-sub">{{ convSub(c) }}</view>
          </view>
          <view class="conv-delete" @tap.stop="onDelete(c)"><view class="ic ic-trash ic-sm" /></view>
        </view>
      </view>
    </view>
  </view>
</template>
