import { onScopeDispose, ref, watch } from 'vue'

/** 每次打开任务弹窗都开启独立会话，旧请求不得覆盖新会话状态。 */
export function useJobDialogSession() {
  const visible = ref(false)
  const submitting = ref(false)
  let generation = 0

  function invalidate() {
    generation++
    submitting.value = false
  }

  function openSession() {
    invalidate()
    visible.value = true
  }

  watch(visible, shown => {
    if (!shown) invalidate()
  }, { flush: 'sync' })
  onScopeDispose(invalidate)

  async function submit(action: (current: () => boolean) => Promise<void>) {
    if (!visible.value || submitting.value) return
    const session = generation
    submitting.value = true
    try {
      await action(() => session === generation)
    } finally {
      if (session === generation) submitting.value = false
    }
  }

  return { visible, submitting, openSession, submit }
}
