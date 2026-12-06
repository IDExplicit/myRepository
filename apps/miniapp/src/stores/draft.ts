/**
 * 确认卡片草稿：识别结果在「输入页 → 确认页」之间通过内存传递（避免大 JSON 放 URL）。
 */
import { defineStore } from 'pinia'
import type { ExtractResult } from '@/api/types'

export const useDraftStore = defineStore('draft', {
  state: () => ({
    extract: null as ExtractResult | null,
  }),
  actions: {
    setExtract(result: ExtractResult) {
      this.extract = result
    },
    clear() {
      this.extract = null
    },
  },
})
