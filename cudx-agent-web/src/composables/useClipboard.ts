import { readonly, toValue, type MaybeRefOrGetter } from 'vue'
import { useClipboard as useVueUseClipboard } from '@vueuse/core'
import { ElMessage } from 'element-plus'

export interface UseClipboardOptions {
  /** 复制成功状态持续时长（毫秒），默认 1500 */
  copiedDuration?: number
  /** 是否自动弹出 Element Plus 提示，默认 true */
  notify?: boolean
}

/**
 * 基于 @vueuse/core useClipboard 的业务剪贴板封装：
 * 统一开启非 HTTPS 降级（legacy）、过滤空值/N/A，并提供一致的中文提示。
 */
export function useClipboard(options: UseClipboardOptions = {}) {
  const { copiedDuration = 1500, notify = true } = options
  const { copied, copy: rawCopy, isSupported } = useVueUseClipboard({
    legacy: true,
    copiedDuring: copiedDuration
  })

  async function copy(
    source: MaybeRefOrGetter<string | null | undefined>,
    label = '内容'
  ): Promise<boolean> {
    const raw = toValue(source)
    if (!raw || raw === 'N/A') return false

    if (!isSupported.value) {
      if (notify) {
        ElMessage.warning('当前浏览器不支持自动复制，请手动选中复制')
      }
      return false
    }

    try {
      await rawCopy(raw)
      if (notify) {
        ElMessage.success(`已复制${label}`)
      }
      return true
    } catch {
      if (notify) {
        ElMessage.warning('当前浏览器不支持自动复制，请手动选中复制')
      }
      return false
    }
  }

  return {
    copied: readonly(copied),
    isSupported,
    copy
  }
}
