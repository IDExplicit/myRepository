<script setup lang="ts">
import { computed } from 'vue'

/**
 * 量表（1–5、1–10）：选到几，前面几格一起填满；点已经选中的那一格是取消。
 * 颜色和间距来自全局样式里的 .scale（styles/components.css）。
 */
defineOptions({
  // 小程序端：让全局样式能作用到组件内部，并且组件根节点就是 .scale-wrap（外面不包一层节点）
  options: { styleIsolation: 'apply-shared', virtualHost: true },
})

const props = withDefaults(
  defineProps<{
    /** 格数 */
    count: number
    /** 当前值；null 表示没选 */
    modelValue: number | null
    /** 小一号 */
    small?: boolean
    /** RPE 用：越往右颜色越重 */
    rpe?: boolean
    /** 两端的说明文字 */
    labels?: [string, string]
  }>(),
  { small: false, rpe: false, labels: undefined },
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: number | null): void
}>()

const values = computed(() => Array.from({ length: props.count }, (_, i) => i + 1))

function pick(value: number) {
  emit('update:modelValue', props.modelValue === value ? null : value)
}
</script>

<template>
  <view class="scale-wrap">
    <view class="scale" :class="{ 'scale-sm': small, 'scale-rpe': rpe }">
      <view
        v-for="v in values"
        :key="v"
        class="scale-seg"
        :class="{ 'is-on': modelValue !== null && v <= modelValue }"
        @tap="pick(v)"
      >
        {{ v }}
      </view>
    </view>
    <view v-if="labels" class="scale-ends">
      <text>{{ labels[0] }}</text>
      <text>{{ labels[1] }}</text>
    </view>
  </view>
</template>
