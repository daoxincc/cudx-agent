<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { Check, Close, DArrowRight, RefreshRight } from '@element-plus/icons-vue'
import CudxDialog from '@/components/CudxDialog.vue'
import { authApi, type CaptchaChallenge, type CaptchaTrailPoint } from '@/api/auth'

defineOptions({
  name: 'BizLoginCaptchaDialog'
})

const props = defineProps<{
  modelValue: boolean
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'verified', captchaToken: string): void
}>()

const { t } = useI18n()

const visible = computed({
  get: () => props.modelValue,
  set: (val: boolean) => emit('update:modelValue', val)
})

type VerifyState = 'idle' | 'dragging' | 'verifying' | 'success' | 'failed'

const challenge = ref<CaptchaChallenge | null>(null)
const loadingChallenge = ref(false)
const loadError = ref('')
const status = ref<VerifyState>('idle')
const statusMessage = ref('')
const offsetX = ref(0)

const trackRef = ref<HTMLElement | null>(null)
const HANDLE_WIDTH = 44
const DEFAULT_CANVAS_WIDTH = 320
const DEFAULT_CANVAS_HEIGHT = 160
const DEFAULT_SLIDER_SIZE = 60

let draggingPointerId: number | null = null
let dragStartClientX = 0
let dragStartClientY = 0
let dragStartTime = 0
let trailPoints: CaptchaTrailPoint[] = []
let autoTimer: ReturnType<typeof setTimeout> | null = null

const canvasWidth = computed(() => challenge.value?.canvasWidth ?? DEFAULT_CANVAS_WIDTH)
const canvasHeight = computed(() => challenge.value?.canvasHeight ?? DEFAULT_CANVAS_HEIGHT)
const sliderSize = computed(() => challenge.value?.sliderSize ?? DEFAULT_SLIDER_SIZE)
const maxSliderOffset = computed(() => Math.max(0, canvasWidth.value - sliderSize.value))

const trackFillWidth = computed(() => {
  const maxHandleMove = Math.max(1, canvasWidth.value - HANDLE_WIDTH)
  const ratio = maxSliderOffset.value > 0 ? offsetX.value / maxSliderOffset.value : 0
  return Math.round(ratio * maxHandleMove)
})

const trackHintText = computed(() => {
  if (status.value === 'verifying') {
    // 正在校验...
    return t('auth.captcha.verifying')
  }
  if (status.value === 'success') {
    // 验证通过
    return t('auth.captcha.verifiedSuccess')
  }
  if (status.value === 'failed') {
    // 验证未通过，请重试
    return statusMessage.value || t('auth.captcha.verifyFailed')
  }
  if (status.value === 'dragging') {
    return ''
  }
  // 向右拖动滑块完成拼图
  return t('auth.captcha.dragHint')
})

function clearPendingTimer() {
  if (autoTimer !== null) {
    clearTimeout(autoTimer)
    autoTimer = null
  }
}

function resetDragState() {
  draggingPointerId = null
  offsetX.value = 0
  trailPoints = []
}

async function loadChallenge() {
  clearPendingTimer()
  resetDragState()
  status.value = 'idle'
  statusMessage.value = ''
  loadError.value = ''
  loadingChallenge.value = true
  try {
    challenge.value = await authApi.createCaptchaChallenge()
  } catch (err: unknown) {
    challenge.value = null
    // 获取安全验证失败，请点击重试
    loadError.value = (err instanceof Error ? err.message : '') || t('auth.captcha.loadFailed')
  } finally {
    loadingChallenge.value = false
  }
}

function handlePointerDown(event: PointerEvent) {
  if (loadingChallenge.value || !challenge.value || status.value === 'verifying' || status.value === 'success') {
    return
  }
  event.preventDefault()
  clearPendingTimer()
  status.value = 'dragging'
  statusMessage.value = ''
  draggingPointerId = event.pointerId
  dragStartClientX = event.clientX
  dragStartClientY = event.clientY
  dragStartTime = performance.now()
  trailPoints = [{ x: 0, y: 0, t: 0 }]

  const target = event.currentTarget as HTMLElement | null
  if (target && typeof target.setPointerCapture === 'function') {
    try {
      target.setPointerCapture(event.pointerId)
    } catch {
      // 忽略部分模拟环境下 pointer capture 不支持
    }
  }
}

function handlePointerMove(event: PointerEvent) {
  if (draggingPointerId !== event.pointerId || status.value !== 'dragging') {
    return
  }
  const maxHandleMove = Math.max(1, (trackRef.value?.clientWidth || canvasWidth.value) - HANDLE_WIDTH)
  const deltaX = event.clientX - dragStartClientX
  const clampedHandleX = Math.min(Math.max(0, deltaX), maxHandleMove)
  const mappedOffsetX = Math.round((clampedHandleX / maxHandleMove) * maxSliderOffset.value)
  offsetX.value = mappedOffsetX

  const elapsed = Math.max(0, Math.round(performance.now() - dragStartTime))
  const deltaY = Math.round(event.clientY - dragStartClientY)
  if (trailPoints.length < 120) {
    trailPoints.push({ x: mappedOffsetX, y: deltaY, t: elapsed })
  }
}

async function handlePointerUp(event: PointerEvent) {
  if (draggingPointerId !== event.pointerId || status.value !== 'dragging') {
    return
  }
  draggingPointerId = null
  const currentChallenge = challenge.value
  if (!currentChallenge) {
    status.value = 'idle'
    offsetX.value = 0
    return
  }

  const durationMs = Math.max(1, Math.round(performance.now() - dragStartTime))
  const finalOffsetX = offsetX.value
  if (finalOffsetX < 8) {
    status.value = 'idle'
    offsetX.value = 0
    trailPoints = []
    return
  }
  if (trailPoints.length < 3) {
    trailPoints.push({ x: finalOffsetX, y: 0, t: durationMs })
  }

  status.value = 'verifying'
  try {
    const result = await authApi.verifyCaptcha({
      captchaId: currentChallenge.captchaId,
      offsetX: finalOffsetX,
      durationMs,
      trail: trailPoints
    })
    status.value = 'success'
    autoTimer = setTimeout(() => {
      visible.value = false
      emit('verified', result.captchaToken)
    }, 280)
  } catch (err: unknown) {
    status.value = 'failed'
    // 验证未通过，请重试
    statusMessage.value = (err instanceof Error ? err.message : '') || t('auth.captcha.verifyFailed')
    autoTimer = setTimeout(() => {
      if (visible.value) {
        void loadChallenge()
      }
    }, 700)
  }
}

watch(
  () => props.modelValue,
  (opened) => {
    if (opened) {
      void loadChallenge()
    } else {
      clearPendingTimer()
      resetDragState()
    }
  }
)

onBeforeUnmount(() => {
  clearPendingTimer()
})
</script>

<template>
  <!-- 安全验证 -->
  <CudxDialog
    v-model="visible"
    :title="t('auth.captcha.dialogTitle')"
    width="376px"
    :close-on-click-modal="false"
  >
    <div class="captcha-panel">
      <div class="captcha-toolbar">
        <!-- 请拖动下方滑块完成拼图验证 -->
        <span class="captcha-subtitle">{{ t('auth.captcha.subtitle') }}</span>
        <!-- 刷新拼图 -->
        <el-button
          link
          type="primary"
          :icon="RefreshRight"
          :disabled="loadingChallenge || status === 'verifying'"
          @click="loadChallenge"
        >
          {{ t('auth.captcha.refresh') }}
        </el-button>
      </div>

      <div
        class="captcha-canvas"
        :class="{ 'is-shake': status === 'failed' }"
        :style="{ width: `${canvasWidth}px`, height: `${canvasHeight}px` }"
      >
        <div v-if="loadingChallenge" class="captcha-mask">
          <!-- 正在加载安全验证... -->
          <span>{{ t('auth.captcha.loading') }}</span>
        </div>

        <div v-else-if="loadError" class="captcha-mask captcha-mask--error">
          <span class="captcha-error-text">{{ loadError }}</span>
          <!-- 重新加载 -->
          <el-button size="small" type="primary" @click="loadChallenge">
            {{ t('auth.captcha.retry') }}
          </el-button>
        </div>

        <template v-else-if="challenge">
          <img
            :src="challenge.backgroundImage"
            alt="captcha-background"
            class="captcha-bg-img"
            draggable="false"
          />
          <img
            :src="challenge.sliderImage"
            alt="captcha-slider"
            class="captcha-slider-img"
            :style="{
              width: `${sliderSize}px`,
              height: `${sliderSize}px`,
              top: `${challenge.sliderY}px`,
              transform: `translate3d(${offsetX}px, 0, 0)`
            }"
            draggable="false"
          />
          <div v-if="status === 'success'" class="captcha-result-badge captcha-result-badge--success">
            <el-icon><Check /></el-icon>
            <!-- 验证通过 -->
            <span>{{ t('auth.captcha.verifiedSuccess') }}</span>
          </div>
        </template>
      </div>

      <div
        ref="trackRef"
        class="captcha-track"
        :class="[`is-${status}`]"
        :style="{ width: `${canvasWidth}px` }"
      >
        <div class="captcha-track-fill" :style="{ width: `${trackFillWidth + HANDLE_WIDTH / 2}px` }" />
        <span class="captcha-track-hint">{{ trackHintText }}</span>
        <div
          class="captcha-handle"
          :style="{ transform: `translate3d(${trackFillWidth}px, 0, 0)` }"
          role="slider"
          :aria-valuenow="offsetX"
          :aria-valuemin="0"
          :aria-valuemax="maxSliderOffset"
          tabindex="0"
          @pointerdown="handlePointerDown"
          @pointermove="handlePointerMove"
          @pointerup="handlePointerUp"
          @pointercancel="handlePointerUp"
        >
          <el-icon v-if="status === 'success'"><Check /></el-icon>
          <el-icon v-else-if="status === 'failed'"><Close /></el-icon>
          <el-icon v-else><DArrowRight /></el-icon>
        </div>
      </div>
    </div>
  </CudxDialog>
</template>

<style scoped>
.captcha-panel {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  user-select: none;
}

.captcha-toolbar {
  width: 320px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.captcha-subtitle {
  font-size: 13px;
  color: var(--cudx-text-secondary, var(--el-text-color-secondary));
}

.captcha-canvas {
  position: relative;
  border-radius: 8px;
  overflow: hidden;
  border: 1px solid var(--cudx-border-color, var(--el-border-color));
  background: var(--cudx-bg-subtle, var(--el-fill-color-light));
}

.captcha-canvas.is-shake {
  animation: captcha-shake 0.36s ease-in-out;
}

.captcha-bg-img {
  display: block;
  width: 100%;
  height: 100%;
  pointer-events: none;
}

.captcha-slider-img {
  position: absolute;
  left: 0;
  pointer-events: none;
  filter: drop-shadow(0 2px 6px rgba(0, 0, 0, 0.45));
  will-change: transform;
}

.captcha-mask {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 16px;
  text-align: center;
  font-size: 13px;
  color: var(--cudx-text-secondary, var(--el-text-color-secondary));
}

.captcha-error-text {
  color: var(--el-color-danger);
}

.captcha-result-badge {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  font-size: 14px;
  font-weight: 600;
  color: #ffffff;
}

.captcha-result-badge--success {
  background: rgba(16, 185, 129, 0.72);
}

.captcha-track {
  position: relative;
  height: 44px;
  border-radius: 8px;
  border: 1px solid var(--cudx-border-color, var(--el-border-color));
  background: var(--cudx-bg-subtle, var(--el-fill-color-light));
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  touch-action: none;
}

.captcha-track-fill {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  background: color-mix(in srgb, var(--cudx-interactive-primary, var(--el-color-primary)) 18%, transparent);
  transition: background-color 0.2s ease;
}

.captcha-track.is-success .captcha-track-fill {
  background: rgba(16, 185, 129, 0.22);
}

.captcha-track.is-failed .captcha-track-fill {
  background: rgba(239, 68, 68, 0.22);
}

.captcha-track-hint {
  position: relative;
  z-index: 1;
  font-size: 13px;
  color: var(--cudx-text-secondary, var(--el-text-color-secondary));
  pointer-events: none;
}

.captcha-track.is-success .captcha-track-hint {
  color: var(--el-color-success);
  font-weight: 500;
}

.captcha-track.is-failed .captcha-track-hint {
  color: var(--el-color-danger);
  font-weight: 500;
}

.captcha-handle {
  position: absolute;
  left: 0;
  top: 0;
  z-index: 2;
  width: 44px;
  height: 42px;
  border-radius: 7px;
  background: var(--cudx-bg-surface, var(--el-bg-color));
  border: 1px solid var(--cudx-border-color, var(--el-border-color));
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.14);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--cudx-text-primary, var(--el-text-color-primary));
  cursor: grab;
  touch-action: none;
  will-change: transform;
  transition: background-color 0.15s ease, color 0.15s ease, border-color 0.15s ease;
}

.captcha-handle:active {
  cursor: grabbing;
}

.captcha-track.is-dragging .captcha-handle,
.captcha-track.is-verifying .captcha-handle {
  background: var(--cudx-interactive-primary, var(--el-color-primary));
  border-color: var(--cudx-interactive-primary, var(--el-color-primary));
  color: #ffffff;
}

.captcha-track.is-success .captcha-handle {
  background: var(--el-color-success);
  border-color: var(--el-color-success);
  color: #ffffff;
}

.captcha-track.is-failed .captcha-handle {
  background: var(--el-color-danger);
  border-color: var(--el-color-danger);
  color: #ffffff;
}

@keyframes captcha-shake {
  0%,
  100% {
    transform: translateX(0);
  }
  20% {
    transform: translateX(-6px);
  }
  40% {
    transform: translateX(6px);
  }
  60% {
    transform: translateX(-4px);
  }
  80% {
    transform: translateX(4px);
  }
}
</style>
