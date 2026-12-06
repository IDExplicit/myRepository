<script setup lang="ts">
import { reactive, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { useUserStore } from '@/stores/user'
import type { ExperienceLevel, Goal, Injury, Me, ProfilePatch, Sex } from '@/api/types'
import { useTheme } from '@/theme/useTheme'
import type { ThemeId } from '@/theme/themes'
import { guardLogin, logout } from '@/utils/auth'
import { ApiError } from '@/utils/request'
import { formatDateDisplay, todayStr } from '@/utils/date'
import {
  GOAL_OPTIONS,
  INJURY_STATUS_OPTIONS,
  LEVEL_OPTIONS,
  SEX_OPTIONS,
  avatarText,
  linesToArray,
  toast,
  toastError,
  toNum,
} from '@/utils/format'

const { themeClass, themeId, themes, setTheme } = useTheme()
const userStore = useUserStore()

const loading = ref(false)
const inited = ref(false)
const today = todayStr()

/* ---------------- 基础信息 ---------------- */

const basic = reactive({
  nickname: '',
  sex: null as Sex | null,
  birthDate: '',
  goal: '' as Goal | '',
  experienceLevel: '' as ExperienceLevel | '',
  trainingDaysPerWeek: '',
  sessionLengthMin: '',
  equipmentText: '',
  preferencesText: '',
})

const GOAL_CHOICES: Array<Goal | '未填写'> = ['未填写', ...GOAL_OPTIONS]
const LEVEL_CHOICES: Array<ExperienceLevel | '未填写'> = ['未填写', ...LEVEL_OPTIONS]

function fillBasic(me: Me) {
  basic.nickname = me.nickname || ''
  basic.sex = me.sex
  basic.birthDate = me.birthDate || ''
  basic.goal = me.goal || ''
  basic.experienceLevel = me.experienceLevel || ''
  basic.trainingDaysPerWeek = me.trainingDaysPerWeek == null ? '' : String(me.trainingDaysPerWeek)
  basic.sessionLengthMin = me.sessionLengthMin == null ? '' : String(me.sessionLengthMin)
  basic.equipmentText = (me.availableEquipment || []).join('\n')
  basic.preferencesText = (me.preferences || []).join('\n')
}

function pickGoal(label: Goal | '未填写') {
  basic.goal = label === '未填写' ? '' : label
}
function pickLevel(label: ExperienceLevel | '未填写') {
  basic.experienceLevel = label === '未填写' ? '' : label
}
function onBirthDateChange(event: { detail: { value: string } }) {
  basic.birthDate = event.detail.value
}

const savingBasic = ref(false)

async function saveBasic() {
  if (savingBasic.value) return
  const days = toNum(basic.trainingDaysPerWeek)
  // 取值范围和后端 UserService.updateProfile 一致，别等后端打回来
  if (days !== null && (!Number.isInteger(days) || days < 1 || days > 7)) {
    toast('每周训练次数需是 1–7 的整数')
    return
  }
  const len = toNum(basic.sessionLengthMin)
  if (len !== null && (!Number.isInteger(len) || len < 15 || len > 600)) {
    toast('单次时长需是 15–600 的整数（分钟）')
    return
  }
  savingBasic.value = true
  try {
    const patch: ProfilePatch = {
      nickname: basic.nickname.trim() || null,
      sex: basic.sex,
      birthDate: basic.birthDate || null,
      goal: basic.goal || null,
      experienceLevel: basic.experienceLevel || null,
      trainingDaysPerWeek: days,
      sessionLengthMin: len,
      availableEquipment: linesToArray(basic.equipmentText),
      preferences: linesToArray(basic.preferencesText),
    }
    const me = await userStore.saveProfile(patch)
    fillBasic(me)
    toast('基础信息已保存')
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) toastError(err, '保存失败')
  } finally {
    savingBasic.value = false
  }
}

/* ---------------- 伤病 ---------------- */

/** 编辑态：医嘱在输入框里是字符串，入库时空串转回 null */
type EditInjury = Omit<Injury, 'medicalAdvice'> & { key: number; medicalAdvice: string }

const injuries = ref<EditInjury[]>([])

/** 后端里现有的伤病条数。全部删光后也要留得住保存按钮，否则最后一条删不掉 */
const savedInjuryCount = ref(0)

let keySeq = 1

function fillInjuries(me: Me) {
  injuries.value = (me.injuries || []).map((i) => ({
    ...i,
    key: keySeq++,
    medicalAdvice: i.medicalAdvice || '',
  }))
  savedInjuryCount.value = injuries.value.length
}

function addInjury() {
  injuries.value.push({ key: keySeq++, area: '', description: '', status: 'active', medicalAdvice: '' })
}

function removeInjury(idx: number) {
  injuries.value.splice(idx, 1)
}

const savingInjuries = ref(false)

async function saveInjuries() {
  if (savingInjuries.value) return
  const list: Injury[] = []
  for (const i of injuries.value) {
    const area = i.area.trim()
    const desc = i.description.trim()
    if (!area && !desc) continue // 整行都没填的忽略
    // 部位和说明后端都要求必填（UserService.replaceInjuries），别等后端打回来
    if (!area) {
      toast('伤病要填写部位')
      return
    }
    if (!desc) {
      toast('伤病要填写说明')
      return
    }
    list.push({ area, description: desc, status: i.status, medicalAdvice: i.medicalAdvice.trim() || null })
  }
  savingInjuries.value = true
  try {
    const me = await userStore.saveInjuries(list)
    fillInjuries(me)
    toast('伤病信息已保存')
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) toastError(err, '保存失败')
  } finally {
    savingInjuries.value = false
  }
}

/* ---------------- 身体指标 ---------------- */

const metrics = reactive({
  heightCm: '',
  weightKg: '',
  bodyFatPct: '',
  /** 这次要记到哪一天；空串表示今天。不沿用最近一次记录的日期，否则今天的测量会被记到旧的日期上 */
  measuredOn: '',
})

/** 档案里显示的那一次测量的日期：后端只返回测量日期最新的一条，卡片标题旁边展示用 */
const latestMeasuredOn = ref('')

function fillMetrics(me: Me) {
  const bm = me.bodyMetrics
  metrics.heightCm = bm?.heightCm == null ? '' : String(bm.heightCm)
  metrics.weightKg = bm?.weightKg == null ? '' : String(bm.weightKg)
  metrics.bodyFatPct = bm?.bodyFatPct == null ? '' : String(bm.bodyFatPct)
  latestMeasuredOn.value = bm?.measuredOn || ''
  metrics.measuredOn = ''
}

function onMeasuredOnChange(event: { detail: { value: string } }) {
  metrics.measuredOn = event.detail.value
}

const savingMetrics = ref(false)

/** 身高 / 体重 / 体脂率的上限，与后端 UserService.addBodyMetric 一致（都要求大于 0） */
const METRIC_LIMITS = { heightCm: 300, weightKg: 500, bodyFatPct: 100 }

async function saveMetrics() {
  if (savingMetrics.value) return
  const height = toNum(metrics.heightCm)
  const weight = toNum(metrics.weightKg)
  const fat = toNum(metrics.bodyFatPct)
  if (height === null && weight === null && fat === null) {
    toast('至少填一项指标')
    return
  }
  const outOfRange = (v: number | null, max: number) => v !== null && (v <= 0 || v > max)
  if (
    outOfRange(height, METRIC_LIMITS.heightCm) ||
    outOfRange(weight, METRIC_LIMITS.weightKg) ||
    outOfRange(fat, METRIC_LIMITS.bodyFatPct)
  ) {
    toast(`指标需大于 0，且身高 ≤ ${METRIC_LIMITS.heightCm}、体重 ≤ ${METRIC_LIMITS.weightKg}、体脂率 ≤ ${METRIC_LIMITS.bodyFatPct}`)
    return
  }
  savingMetrics.value = true
  const measuredOn = metrics.measuredOn || today
  try {
    const me = await userStore.saveBodyMetrics({
      heightCm: height,
      weightKg: weight,
      bodyFatPct: fat,
      measuredOn,
    })
    metrics.measuredOn = ''
    if (me.bodyMetrics?.measuredOn === measuredOn) {
      fillMetrics(me)
      toast('身体指标已记录')
    } else {
      // 补录了一条更早的：已经存进去了，但档案只显示测量日期最新的那一次。表单里保留刚填的值，不跳回旧值
      latestMeasuredOn.value = me.bodyMetrics?.measuredOn || ''
      toast('已记录；档案里显示的仍是最近一次测量')
    }
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) toastError(err, '保存失败')
  } finally {
    savingMetrics.value = false
  }
}

/* ---------------- 外观（视觉风格） ---------------- */

function onPickTheme(id: ThemeId) {
  if (id === themeId.value) return
  const theme = themes.find((t) => t.id === id)
  setTheme(id)
  toast(`已切换到「${theme?.name || id}」`)
}

/* ---------------- 加载 / 退出 ---------------- */

onShow(() => {
  if (!guardLogin()) return
  // 只在第一次进来时拉档案：之后页面上是用户正在编辑的表单，不能被重新拉下来的数据盖掉
  if (!inited.value) loadProfile()
})

async function loadProfile() {
  loading.value = !userStore.me
  try {
    if (!userStore.me) await userStore.fetchMe()
    const me = userStore.me
    if (me) {
      fillBasic(me)
      fillInjuries(me)
      fillMetrics(me)
      inited.value = true
    }
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) toastError(err, '档案加载失败')
  } finally {
    loading.value = false
  }
}

const loggingOut = ref(false)

function onLogout() {
  if (loggingOut.value) return
  uni.showModal({
    title: '退出登录？',
    content: '本地登录信息会被清除',
    confirmColor: '#dc2626',
    success: async (res) => {
      if (!res.confirm) return
      loggingOut.value = true
      await logout()
      userStore.reset()
      loggingOut.value = false
      uni.reLaunch({ url: '/pages/login/login' })
    },
  })
}
</script>

<template>
  <view :class="themeClass">
    <view class="page">
      <view v-if="loading" class="card list-card">
        <view class="loading"><view class="spinner" />加载中…</view>
      </view>

      <!-- 档案没拉下来时不能显示表单：空表单一保存，会把服务器上的档案整个清空 -->
      <view v-else-if="!inited" class="card list-card">
        <EmptyState icon="alert" title="档案加载失败" text="网络好像不太顺">
          <view class="link" @tap="loadProfile">点此重试</view>
        </EmptyState>
      </view>

      <template v-else>
        <view class="card profile-head">
          <view class="avatar avatar-lg">{{ avatarText(userStore.displayName) }}</view>
          <view class="profile-main">
            <view class="profile-name">{{ userStore.displayName }}</view>
            <view class="tags">
              <text v-if="basic.goal" class="tag">{{ basic.goal }}</text>
              <text v-if="basic.experienceLevel" class="tag tag-muted">{{ basic.experienceLevel }}</text>
              <text v-if="basic.trainingDaysPerWeek" class="tag tag-muted">每周 {{ basic.trainingDaysPerWeek }} 次</text>
            </view>
          </view>
        </view>

        <!-- 基础信息 -->
        <view class="card">
          <view class="card-head"><text class="card-title">基础信息</text></view>

          <view class="cell">
            <text class="cell-label">昵称</text>
            <input
              class="input-plain"
              v-model="basic.nickname"
              placeholder="怎么称呼你"
              placeholder-class="ph"
              :maxlength="30"
            />
          </view>

          <view class="field form-gap">
            <text class="field-label">性别</text>
            <view class="chips">
              <view
                v-for="opt in SEX_OPTIONS"
                :key="String(opt.value)"
                class="chip"
                :class="{ 'is-active': basic.sex === opt.value }"
                @tap="basic.sex = opt.value"
              >
                {{ opt.label }}
              </view>
            </view>
          </view>

          <view class="cell">
            <text class="cell-label">出生日期</text>
            <picker mode="date" :value="basic.birthDate || '1995-01-01'" :end="today" @change="onBirthDateChange">
              <view class="cell-value" :class="{ 'is-empty': !basic.birthDate }">
                <text>{{ basic.birthDate || '选择日期' }}</text>
                <view class="ic ic-chevron-right ic-sm cell-arrow" />
              </view>
            </picker>
          </view>

          <view class="field form-gap">
            <text class="field-label">训练目标</text>
            <view class="chips">
              <view
                v-for="g in GOAL_CHOICES"
                :key="g"
                class="chip"
                :class="{ 'is-active': basic.goal === (g === '未填写' ? '' : g) }"
                @tap="pickGoal(g)"
              >
                {{ g }}
              </view>
            </view>
          </view>

          <view class="field">
            <text class="field-label">经验水平</text>
            <view class="chips">
              <view
                v-for="l in LEVEL_CHOICES"
                :key="l"
                class="chip"
                :class="{ 'is-active': basic.experienceLevel === (l === '未填写' ? '' : l) }"
                @tap="pickLevel(l)"
              >
                {{ l }}
              </view>
            </view>
          </view>

          <view class="field-row">
            <view class="field">
              <text class="field-label">每周训练 · 次</text>
              <input
                class="input input-num"
                type="number"
                v-model="basic.trainingDaysPerWeek"
                placeholder="如 4"
                placeholder-class="ph"
              />
            </view>
            <view class="field">
              <text class="field-label">单次时长 · 分钟</text>
              <input
                class="input input-num"
                type="number"
                v-model="basic.sessionLengthMin"
                placeholder="如 75"
                placeholder-class="ph"
              />
            </view>
          </view>

          <view class="field">
            <text class="field-label">可用器械<text class="field-hint-inline">每行一项</text></text>
            <textarea
              class="textarea"
              v-model="basic.equipmentText"
              placeholder="如：商业健身房：杠铃、哑铃、固定器械"
              placeholder-class="ph"
            />
          </view>

          <view class="field">
            <text class="field-label">偏好<text class="field-hint-inline">每行一项</text></text>
            <textarea
              class="textarea"
              v-model="basic.preferencesText"
              placeholder="如：不想在练腿日做有氧"
              placeholder-class="ph"
            />
          </view>

          <button class="btn btn-soft btn-block section-save" :disabled="savingBasic" @tap="saveBasic">
            {{ savingBasic ? '保存中…' : '保存基础信息' }}
          </button>
        </view>

        <!-- 伤病 -->
        <view class="card">
          <view class="card-head">
            <text class="card-title">伤病情况</text>
            <button class="btn btn-ghost btn-xs" @tap="addInjury">
              <view class="ic ic-plus ic-sm" />
              <text>添加</text>
            </button>
          </view>

          <view v-for="(inj, idx) in injuries" :key="inj.key" class="injury">
            <view class="injury-head">
              <view class="ic ic-shield ic-sm" />
              <input
                class="injury-area"
                v-model="inj.area"
                placeholder="部位，如：右肩"
                placeholder-class="ph"
                :maxlength="30"
              />
              <view class="set-del" @tap="removeInjury(idx)"><view class="ic ic-x ic-sm" /></view>
            </view>
            <input
              class="input input-line injury-desc"
              v-model="inj.description"
              placeholder="说明，如：肩峰撞击"
              placeholder-class="ph"
              :maxlength="100"
            />
            <view class="chips injury-status">
              <view
                v-for="st in INJURY_STATUS_OPTIONS"
                :key="st.value"
                class="chip chip-sm"
                :class="{ 'is-active': inj.status === st.value }"
                @tap="inj.status = st.value"
              >
                {{ st.label }}
              </view>
            </view>
            <input
              class="input input-line injury-advice"
              v-model="inj.medicalAdvice"
              placeholder="医嘱 / 注意，如：避免大幅外展（选填）"
              placeholder-class="ph"
              :maxlength="100"
            />
          </view>

          <view v-if="!injuries.length" class="page-note">没有记录伤病，训练建议会更通用</view>

          <button
            v-if="injuries.length || savedInjuryCount"
            class="btn btn-soft btn-block section-save"
            :disabled="savingInjuries"
            @tap="saveInjuries"
          >
            {{ savingInjuries ? '保存中…' : '保存伤病信息' }}
          </button>
        </view>

        <!-- 身体指标 -->
        <view class="card">
          <view class="card-head">
            <text class="card-title">身体指标</text>
            <text v-if="latestMeasuredOn" class="card-sub">{{ formatDateDisplay(latestMeasuredOn) }}记录</text>
          </view>

          <view class="metric-grid">
            <view class="metric">
              <text class="metric-label">身高 cm</text>
              <input class="metric-input" type="digit" v-model="metrics.heightCm" placeholder="—" placeholder-class="ph" />
            </view>
            <view class="metric">
              <text class="metric-label">体重 kg</text>
              <input class="metric-input" type="digit" v-model="metrics.weightKg" placeholder="—" placeholder-class="ph" />
            </view>
            <view class="metric">
              <text class="metric-label">体脂率 %</text>
              <input class="metric-input" type="digit" v-model="metrics.bodyFatPct" placeholder="—" placeholder-class="ph" />
            </view>
          </view>

          <view class="cell">
            <text class="cell-label">测量日期</text>
            <picker mode="date" :value="metrics.measuredOn || today" :end="today" @change="onMeasuredOnChange">
              <view class="cell-value">
                <text>{{ formatDateDisplay(metrics.measuredOn || today) }}</text>
                <view class="ic ic-chevron-right ic-sm cell-arrow" />
              </view>
            </picker>
          </view>

          <button class="btn btn-outline btn-block section-save" :disabled="savingMetrics" @tap="saveMetrics">
            {{ savingMetrics ? '保存中…' : '记录这一次指标' }}
          </button>
        </view>

        <!-- 外观：三套风格随时切换 -->
        <view class="card">
          <view class="card-head">
            <text class="card-title">外观</text>
            <text class="card-sub">风格随时可以换</text>
          </view>
          <view class="theme-opts">
            <view
              v-for="t in themes"
              :key="t.id"
              class="theme-opt"
              :class="{ 'is-active': themeId === t.id }"
              @tap="onPickTheme(t.id)"
            >
              <view class="theme-swatch" :class="'sw-' + t.id" />
              <text>{{ t.name }}</text>
            </view>
          </view>
        </view>

        <button class="btn btn-quiet-danger btn-block profile-logout" :disabled="loggingOut" @tap="onLogout">
          退出登录
        </button>
      </template>
    </view>
  </view>
</template>
