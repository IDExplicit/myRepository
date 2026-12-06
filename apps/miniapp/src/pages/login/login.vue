<script setup lang="ts">
import { ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { useUserStore } from '@/stores/user'
import { useTheme } from '@/theme/useTheme'
import { getToken, loginByDev, loginByWechat } from '@/utils/auth'
import { toast, toastError } from '@/utils/format'
import { BASE_URL } from '@/config'

const { themeClass } = useTheme()
const userStore = useUserStore()
const nickname = ref('')
const loggingIn = ref(false)

const FEATURES = [
  { icon: 'edit', tint: 'tint-accent', name: '一句话记录', desc: '动作、重量、组数，AI 帮你整理' },
  { icon: 'chat', tint: 'tint-2', name: '随问随答', desc: '结合你的档案和伤病给建议' },
  { icon: 'camera', tint: 'tint-info', name: '拍图识器械', desc: '怎么调、怎么练、注意什么' },
]

onShow(() => {
  // 已登录直接进首页
  if (getToken()) uni.switchTab({ url: '/pages/home/home' })
})

function afterLogin(user: { id: number; displayName: string; nickname: string | null }) {
  userStore.setSummary(user)
  uni.switchTab({ url: '/pages/home/home' })
}

// #ifdef MP-WEIXIN
async function doWechatLogin() {
  if (loggingIn.value) return
  loggingIn.value = true
  try {
    const user = await loginByWechat()
    afterLogin(user)
  } catch (err) {
    toastError(err, '微信登录失败，请重试')
  } finally {
    loggingIn.value = false
  }
}
// #endif

// #ifdef H5
async function doDevLogin() {
  if (loggingIn.value) return
  loggingIn.value = true
  try {
    const user = await loginByDev(nickname.value.trim())
    afterLogin(user)
  } catch (err) {
    toastError(err, '登录失败，请确认本地后端已开启开发者登录')
  } finally {
    loggingIn.value = false
  }
}
// #endif
</script>

<template>
  <view :class="themeClass">
    <view class="page login-page">
      <view class="login-orb login-orb-1" />
      <view class="login-orb login-orb-2" />

      <view class="login-hero">
        <view class="brand-mark"><view class="ic ic-dumbbell ic-xl" /></view>
        <view class="login-title">AI 私教</view>
        <view class="login-sub">说一句话，记下每一次训练</view>

        <view class="feature-list">
          <view v-for="f in FEATURES" :key="f.name" class="feature">
            <view class="icon-tint" :class="f.tint"><view class="ic" :class="'ic-' + f.icon" /></view>
            <view class="feature-text">
              <text class="feature-name">{{ f.name }}</text>
              <text class="feature-desc">{{ f.desc }}</text>
            </view>
          </view>
        </view>
      </view>

      <view class="login-actions">
        <!-- #ifdef MP-WEIXIN -->
        <button class="btn btn-primary btn-lg btn-block" :disabled="loggingIn" @tap="doWechatLogin">
          <view class="ic ic-wechat" />
          <text>{{ loggingIn ? '登录中…' : '微信一键登录' }}</text>
        </button>
        <view class="login-legal">登录后将自动创建你的训练档案</view>
        <!-- #endif -->

        <!-- #ifdef H5 -->
        <view class="field login-field">
          <input
            class="input"
            v-model="nickname"
            placeholder="昵称（选填），不填就是「开发者」"
            placeholder-class="ph"
            :maxlength="30"
          />
        </view>
        <button class="btn btn-primary btn-lg btn-block" :disabled="loggingIn" @tap="doDevLogin">
          {{ loggingIn ? '登录中…' : '开发者登录' }}
        </button>
        <view class="login-legal">
          H5 走开发者登录，需要后端开启 dev-login。当前接口地址：{{ BASE_URL }}
        </view>
        <!-- #endif -->
      </view>
    </view>
  </view>
</template>
