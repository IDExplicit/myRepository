/**
 * 用户信息（Pinia）：登录摘要 + 完整档案 /me。
 */
import { defineStore } from 'pinia'
import type { BodyMetrics, Injury, Me, ProfilePatch, UserSummary } from '@/api/types'
import {
  apiGetMe,
  apiUpdateBodyMetrics,
  apiUpdateInjuries,
  apiUpdateProfile,
} from '@/api/me'
import { getStoredUser } from '@/utils/auth'

export const useUserStore = defineStore('user', {
  state: () => ({
    /** 登录接口返回的用户摘要 */
    summary: getStoredUser() as UserSummary | null,
    /** GET /me 的完整档案 */
    me: null as Me | null,
    meLoading: false,
  }),
  getters: {
    /** 展示用昵称 */
    displayName(state): string {
      const me = state.me
      const s = state.summary
      return (
        me?.nickname ||
        me?.displayName ||
        s?.nickname ||
        s?.displayName ||
        '健身者'
      )
    },
  },
  actions: {
    setSummary(user: UserSummary) {
      this.summary = user
    },
    async fetchMe(): Promise<Me> {
      this.meLoading = true
      try {
        this.me = await apiGetMe()
        return this.me
      } finally {
        this.meLoading = false
      }
    },
    async saveProfile(patch: ProfilePatch): Promise<Me> {
      this.me = await apiUpdateProfile(patch)
      return this.me
    },
    async saveInjuries(injuries: Injury[]): Promise<Me> {
      this.me = await apiUpdateInjuries(injuries)
      return this.me
    },
    async saveBodyMetrics(metrics: BodyMetrics): Promise<Me> {
      this.me = await apiUpdateBodyMetrics(metrics)
      return this.me
    },
    reset() {
      this.me = null
      this.summary = null
    },
  },
})
