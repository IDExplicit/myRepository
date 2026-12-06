<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { apiRecognizeEquipment } from '@/api/equipment'
import type { EquipmentRecognizeResult, EquipmentSource } from '@/api/types'
import { useTheme } from '@/theme/useTheme'
import { guardLogin } from '@/utils/auth'
import { ApiError } from '@/utils/request'
import { errorText, safetyFlagLabel, toast } from '@/utils/format'
import { choosePhoto, compressForUpload, MAX_LONG_EDGE } from '@/utils/image'
import type { ChosenPhoto, PhotoSource } from '@/utils/image'

/* ================= 页面状态 ================= */

const { themeClass } = useTheme()

/** 后端对 hint 的长度上限（AI 服务的 EquipmentRequest.user_hint 是 200） */
const MAX_HINT = 200

const photo = ref<ChosenPhoto | null>(null)
const hint = ref('')
const recognizing = ref(false)
const result = ref<EquipmentRecognizeResult | null>(null)
/** 识别失败的文案；成功或换照片后清空 */
const failText = ref('')
/** 变式说明默认折叠 */
const showVariations = ref(false)

onShow(() => {
  guardLogin()
})

/* ---------------- 由结果算出来的展示数据 ---------------- */

const isUnknown = computed(() => result.value?.source === 'unknown')
const guide = computed(() => result.value?.guide ?? null)
const personal = computed(() => result.value?.personalization ?? null)
/** suitable 为 false 或 cautions 非空：要醒目展示 */
const personalWarn = computed(() => !!personal.value && (!personal.value.suitable || personal.value.cautions.length > 0))

const displayName = computed(() => result.value?.canonicalName || result.value?.identification?.name || '')
const displayCategory = computed(() => result.value?.category || result.value?.identification?.category || '')
const description = computed(() => result.value?.identification?.description || '')
const visibleParts = computed(() => result.value?.identification?.visibleParts ?? [])
const otherCandidates = computed(() => result.value?.identification?.candidates ?? [])

const confidencePct = computed(() => {
  const c = result.value?.identification?.confidence
  return typeof c === 'number' ? Math.round(c * 100) : null
})

/** 把握不到 80% 就用醒目颜色，提醒用户核对一下是不是这台 */
const confidenceCls = computed(() => {
  const p = confidencePct.value
  const level = p === null ? '' : p >= 80 ? '' : p >= 50 ? 'is-mid' : 'is-low'
  return { bar: level, num: level }
})

function sourceBadgeOf(source: EquipmentSource): { text: string; cls: string; icon: string } {
  if (source === 'knowledge_base') return { text: '知识库核对过', cls: 'badge-ok', icon: 'check' }
  if (source === 'unknown') return { text: '没认出', cls: '', icon: '' }
  return { text: '仅模型识别', cls: 'badge-warn', icon: 'alert' }
}
const sourceBadge = computed(() => sourceBadgeOf(result.value?.source ?? 'model_only'))

const VARIATION_LABELS: Record<string, string> = { easier: '更容易', harder: '更难' }
const variationItems = computed(() => {
  const variations = guide.value?.variations
  if (!variations) return []
  return Object.keys(variations).map((key) => ({
    key,
    label: VARIATION_LABELS[key] || key,
    text: variations[key],
  }))
})

const canRecognize = computed(() => !!photo.value && !recognizing.value)

/** 「高位下拉（8%）」；模型没给把握就只有名字 */
function candidateLabel(c: { name: string; confidence: number | null }): string {
  return c.confidence === null ? c.name : `${c.name}（${Math.round(c.confidence * 100)}%）`
}

const safetyText = computed(() => (result.value?.safetyFlags || []).map(safetyFlagLabel).join('；'))

/* ================= 动作 ================= */

/** 拍照或从相册选一张。换了照片，上一次的结果就不算数了 */
async function pick(source: PhotoSource) {
  if (recognizing.value) return
  try {
    const chosen = await choosePhoto(source)
    if (!chosen) return // 用户取消了
    photo.value = chosen
    result.value = null
    failText.value = ''
    showVariations.value = false
    uni.pageScrollTo({ scrollTop: 0, duration: 0 })
  } catch (err) {
    toast(errorText(err, '选择照片失败'))
  }
}

async function onRecognize() {
  const p = photo.value
  if (!p || recognizing.value) return
  recognizing.value = true
  failText.value = ''
  try {
    // 先压缩再上传：长边不超过 MAX_LONG_EDGE 像素
    const compressed = await compressForUpload(p)
    result.value = await apiRecognizeEquipment(compressed, hint.value)
    showVariations.value = false
  } catch (err) {
    result.value = null
    // 登录失效由登录层跳登录页，这里不用再提示
    if (!(err instanceof ApiError && err.code === 'unauthorized')) {
      failText.value = errorText(err, '识别失败，请稍后重试')
    }
  } finally {
    recognizing.value = false
  }
}

function previewPhoto() {
  if (photo.value) uni.previewImage({ urls: [photo.value.path] })
}
</script>

<template>
  <view :class="themeClass">
    <view class="page">
      <!-- 就医提醒：实底红、吸顶，和确认卡片一致 -->
      <view v-if="result && result.advisories.length" class="notice notice-alert">
        <view class="ic ic-alert notice-icon" />
        <view class="notice-body">
          <view class="notice-title">需要重视 · 就医提醒</view>
          <text v-for="(a, i) in result.advisories" :key="i" class="notice-item">{{ a }}</text>
        </view>
      </view>

      <!-- 还没有结果：选照片、填提示 -->
      <template v-if="!result">
        <view class="capture-frame">
          <image v-if="photo" class="capture-photo" :src="photo.path" mode="aspectFill" @tap="previewPhoto" />
          <view v-else class="capture-empty">
            <view class="icon-tint icon-tint-lg tint-solid"><view class="ic ic-camera ic-lg" /></view>
            <text>对准整台器械</text>
          </view>
          <view class="corner corner-tl" />
          <view class="corner corner-tr" />
          <view class="corner corner-bl" />
          <view class="corner corner-br" />
          <view v-if="!photo" class="scanline" />
        </view>

        <view class="capture-actions">
          <button class="btn btn-primary btn-lg" :disabled="recognizing" @tap="pick('camera')">
            <view class="ic ic-camera" />
            <text>{{ photo ? '再拍一张' : '拍照' }}</text>
          </button>
          <button class="btn btn-outline btn-lg" :disabled="recognizing" @tap="pick('album')">
            <view class="ic ic-image" />
            <text>{{ photo ? '相册换一张' : '从相册选' }}</text>
          </button>
        </view>
        <view v-if="!photo" class="inline-hint">
          <view class="ic ic-info ic-sm" />
          <text>拍整台器械、光线充足、避开反光，认得更准</text>
        </view>

        <view class="equip-form">
          <view class="field">
            <input
              class="input"
              v-model="hint"
              :maxlength="MAX_HINT"
              placeholder="一句话提示（选填），如：坐姿划船的那个机器"
              placeholder-class="ph"
            />
          </view>

          <view v-if="failText" class="notice notice-danger equip-fail">
            <view class="ic ic-alert notice-icon" />
            <view class="notice-body">
              <view class="notice-title">识别失败</view>
              <text class="notice-item">{{ failText }}</text>
              <view class="link" @tap="onRecognize">点此重试</view>
            </view>
          </view>

          <button class="btn btn-primary btn-lg btn-block" :disabled="!canRecognize" @tap="onRecognize">
            <view class="ic ic-sparkles ic-sm" />
            <text>{{ recognizing ? '识别中…' : '开始识别' }}</text>
          </button>
          <view class="page-note equip-note">上传前会压缩到长边 {{ MAX_LONG_EDGE }} 像素以内</view>
        </view>
      </template>

      <template v-else>
        <!-- 没认出：换个角度再拍 -->
        <view v-if="isUnknown" class="card">
          <view class="result-head">
            <view class="result-thumb" @tap="previewPhoto">
              <image v-if="photo" class="capture-photo" :src="photo.path" mode="aspectFill" />
            </view>
            <view class="result-main">
              <view class="result-name">没认出这件器械</view>
              <view class="result-badges">
                <text class="badge" :class="sourceBadge.cls">{{ sourceBadge.text }}</text>
              </view>
            </view>
          </view>

          <!-- warnings 里带着没认出的原因（画面里是什么、为什么认不出） -->
          <view v-for="(w, i) in result.warnings" :key="i" class="result-desc">{{ w }}</view>
          <view v-if="!result.warnings.length" class="result-desc">
            可能是画面太模糊、被遮挡，或者拍到的不是健身器械。
          </view>

          <view class="capture-actions">
            <button class="btn btn-primary" :disabled="recognizing" @tap="pick('camera')">
              <view class="ic ic-camera" />
              <text>再拍一张</text>
            </button>
            <button class="btn btn-outline" :disabled="recognizing" @tap="pick('album')">
              <view class="ic ic-image" />
              <text>从相册选</text>
            </button>
          </view>

          <view class="divider" />
          <view class="field">
            <text class="field-label">知道它叫什么？写下来，用这张再试一次</text>
            <input
              class="input"
              v-model="hint"
              :maxlength="MAX_HINT"
              placeholder="如：史密斯机"
              placeholder-class="ph"
            />
          </view>
          <button class="btn btn-outline btn-block" :disabled="!canRecognize" @tap="onRecognize">
            {{ recognizing ? '识别中…' : '用这张再试一次' }}
          </button>
        </view>

        <!-- 认出了 -->
        <template v-else>
          <!-- 是什么 -->
          <view class="card">
            <view class="result-head">
              <view class="result-thumb" @tap="previewPhoto">
                <image v-if="photo" class="capture-photo" :src="photo.path" mode="aspectFill" />
                <view v-else class="ic ic-camera ic-lg" />
              </view>
              <view class="result-main">
                <view class="result-name">{{ displayName }}</view>
                <view class="result-badges">
                  <!-- 外层用 view：小程序的 text 里只允许嵌套 text，放图标不保证能渲染 -->
                  <view class="badge" :class="sourceBadge.cls">
                    <view v-if="sourceBadge.icon" class="ic ic-sm" :class="'ic-' + sourceBadge.icon" />
                    <text>{{ sourceBadge.text }}</text>
                  </view>
                  <text v-if="displayCategory" class="badge">{{ displayCategory }}</text>
                </view>
                <view v-if="confidencePct !== null" class="confidence">
                  <view class="confidence-track">
                    <view class="confidence-fill" :class="confidenceCls.bar" :style="{ width: confidencePct + '%' }" />
                  </view>
                  <text class="confidence-num num" :class="confidenceCls.num">把握 {{ confidencePct }}%</text>
                </view>
                <view v-if="result.targetMuscles.length" class="tags session-tags">
                  <text v-for="m in result.targetMuscles" :key="m" class="tag">{{ m }}</text>
                </view>
              </view>
            </view>

            <view v-if="description" class="result-desc">{{ description }}</view>
            <view v-if="visibleParts.length" class="result-line">画面里看到：{{ visibleParts.join('、') }}</view>
            <view v-if="otherCandidates.length" class="result-line">
              也可能是：<text v-for="(c, i) in otherCandidates" :key="i" class="result-candidate">{{ candidateLabel(c) }}</text>
            </view>
          </view>

          <!-- 提醒：安全标记、识别提示 -->
          <view v-if="result.safetyFlags.length" class="notice notice-danger">
            <view class="ic ic-shield notice-icon" />
            <view class="notice-body">
              <view class="notice-title">安全提示</view>
              <text class="notice-item">{{ safetyText }}</text>
            </view>
          </view>
          <view v-if="result.warnings.length" class="notice notice-info">
            <view class="ic ic-info notice-icon" />
            <view class="notice-body">
              <view class="notice-title">识别提示</view>
              <text v-for="(w, i) in result.warnings" :key="i" class="notice-item">{{ w }}</text>
            </view>
          </view>

          <!-- 个性化提示：不适合或有要留意的情形时整块标红 -->
          <view v-if="personal" class="card personal" :class="{ 'is-warn': personalWarn }">
            <view class="card-head">
              <text class="card-title">{{ personalWarn ? '给你的提醒' : '结合你的档案' }}</text>
            </view>
            <view v-if="!personal.suitable" class="personal-stop">以你目前的伤病情况，不建议使用这件器械</view>
            <view v-for="(c, i) in personal.cautions" :key="i" class="caution">
              <view class="ic ic-alert ic-sm" />
              <text>立刻停止并注意：{{ c }}</text>
            </view>
            <view v-if="personal.modifications.length" class="guide-sec">
              <view class="guide-title"><view class="ic ic-check ic-sm" /><text>怎么调整</text></view>
              <view v-for="(m, i) in personal.modifications" :key="i" class="li li-dot">
                <text class="li-text">{{ m }}</text>
              </view>
            </view>
            <view v-if="personal.personalNotes.length" class="guide-sec">
              <view class="guide-title"><view class="ic ic-user ic-sm" /><text>和你有关</text></view>
              <view v-for="(n, i) in personal.personalNotes" :key="i" class="li li-dot">
                <text class="li-text">{{ n }}</text>
              </view>
            </view>
          </view>

          <!-- 使用资料：model_only 时没有 -->
          <view v-if="guide" class="card">
            <view class="card-head"><text class="card-title">使用资料</text></view>

            <view v-if="guide.setup.length" class="guide-sec">
              <view class="guide-title"><view class="ic ic-check ic-sm" /><text>准备</text></view>
              <view v-for="(s, i) in guide.setup" :key="i" class="li li-dot"><text class="li-text">{{ s }}</text></view>
            </view>

            <view v-if="guide.steps.length" class="guide-sec">
              <view class="guide-title"><view class="ic ic-list ic-sm" /><text>步骤</text></view>
              <view v-for="(s, i) in guide.steps" :key="i" class="li">
                <text class="li-num">{{ i + 1 }}</text>
                <text class="li-text">{{ s }}</text>
              </view>
            </view>

            <view v-if="guide.breathing" class="guide-callout">
              <view class="ic ic-wind" />
              <view class="guide-callout-text"><text class="guide-callout-name">呼吸</text>{{ guide.breathing }}</view>
            </view>

            <view v-if="guide.commonErrors.length" class="guide-sec">
              <view class="guide-title"><view class="ic ic-alert ic-sm" /><text>常见错误</text></view>
              <view v-for="(e, i) in guide.commonErrors" :key="i" class="err">
                <view class="err-line">
                  <view class="ic ic-x ic-sm mark-bad" />
                  <text class="text-bad">{{ e.error }}</text>
                </view>
                <view class="err-line">
                  <view class="ic ic-check ic-sm mark-good" />
                  <text class="li-text">{{ e.fix }}</text>
                </view>
                <view v-if="e.shortTermRisk || e.longTermRisk" class="err-risk">
                  <text v-if="e.shortTermRisk" class="err-risk-item">短期风险：{{ e.shortTermRisk }}</text>
                  <text v-if="e.longTermRisk" class="err-risk-item">长期风险：{{ e.longTermRisk }}</text>
                </view>
              </view>
            </view>

            <view v-if="guide.alternatives.length" class="guide-sec">
              <view class="guide-title"><view class="ic ic-repeat ic-sm" /><text>替代器械</text></view>
              <view v-for="(a, i) in guide.alternatives" :key="i" class="alt">
                <text class="alt-name">{{ a.name }}</text>
                <text class="li-text">{{ a.reason }}</text>
              </view>
            </view>

            <!-- 变式说明默认折叠，点一下展开 -->
            <view v-if="variationItems.length" class="guide-sec">
              <view class="guide-title" @tap="showVariations = !showVariations">
                <view class="ic ic-trending ic-sm" />
                <text>变式说明</text>
                <view class="spacer" />
                <view class="ic ic-sm" :class="showVariations ? 'ic-chevron-down' : 'ic-chevron-right'" />
              </view>
              <template v-if="showVariations">
                <view v-for="v in variationItems" :key="v.key" class="variation">
                  <text class="variation-label">{{ v.label }}</text>
                  <text class="li-text">{{ v.text }}</text>
                </view>
              </template>
            </view>
          </view>

          <view class="capture-actions">
            <button class="btn btn-primary" :disabled="recognizing" @tap="pick('camera')">
              <view class="ic ic-camera" />
              <text>再拍一张</text>
            </button>
            <button class="btn btn-outline" :disabled="recognizing" @tap="pick('album')">
              <view class="ic ic-image" />
              <text>从相册选</text>
            </button>
          </view>
        </template>
      </template>
    </view>

    <!-- 等视觉模型的几秒 -->
    <ProcessingOverlay v-if="recognizing" title="AI 正在识别器械" text="看结构特征，再和器械库核对" icon="camera" />
  </view>
</template>
