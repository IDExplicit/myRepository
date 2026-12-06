<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import { useCoachStore } from '@/stores/coach'
import { useTheme } from '@/theme/useTheme'
import { guardLogin } from '@/utils/auth'
import { ApiError } from '@/utils/request'
import { errorText, safetyFlagLabel, toast } from '@/utils/format'
import { markdownToHtml } from '@/utils/markdown'

/* ================= 页面状态 ================= */

const { themeClass } = useTheme()
const store = useCoachStore()

/** 和后端一致：content 1–4000 字 */
const MAX_LEN = 4000

const EXAMPLES = [
  '练胸日动作顺序怎么安排比较好？',
  '卧推的时候肩膀有点疼，是怎么回事？',
  '深蹲时膝盖总是内扣，怎么纠正？',
  '这周只能练 3 次，帮我排一下',
]

const conversationId = ref<number | null>(null)
const draft = ref('')
/** 打开会话失败的原因（首页进来时拉不到会话列表之类） */
const openError = ref('')
/** 新建会话中：按钮防重复点击 */
const creating = ref(false)

/** 打开会话的序号：连续切换会话时只认最后一次 */
let openSeq = 0

const st = computed(() => {
  const id = conversationId.value
  return id === null ? null : store.convs[id] || null
})

/** 正在回复的时候不能再发 */
const streaming = computed(() => st.value?.turn?.phase === 'streaming')
const canSend = computed(
  () =>
    !!st.value &&
    !st.value.loading &&
    !st.value.missing &&
    !streaming.value &&
    draft.value.trim().length > 0,
)

const isSending = computed(() => streaming.value || !canSend.value)

/**
 * 最后一条是用户消息、后面没有助手回复时，这一轮的状态：
 * streaming（正在回复）或 failed（没收到回复：这次失败了，或者历史里本来就缺一条回复）
 */
const tail = computed<'none' | 'streaming' | 'failed'>(() => {
  const s = st.value
  if (!s) return 'none'
  const last = s.messages[s.messages.length - 1]
  if (!last || last.role !== 'user') return 'none'
  return s.turn && s.turn.phase === 'streaming' ? 'streaming' : 'failed'
})

const turnText = computed(() => (tail.value === 'streaming' && st.value?.turn ? st.value.turn.text : ''))
const turnError = computed(() => (tail.value === 'failed' && st.value?.turn ? st.value.turn.error : ''))

/** 这一条用户消息后面紧跟另一条用户消息：说明这一句当时没有收到回复 */
function isUnanswered(index: number): boolean {
  const s = st.value
  if (!s) return false
  const next = s.messages[index + 1]
  return !!next && next.role === 'user'
}

/** 助手消息的安全标记文案 */
function safetyText(flags: string[]): string {
  return flags.map(safetyFlagLabel).join('；')
}

/** 导航栏标题用会话标题；还没说话的会话没有标题 */
watch(
  () => store.conversations.find((c) => c.id === conversationId.value)?.title || '新对话',
  (title) => uni.setNavigationBarTitle({ title }),
  { immediate: true },
)

/* ================= 打开会话 ================= */

/**
 * 打开一个会话。target 为 null 表示没指定（从首页进来）：接着最近用过的，一个都没有就新建。
 * 会话不存在（404，比如刚在历史会话页删掉）时也换到最近的一个。
 */
async function openConversation(target: number | null) {
  const seq = ++openSeq
  openError.value = ''
  try {
    let id = target
    if (id === null) id = await store.openLatestOrCreate()
    await store.loadMessages(id)
    if (store.conv(id).missing) {
      id = await store.openLatestOrCreate()
      await store.loadMessages(id)
    }
    // 标题来自会话列表；列表拉不下来不影响聊天，所以失败不处理
    store.loadConversations().catch(() => {})
    if (seq !== openSeq) return
    conversationId.value = id
    draft.value = ''
  } catch (err) {
    if (seq !== openSeq) return
    if (err instanceof ApiError && err.code === 'unauthorized') return
    openError.value = errorText(err, '加载失败，请稍后重试')
  }
}

onLoad((query) => {
  if (!guardLogin()) return
  const id = Number(query && query.id)
  openConversation(Number.isFinite(id) && id > 0 ? id : null)
})

onShow(() => {
  if (!guardLogin()) return
  const id = conversationId.value
  if (store.pendingId !== null) {
    // 历史会话页点了某一条或「新建」
    const target = store.pendingId
    store.pendingId = null
    if (target !== id) openConversation(target)
  } else if (id !== null && store.convs[id] && store.convs[id].missing) {
    // 正开着的会话在历史会话页被删了：换到最近的一个
    openConversation(id)
  }
})

// 离开页面时正在进行的回复不中断（状态在 store 里，回来还能接着看），只作废还没完成的打开动作
onUnload(() => {
  openSeq++
})

async function onNewConversation() {
  if (creating.value) return
  creating.value = true
  try {
    const id = await store.createConversation()
    openConversation(id)
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) toast(errorText(err, '新建失败，请稍后重试'))
  } finally {
    creating.value = false
  }
}

function goHistory() {
  uni.navigateTo({ url: '/pages/coach-history/coach-history' })
}

function goProfile() {
  uni.switchTab({ url: '/pages/profile/profile' })
}

/* ================= 发送 ================= */

async function onSend() {
  const id = conversationId.value
  const content = draft.value.trim()
  if (id === null || streaming.value || !content) return
  if (content.length > MAX_LEN) {
    toast(`最多 ${MAX_LEN} 字`)
    return
  }
  draft.value = ''
  const res = await store.send(id, content)
  if (res.kind === 'not-sent' || res.kind === 'busy') {
    // 没发出去：把文字放回输入框，不用重打一遍（用户已经写了别的就不覆盖）
    if (!draft.value.trim()) draft.value = content
    if (res.kind === 'not-sent' && res.error) toast(res.error)
  }
  scrollToBottom()
}

/** 没收到回复：把那句话再发一遍（会作为一条新消息入库，接口没有「重试上一条」） */
function onResend() {
  const s = st.value
  const last = s ? s.messages[s.messages.length - 1] : null
  if (!last || !last.content) return
  draft.value = last.content
  onSend()
}

/* ================= 自动滚到底部 ================= */

let scrollTimer: ReturnType<typeof setTimeout> | null = null

/** 新内容来了滚到底部。攒 60ms 再滚一次：回复是逐字到的，每个字都滚一次会抖 */
function scrollToBottom() {
  if (scrollTimer) return
  scrollTimer = setTimeout(() => {
    scrollTimer = null
    // 给一个很大的值，pageScrollTo 会停在页面底部
    uni.pageScrollTo({ scrollTop: 9999999, duration: 150 })
  }, 60)
}

watch(
  () => {
    const s = st.value
    return s ? `${s.messages.length}|${s.loading}|${tail.value}|${turnText.value.length}` : ''
  },
  () => scrollToBottom(),
)
</script>

<template>
  <view :class="themeClass">
    <view class="chat-page">
      <!-- 工具栏和就医提醒一起吸顶：滚到哪里都看得见 -->
      <view class="chat-header">
        <view class="chat-toolbar">
          <view class="chat-toolbar-main">
            <text class="chat-sub">AI 私教 · 结合你的档案回答</text>
          </view>
          <view class="icon-btn" @tap="goHistory"><view class="ic ic-history" /></view>
          <view class="icon-btn" @tap="onNewConversation"><view class="ic ic-plus" /></view>
        </view>
        <view v-if="st && st.advisories.length" class="notice notice-alert chat-advisory">
          <view class="ic ic-alert notice-icon" />
          <view class="notice-body">
            <view class="notice-title">需要重视 · 就医提醒</view>
            <text v-for="(a, i) in st.advisories" :key="i" class="notice-item">{{ a }}</text>
          </view>
        </view>
      </view>

      <!-- 还没确定会话 -->
      <view v-if="!st" class="chat-scroll">
        <view v-if="openError" class="card list-card">
          <EmptyState icon="alert" title="加载失败" :text="openError">
            <view class="link" @tap="openConversation(null)">点此重试</view>
          </EmptyState>
        </view>
        <view v-else class="card list-card">
          <view class="loading"><view class="spinner" />加载中…</view>
        </view>
      </view>

      <template v-else>
        <view v-if="st.missing" class="chat-scroll">
          <view class="card list-card">
            <EmptyState icon="chat" title="这个会话不存在" text="它可能已经被删除">
              <button class="btn btn-primary btn-sm" :disabled="creating" @tap="onNewConversation">
                新建会话
              </button>
            </EmptyState>
          </view>
        </view>

        <view v-else-if="st.loadError" class="chat-scroll">
          <view class="card list-card">
            <EmptyState icon="alert" title="加载失败" :text="st.loadError">
              <view class="link" @tap="openConversation(conversationId)">点此重试</view>
            </EmptyState>
          </view>
        </view>

        <view v-else-if="st.loading && !st.messages.length" class="chat-scroll">
          <view class="card list-card">
            <view class="loading"><view class="spinner" />加载中…</view>
          </view>
        </view>

        <!-- 空会话 -->
        <view v-else-if="!st.messages.length" class="chat-scroll">
          <view class="card chat-welcome">
            <view class="msg-avatar chat-welcome-avatar"><view class="ic ic-dumbbell" /></view>
            <view class="chat-welcome-title">我是你的 AI 私教</view>
            <view class="chat-welcome-text">
              训练怎么安排、动作怎么做、练完哪里不舒服，都可以问我。我会结合你的档案来回答，涉及伤病时只会给一般性建议，不会替代医生。
            </view>
            <view class="chat-welcome-sub">不知道问什么？点一句试试</view>
            <view v-for="e in EXAMPLES" :key="e" class="example" @tap="draft = e">
              <text class="example-text">{{ e }}</text>
              <view class="ic ic-chevron-right example-add" />
            </view>
          </view>
        </view>

        <!-- 消息 -->
        <view v-else class="chat-scroll">
          <view
            v-for="(m, i) in st.messages"
            :key="m.id"
            class="msg"
            :class="m.role === 'user' ? 'msg-user' : 'msg-assistant'"
          >
            <view v-if="m.role === 'assistant'" class="msg-avatar"><view class="ic ic-dumbbell ic-sm" /></view>
            <view class="msg-body">
              <view class="bubble">
                <!-- 助手的回复是 Markdown（加粗、列表、小标题），渲染成富文本；用户的话照原样显示 -->
                <rich-text v-if="m.role === 'assistant'" :nodes="markdownToHtml(m.content)" />
                <text v-else class="bubble-plain" user-select>{{ m.content }}</text>
              </view>
              <!-- 后面紧跟另一条用户消息：说明这一句当时没有收到回复（重发会把同样的话再发一遍） -->
              <text v-if="m.role === 'user' && isUnanswered(i)" class="msg-unanswered">没有收到回复</text>

              <!-- 助手消息的安全标记和免责声明 -->
              <view v-if="m.role === 'assistant' && m.safetyFlags.length" class="msg-note is-danger">
                <view class="ic ic-shield ic-sm" />
                <text class="msg-note-text">安全提示：{{ safetyText(m.safetyFlags) }}</text>
              </view>
              <view v-if="m.role === 'assistant' && m.disclaimer" class="msg-note">
                <text class="msg-note-text">{{ m.disclaimer }}</text>
              </view>

              <!-- 这次回复新提到了档案里没有的疼痛部位：提示去补充伤病 -->
              <view v-if="m.role === 'assistant' && st.painAreas[m.id]" class="msg-card" @tap="goProfile">
                <text>这次你新提到了疼痛部位：{{ st.painAreas[m.id].join('、') }}</text>
                <view class="msg-card-link">
                  <text>去档案里补上伤病，之后的建议会更贴合你</text>
                  <view class="ic ic-chevron-right ic-sm" />
                </view>
              </view>
            </view>
          </view>

          <!-- 最后一条是用户消息：这一轮正在回复，或者没收到回复 -->
          <view v-if="tail !== 'none'" class="msg msg-assistant">
            <view class="msg-avatar"><view class="ic ic-dumbbell ic-sm" /></view>
            <view class="msg-body">
              <view v-if="tail === 'streaming'" class="bubble">
                <rich-text v-if="turnText" :nodes="markdownToHtml(turnText)" />
                <view v-else class="typing">
                  <view class="typing-dot" />
                  <view class="typing-dot" />
                  <view class="typing-dot" />
                </view>
              </view>
              <view v-else class="msg-failed">
                <text class="msg-failed-title">没收到回复</text>
                <text v-if="turnError" class="msg-failed-text">{{ turnError }}</text>
                <view class="link" @tap="onResend">重发</view>
              </view>
            </view>
          </view>
        </view>
      </template>
    </view>

    <!-- 底部输入栏 -->
    <view v-if="st && !st.missing" class="chat-bar">
      <view class="chat-input-wrap">
        <textarea
          class="chat-input"
          v-model="draft"
          :maxlength="MAX_LEN"
          auto-height
          confirm-type="send"
          :confirm-hold="true"
          :show-confirm-bar="false"
          :cursor-spacing="20"
          placeholder="问训练安排、动作要领、伤病注意…"
          placeholder-class="ph"
          @confirm="onSend"
        />
      </view>
      <button
        class="btn send-btn"
        :class="{ 'is-off': !streaming && !canSend, 'is-busy': streaming }"
        :disabled="isSending"
        @tap="onSend"
      >
        <text v-if="streaming">回复中</text>
        <view v-else class="ic ic-arrow-up" />
      </button>
    </view>
  </view>
</template>
