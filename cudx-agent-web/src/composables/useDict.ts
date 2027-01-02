import { onActivated, onDeactivated, ref, watch } from 'vue'
import { useDictStore } from '@/stores/dict'
import { logWarn } from '@/utils/errorLog'
import type { DictOptionVO } from '@/api/dict'

/**
 * 单字典编码订阅组合式函数（供 BizDictTag / BizDictSelect / BizDictRadio / BizDictCheckBox 复用）。
 * <p>
 * 负责在以下时机按需触发加载（命中缓存零请求）：
 * 1. 组件首次初始化或 code 变更时；
 * 2. 字典缓存失效或作用域（用户/组织/语言）切换且当前组件处于活跃可见态时；
 * 3. 被 &lt;keep-alive&gt; 缓存的页面再次激活（onActivated）时，自动补拉已失效或曾失败的字典。
 */
export function useDictCode(codeGetter: () => string, logScope: string) {
  const dictStore = useDictStore()
  let active = true

  function ensureCurrent() {
    if (!active) return
    const currentCode = codeGetter()?.trim()
    if (!currentCode || dictStore.isLoading(currentCode)) return
    void dictStore.ensureDict(currentCode).catch((err: unknown) => {
      logWarn(logScope, `加载字典 [${currentCode}] 失败`, err)
    })
  }

  watch(
    [() => codeGetter()?.trim() || '', () => dictStore.cacheVersion],
    () => {
      ensureCurrent()
    },
    { immediate: true }
  )

  onActivated(() => {
    active = true
    ensureCurrent()
  })

  onDeactivated(() => {
    active = false
  })

  return {
    dictStore,
    ensureCurrent
  }
}

/**
 * 业务页面数据字典快捷组合式函数。
 * <p>
 * 初始化时立即将指定字典编码并入微任务合批加载（命中 Pinia 缓存则零请求），
 * 并在 &lt;keep-alive&gt; 重新激活或缓存失效时自动补拉缺失字典。
 */
export function useDict(...codes: string[]) {
  const dictStore = useDictStore()
  const loading = ref(false)
  const normalizedCodes = Array.from(new Set(codes.map((c) => c?.trim()).filter(Boolean)))
  let active = true

  async function load(force = false) {
    if (!normalizedCodes.length) return
    loading.value = true
    try {
      await dictStore.ensureDicts(normalizedCodes, force)
    } finally {
      loading.value = false
    }
  }

  function ensureIfMissing() {
    if (!active || !normalizedCodes.length) return
    if (normalizedCodes.some((c) => !dictStore.hasLoaded(c))) {
      void load()
    }
  }

  // 在 setup 期立即触发并入同帧微任务合批，避免等待 onMounted 才发起请求导致与子组件产生竞态或首帧闪烁
  void load()

  watch(
    () => dictStore.cacheVersion,
    () => {
      ensureIfMissing()
    }
  )

  onActivated(() => {
    active = true
    ensureIfMissing()
  })

  onDeactivated(() => {
    active = false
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
