<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { useDraftStore } from '@/stores/draft'
import { useTheme } from '@/theme/useTheme'
import { apiCreateSession } from '@/api/training'
import { guardLogin } from '@/utils/auth'
import { ApiError } from '@/utils/request'
import { formatDateDisplay, todayStr } from '@/utils/date'
import { safetyFlagLabel, toast, toastError } from '@/utils/format'
import {
  appendSet,
  chooseCandidate,
  createEditExercise,
  createEditRecord,
  createSoreness,
  dismissCandidates,
  isChosen,
  isRenamed,
  matchBadge,
  matchLineText,
  needsChoice,
  SET_TYPE_OPTIONS,
  SET_TYPE_ORDER,
  setFields,
  setShows,
  setTypeIndex,
  setTypeLabel,
  showCandidates,
  shownCaution,
  shownMuscles,
  toNum,
  toTrainingRecord,
  validateRecord,
} from '@/utils/trainingDraft'
import type { EditExercise, EditRecord, EditSet } from '@/utils/trainingDraft'
import type { SetType } from '@/api/types'

/* ================= 页面状态 ================= */

const { themeClass } = useTheme()
const draftStore = useDraftStore()

const edit = ref<EditRecord | null>(null)
const saving = ref(false)
const today = todayStr()
const setTypeOptions = SET_TYPE_OPTIONS

/** 组类型标签的配色：正式组不带底色，由模板单独处理 */
const SET_TYPE_TAG: Record<SetType, string> = {
  normal: '',
  warmup: 'tag-muted',
  bodyweight: 'tag-info',
  dropset: 'tag-warn',
  failure: 'tag-warn',
  timed: 'tag-info',
  distance: 'tag-info',
}

/** 抽取时给出的提醒。进页面时存一份：保存后草稿会被清空，跳走之前页面上还要显示它们 */
const notices = ref({
  advisories: [] as string[],
  safetyFlags: [] as string[],
  unresolved: [] as string[],
  warnings: [] as string[],
})

onShow(() => {
  if (!guardLogin()) return
  if (edit.value) return
  const src = draftStore.extract
  if (!src) {
    toast('没有待确认的识别结果')
    setTimeout(() => uni.navigateBack(), 500)
    return
  }
  notices.value = {
    advisories: src.advisories,
    safetyFlags: src.safetyFlags,
    unresolved: src.unresolved,
    warnings: src.warnings,
  }
  edit.value = createEditRecord(src)
})

/* ================= 表单事件 ================= */

/**
 * 取 uni input / picker 事件里的 value。
 * 参数写成 unknown：模板类型检查把 <input> 的 $event 当成 DOM 的 InputEvent（detail 是 number），
 * 而 uni 在 H5 和小程序上运行时给的都是自己的事件对象 { detail: { value } }。
 */
function eventValue(event: unknown): string {
  const detail = (event as { detail?: { value?: unknown } } | null | undefined)?.detail
  const value = detail?.value
  return value === undefined || value === null ? '' : String(value)
}

/**
 * 通用输入绑定：把事件里的 detail.value 写回对象字段。
 * 必须是带 $event 参数的普通函数：`@input="fn(obj, 'key')"` 这种「返回一个处理函数」的写法，
 * 在 H5 和小程序上编译出来都是 `$event => fn(obj, 'key')`，返回的函数不会被调用，事件就丢了。
 */
function setField<T extends object, K extends keyof T>(obj: T, key: K, event: unknown) {
  ;(obj as Record<string, unknown>)[key as string] = eventValue(event)
}

/** 组类型 picker 回传的是选项下标；越界的值不认，保留原类型 */
function onSetTypeChange(s: EditSet, event: unknown) {
  const picked = SET_TYPE_ORDER[Number(eventValue(event))]
  if (picked) s.setType = picked
}

/* ---------------- 整体 RPE：量表点选整数，+0.5 加半格；也可以点同一格取消 ---------------- */

const rpeNum = computed(() => toNum(edit.value?.sessionRpe))
const rpeHalf = computed(() => rpeNum.value !== null && !Number.isInteger(rpeNum.value))

function onRpePick(value: number | null) {
  if (edit.value) edit.value.sessionRpe = value === null ? '' : String(value)
}

function toggleRpeHalf() {
  const value = rpeNum.value
  if (value === null || !edit.value) return
  edit.value.sessionRpe = String(Number.isInteger(value) ? value + 0.5 : Math.floor(value))
}

/* ---------------- 身体感受里的量表 ---------------- */

function setEnergy(value: number | null) {
  if (edit.value) edit.value.feedback.energy = value
}

function setSleepQuality(value: number | null) {
  if (edit.value) edit.value.feedback.sleepQuality = value
}

/** 酸痛程度必须有值（后端允许为空，但页面上一直有默认的 2），所以不做「取消」 */
function setSorenessSeverityAt(index: number, value: number | null) {
  const soreness = edit.value?.feedback.soreness[index]
  if (soreness && value !== null) soreness.severity = value
}

/* ---------------- 增删 ---------------- */

function addExercise() {
  if (edit.value) edit.value.exercises.push(createEditExercise())
}

function removeExercise(idx: number) {
  if (edit.value) edit.value.exercises.splice(idx, 1)
}

function removeSet(ex: EditExercise, idx: number) {
  ex.sets.splice(idx, 1)
}

function addSoreness() {
  if (edit.value) edit.value.feedback.soreness.push(createSoreness())
}

function removeSoreness(idx: number) {
  if (edit.value) edit.value.feedback.soreness.splice(idx, 1)
}

/** 安全标记是编码（如 pain_or_injury_mentioned），显示时转成中文，和对话页、器械页一致 */
const safetyText = computed(() => notices.value.safetyFlags.map(safetyFlagLabel).join('；'))

/** 底部栏的汇总：几个动作、几组 */
const totalSets = computed(() => edit.value?.exercises.reduce((n, ex) => n + ex.sets.length, 0) || 0)

/* ================= 保存 ================= */

async function onSave() {
  const e = edit.value
  if (!e || saving.value) return
  const problem = validateRecord(e)
  if (problem) {
    toast(problem)
    return
  }
  saving.value = true
  try {
    await apiCreateSession(toTrainingRecord(e))
    draftStore.clear()
    // 不用成功样式的 toast：那种最多显示 7 个字，这句 8 个字，小程序上会被截断
    toast('已保存到训练记录')
    setTimeout(() => uni.switchTab({ url: '/pages/history/history' }), 600)
  } catch (err) {
    if (!(err instanceof ApiError && err.code === 'unauthorized')) {
      toastError(err, '保存失败，请稍后重试')
    }
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <view v-if="edit" :class="themeClass">
    <view class="page page-bar">
      <!-- 提醒区。就医提醒最要紧：实底红、吸顶，滚到哪里都看得见 -->
      <view v-if="notices.advisories.length" class="notice notice-alert">
        <view class="ic ic-alert notice-icon" />
        <view class="notice-body">
          <view class="notice-title">需要重视 · 就医提醒</view>
          <text v-for="(a, i) in notices.advisories" :key="i" class="notice-item">{{ a }}</text>
        </view>
      </view>
      <view v-if="notices.safetyFlags.length" class="notice notice-danger">
        <view class="ic ic-shield notice-icon" />
        <view class="notice-body">
          <view class="notice-title">安全提示</view>
          <text class="notice-item">{{ safetyText }}</text>
        </view>
      </view>
      <view v-if="notices.unresolved.length" class="notice notice-warn">
        <view class="ic ic-info notice-icon" />
        <view class="notice-body">
          <view class="notice-title">待你确认</view>
          <text v-for="(a, i) in notices.unresolved" :key="i" class="notice-item">{{ a }}</text>
        </view>
      </view>
      <view v-if="notices.warnings.length" class="notice notice-info">
        <view class="ic ic-info notice-icon" />
        <view class="notice-body">
          <view class="notice-title">识别提示</view>
          <text v-for="(a, i) in notices.warnings" :key="i" class="notice-item">{{ a }}</text>
        </view>
      </view>

      <!-- 基本信息 -->
      <view class="card">
        <view class="card-head"><text class="card-title">基本信息</text></view>

        <view class="field">
          <text class="field-label">训练日期</text>
          <picker mode="date" :value="edit.date || today" :end="today" @change="setField(edit, 'date', $event)">
            <view class="picker-value" :class="{ 'is-empty': !edit.date }">
              <view class="ic ic-calendar ic-sm" />
              <text>{{ edit.date ? formatDateDisplay(edit.date) : '请选择日期' }}</text>
              <view class="ic ic-chevron-down ic-sm cell-arrow" />
            </view>
          </picker>
          <text v-if="!edit.date" class="field-hint">日期没识别出来，必须选一个</text>
          <text v-else-if="edit.dateText" class="field-hint">你说的是「{{ edit.dateText }}」</text>
        </view>

        <view class="field-row">
          <view class="field">
            <text class="field-label">训练名称</text>
            <input
              class="input"
              :value="edit.name"
              placeholder="如：练胸"
              placeholder-class="ph"
              :maxlength="60"
              @input="setField(edit, 'name', $event)"
            />
          </view>
          <view class="field">
            <text class="field-label">时长 · 分钟</text>
            <input
              class="input input-num"
              type="number"
              :value="edit.durationMin"
              placeholder="如 70"
              placeholder-class="ph"
              @input="setField(edit, 'durationMin', $event)"
            />
          </view>
        </view>

        <view class="field">
          <view class="field-label-row">
            <text class="field-label">整体 RPE</text>
            <view class="chip chip-sm" :class="{ 'is-active': rpeHalf }" @tap="toggleRpeHalf">+0.5</view>
          </view>
          <Scale
            :model-value="rpeNum"
            count="10"
            small
            rpe
            :labels="['很轻松', '力竭']"
            @update:model-value="onRpePick"
          />
        </view>

        <view class="field-row">
          <view class="field">
            <text class="field-label">地点</text>
            <input
              class="input"
              :value="edit.location"
              placeholder="如：健身房 / 家里"
              placeholder-class="ph"
              :maxlength="30"
              @input="setField(edit, 'location', $event)"
            />
          </view>
          <view v-if="edit.bodyParts.length" class="field">
            <text class="field-label">练到的部位</text>
            <view class="tags bodyparts">
              <text v-for="p in edit.bodyParts" :key="p" class="tag">{{ p }}</text>
            </view>
          </view>
        </view>

        <view class="field">
          <text class="field-label">备注</text>
          <input
            class="input"
            :value="edit.note"
            placeholder="状态、感受等（选填）"
            placeholder-class="ph"
            :maxlength="200"
            @input="setField(edit, 'note', $event)"
          />
        </view>
      </view>

      <!-- 动作 -->
      <view class="section-head">
        <text class="section-title">动作<text class="count-pill">{{ edit.exercises.length }}</text></text>
      </view>

      <view
        v-for="(ex, ei) in edit.exercises"
        :key="ex.key"
        class="card exercise"
        :class="{ 'is-pending': needsChoice(ex) }"
      >
        <view class="exercise-head">
          <text class="exercise-index">{{ ei + 1 }}</text>
          <input
            class="exercise-name-input"
            :value="ex.rawName"
            placeholder="动作名称"
            placeholder-class="ph"
            :maxlength="100"
            @input="setField(ex, 'rawName', $event)"
          />
          <text class="badge" :class="matchBadge(ex).cls">{{ matchBadge(ex).text }}</text>
          <text class="exercise-delete" @tap="removeExercise(ei)">删除</text>
        </view>

        <view class="exercise-match"><text>{{ matchLineText(ex) }}</text></view>

        <!-- 识别不确定的动作：选一个候选、点「都不是」，或者直接改名，三选一 -->
        <view v-if="showCandidates(ex)" class="candidates" :class="{ 'is-done': !needsChoice(ex) }">
          <view class="candidates-label">
            <view class="ic ic-alert ic-sm" />
            <text>{{ needsChoice(ex) ? '识别不确定，选一个标准名称' : '可以改选' }}</text>
          </view>
          <view class="chips">
            <view
              v-for="c in ex.candidates"
              :key="c.id"
              class="chip"
              :class="{ 'is-active': isChosen(ex, c) }"
              @tap="chooseCandidate(ex, c)"
            >
              {{ c.name }}
            </view>
            <view class="chip chip-outline" :class="{ 'is-active': ex.dismissed }" @tap="dismissCandidates(ex)">
              都不是，按原话记录
            </view>
          </view>
        </view>

        <!-- 改过名之后部位、伤病提醒都不会入库，所以也不再显示。选了候选就换成候选带的，选完立刻显示 -->
        <view v-if="shownMuscles(ex).length && !isRenamed(ex)" class="tags exercise-tags">
          <text v-for="m in shownMuscles(ex)" :key="m" class="tag tag-muted">{{ m }}</text>
        </view>
        <view v-if="shownCaution(ex) && !isRenamed(ex)" class="caution">
          <view class="ic ic-shield ic-sm" />
          <text>伤病提醒：{{ shownCaution(ex) }}</text>
        </view>

        <view v-if="ex.sets.length" class="set-list">
          <view v-for="(s, si) in ex.sets" :key="s.key" class="set-row">
            <view class="set-row-head">
              <text class="set-idx">{{ si + 1 }}</text>
              <picker
                mode="selector"
                :range="setTypeOptions"
                :value="setTypeIndex(s.setType)"
                @change="onSetTypeChange(s, $event)"
              >
                <view class="set-type">
                  <text v-if="s.setType !== 'normal'" class="tag" :class="SET_TYPE_TAG[s.setType]">
                    {{ setTypeLabel(s.setType) }}
                  </text>
                  <text v-else class="set-type-plain">正式组</text>
                  <view class="ic ic-chevron-down ic-sm" />
                </view>
              </picker>
              <text v-if="s.unitConverted && setShows(s).weight" class="tag tag-warn set-flag">磅已换算</text>
              <view class="set-del" @tap="removeSet(ex, si)"><view class="ic ic-x ic-sm" /></view>
            </view>
            <view class="set-fields">
              <view v-for="f in setFields(s)" :key="f.key" class="set-field">
                <text class="set-unit">{{ f.unit }}</text>
                <input
                  :type="f.inputType"
                  :value="s[f.key]"
                  :placeholder="f.placeholder"
                  placeholder-class="ph"
                  @input="setField(s, f.key, $event)"
                />
              </view>
            </view>
            <text v-if="s.note" class="set-note">备注：{{ s.note }}</text>
          </view>
        </view>
        <view v-else class="set-empty">这个动作还没记组数</view>

        <view class="exercise-foot">
          <button class="btn btn-ghost btn-sm" @tap="appendSet(ex)">
            <view class="ic ic-plus ic-sm" />
            <text>加一组</text>
          </button>
          <input
            class="input input-sub"
            :value="ex.note"
            placeholder="动作备注（选填），如：与卧推超级组"
            placeholder-class="ph"
            :maxlength="200"
            @input="setField(ex, 'note', $event)"
          />
        </view>
      </view>

      <button class="btn btn-dashed btn-block add-exercise" @tap="addExercise">
        <view class="ic ic-plus ic-sm" />
        <text>手动加动作</text>
      </button>

      <!-- 身体感受 -->
      <view class="card">
        <view class="card-head">
          <text class="card-title">身体感受</text>
          <text class="card-sub">选填</text>
        </view>

        <view class="field">
          <text class="field-label">精力</text>
          <Scale
            :model-value="edit.feedback.energy"
            count="5"
            :labels="['疲惫', '充沛']"
            @update:model-value="setEnergy"
          />
        </view>

        <view class="field-row">
          <view class="field">
            <text class="field-label">睡眠 · 小时</text>
            <input
              class="input input-num"
              type="digit"
              :value="edit.feedback.sleepHours"
              placeholder="如 7.5"
              placeholder-class="ph"
              @input="setField(edit.feedback, 'sleepHours', $event)"
            />
          </view>
          <view class="field">
            <text class="field-label">睡眠质量</text>
            <Scale :model-value="edit.feedback.sleepQuality" count="5" small @update:model-value="setSleepQuality" />
          </view>
        </view>

        <view class="field">
          <view class="field-label-row">
            <text class="field-label">酸痛部位</text>
            <view class="link" @tap="addSoreness">＋ 添加</view>
          </view>
          <view v-for="(s, si) in edit.feedback.soreness" :key="s.key" class="soreness-item">
            <view class="soreness">
              <input
                class="input soreness-area"
                :value="s.area"
                placeholder="部位，如：右肩"
                placeholder-class="ph"
                :maxlength="30"
                @input="setField(s, 'area', $event)"
              />
              <Scale :model-value="s.severity" count="5" small @update:model-value="setSorenessSeverityAt(si, $event)" />
              <view class="set-del" @tap="removeSoreness(si)"><view class="ic ic-x ic-sm" /></view>
            </view>
            <input
              class="input input-sub"
              :value="s.note"
              placeholder="什么时候酸、什么感觉（选填）"
              placeholder-class="ph"
              :maxlength="100"
              @input="setField(s, 'note', $event)"
            />
          </view>
          <text v-if="!edit.feedback.soreness.length" class="field-hint">没记酸痛</text>
        </view>

        <view class="field">
          <text class="field-label">反馈备注</text>
          <input
            class="input"
            :value="edit.feedback.notes"
            placeholder="练后感受（选填）"
            placeholder-class="ph"
            :maxlength="200"
            @input="setField(edit.feedback, 'notes', $event)"
          />
        </view>
      </view>
    </view>

    <!-- 底部保存 -->
    <view class="bottom-bar">
      <view class="bottom-bar-summary">
        <text class="summary-num num">{{ edit.exercises.length }}</text> 个动作 ·
        <text class="summary-num num">{{ totalSets }}</text> 组
      </view>
      <button class="btn btn-primary" :disabled="saving" @tap="onSave">
        {{ saving ? '保存中…' : '确认入库' }}
      </button>
    </view>

    <ProcessingOverlay v-if="saving" title="正在保存" text="把这次训练写进你的记录" />
  </view>
</template>
