import { ref } from 'vue'
import { defineStore } from 'pinia'

export interface OpenChatDrawerOptions {
  /** 打开对话工作台时自动挂载并激活的技能名称 */
  skill?: string
}

/**
 * 全局 AI 对话工作台浮窗状态管理（右下角浮动按钮 + 抽屉/全屏切换）。
 */
export const useChatDrawerStore = defineStore('chatDrawer', () => {
  const visible = ref(false)
  const expanded = ref(false)
  const isStreaming = ref(false)
  const pendingSkill = ref<string | null>(null)

  function open(options?: OpenChatDrawerOptions) {
    if (options?.skill) {
      pendingSkill.value = options.skill
    }
    visible.value = true
  }

  function close() {
    visible.value = false
  }

  function toggle() {
    visible.value = !visible.value
  }

  function toggleExpand() {
    expanded.value = !expanded.value
  }

  function setStreaming(streaming: boolean) {
    isStreaming.value = streaming
  }

  function consumePendingSkill(): string | null {
    const skill = pendingSkill.value
    pendingSkill.value = null
    return skill
  }

  function reset() {
    visible.value = false
    expanded.value = false
    isStreaming.value = false
    pendingSkill.value = null
  }

  return {
    visible,
    expanded,
    isStreaming,
    pendingSkill,
    open,
    close,
    toggle,
    toggleExpand,
    setStreaming,
    consumePendingSkill,
    reset
  }
})
