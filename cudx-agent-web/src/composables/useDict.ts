import { inject, onActivated, onDeactivated, provide, ref, watch, type InjectionKey } from 'vue'
import { useDictStore } from '@/stores/dict'
import { logWarn } from '@/utils/errorLog'
import type { DictOptionVO } from '@/api/dict'

/**
 * 页面级字典就绪屏障注入键。
 * <p>
 * 由 useDict 向当前页面子树提供，供 CudxTable 在列表加载期间与列表请求并行等待本页字典就绪，
 * 避免列表先渲染、字典标签先空白占位后再跳出的二段式闪烁。
 */
export const DICT_READY_INJECTION_KEY: InjectionKey<() => Promise<void>> = Symbol('cudx-dict-ready')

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
 * 特性：
 * 1. 初始化时立即将指定字典编码并入微任务合批加载（命中 Pinia 缓存则零请求）；
 * 2. 通过 provide 向子树内的 CudxTable 自动暴露就绪屏障（ready），使列表请求与字典请求并行等待，
 *    列表首次渲染即完整展示中文彩色字典标签；
 * 3. 在 &lt;keep-alive&gt; 重新激活或缓存失效时自动补拉缺失字典。
 */
export function useDict(...codes: string[]) {
  const dictStore = useDictStore()
  const loading = ref(false)
  const normalizedCodes = Array.from(new Set(codes.map((c) => c?.trim()).filter(Boolean)))
  let active = true
  let currentLoadPromise: Promise<void> = Promise.resolve()

  function load(force = false): Promise<void> {
    if (!normalizedCodes.length) {
      currentLoadPromise = Promise.resolve()
      return currentLoadPromise
    }
    loading.value = true
    const task = dictStore
      .ensureDicts(normalizedCodes, force)
      .then(() => undefined)
      .finally(() => {
        if (currentLoadPromise === task) {
          loading.value = false
        }
      })
    currentLoadPromise = task
    return task
  }

  function ensureIfMissing() {
    if (!active || !normalizedCodes.length) return
    if (normalizedCodes.some((c) => !dictStore.hasLoaded(c))) {
      void load()
    }
  }

  /**
   * 等待本组字典就绪（已全部缓存时 0ms 立即返回；异常已在 ensureDicts 内降级，永不 reject）。
   */
  function ready(): Promise<void> {
    if (!normalizedCodes.length) return Promise.resolve()
    if (normalizedCodes.every((c) => dictStore.hasLoaded(c))) {
      return Promise.resolve()
    }
    if (loading.value) {
      return currentLoadPromise
    }
    return load()
  }

  // 在 setup 期立即触发并入同帧微任务合批，避免等待 onMounted 才发起请求导致与子组件产生竞态或首帧闪烁
  void load()

  // 与上层已注入的字典就绪屏障组合，支持父页面 + 子 Tab 嵌套使用
  const parentReady = inject(DICT_READY_INJECTION_KEY, null)
  provide(DICT_READY_INJECTION_KEY, () => {
    if (!parentReady) return ready()
    return Promise.all([parentReady(), ready()]).then(() => undefined)
  })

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
    ready,
    items,
    getLabel,
    getTagType
  }
}
