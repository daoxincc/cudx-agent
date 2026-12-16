import { onMounted, ref } from 'vue'
import { useDictStore } from '../stores/dict'
import type { DictOptionVO } from '../api/dict'

/**
 * 业务页面数据字典快捷组合式函数。
 * <p>
 * 挂载时批量加载指定字典编码（命中 Pinia 缓存则零请求），提供响应式选项列表与标签/Tag 样式翻译。
 */
export function useDict(...codes: string[]) {
  const dictStore = useDictStore()
  const loading = ref(false)

  async function load(force = false) {
    if (!codes.length) return
    loading.value = true
    try {
      await dictStore.ensureDicts(codes, force)
    } finally {
      loading.value = false
    }
  }

  onMounted(() => {
    load()
  })

  function items(code: string): DictOptionVO[] {
    return dictStore.getItems(code)
  }

  function getLabel(code: string, value: string | number | null | undefined, fallback?: string): string {
    return dictStore.getLabel(code, value, fallback)
  }

  function getTagType(code: string, value: string | number | null | undefined) {
    return dictStore.getTagType(code, value)
  }

  return {
    loading,
    load,
    items,
    getLabel,
    getTagType
  }
}
