import { defineStore } from 'pinia'
import { reactive } from 'vue'
import { dictApi, type DictOptionVO } from '@/api/dict'
import { useAuthStore } from '@/stores/auth'
import { i18n } from '@/locales'
import { logWarn } from '@/utils/errorLog'

const DICT_CACHE_PREFIX = 'cudx:dict-cache:v1:'

/**
 * 平台级数据字典 Pinia 缓存仓库。
 * <p>
 * 特性：
 * 1. 按当前用户/组织/语言维度在 sessionStorage 中做 SWR（Stale-While-Revalidate）热缓存，
 *    页面刷新时 0ms 同步恢复已加载字典，消除列表字典项闪烁，并在后台静默校验更新；
 * 2. 同一渲染 tick 内多次分散触发的 ensureDict 自动经微任务合并为一次 batchGetActiveData 请求；
 * 3. 暴露响应式 loadingCodes / hasLoaded 状态，供 BizDictTag 区分“首次加载中”与“已加载未命中”。
 */
export const useDictStore = defineStore('dict', () => {
  const dictMap = reactive<Record<string, DictOptionVO[]>>({})
  const loadingCodes = reactive(new Set<string>())
  const inflight = new Map<string, Promise<DictOptionVO[]>>()
  const staleCodes = new Set<string>()
  const revalidatingCodes = new Set<string>()

  /** 当前已水合的缓存作用域键（userId:orgId:locale） */
  let hydratedScopeKey: string | null = null

  /** 微任务合批队列（DataLoader 模式） */
  interface BatchWaiter {
    resolve: (items: DictOptionVO[]) => void
    reject: (err: unknown) => void
  }
  const pendingBatchCodes = new Set<string>()
  const pendingBatchWaiters = new Map<string, BatchWaiter[]>()
  let batchScheduled = false

  function getCurrentScopeKey(): string {
    let userId = 'anon'
    let orgId = ''
    try {
      const authStore = useAuthStore()
      if (authStore.currentUser?.id) {
        userId = authStore.currentUser.id
      }
      if (authStore.activeOrgId) {
        orgId = authStore.activeOrgId
      }
    } catch (err) {
      logWarn('DictStore', '读取当前用户作用域失败，降级使用默认字典缓存作用域', err)
    }
    const locale = String(i18n?.global?.locale?.value || 'zh-CN')
    return `${userId}:${orgId}:${locale}`
  }

  function getStorageKey(scopeKey: string): string {
    return `${DICT_CACHE_PREFIX}${scopeKey}`
  }

  function readStorageSnapshot(scopeKey: string): Record<string, DictOptionVO[]> | null {
    if (typeof window === 'undefined' || !window.sessionStorage) return null
    try {
      const raw = window.sessionStorage.getItem(getStorageKey(scopeKey))
      if (!raw) return null
      const parsed = JSON.parse(raw) as unknown
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null
      return parsed as Record<string, DictOptionVO[]>
    } catch (err) {
      logWarn('DictStore', '读取 sessionStorage 字典热缓存失败，已忽略', err)
      return null
    }
  }

  function persistSnapshot() {
    if (typeof window === 'undefined' || !window.sessionStorage) return
    const scopeKey = hydratedScopeKey || getCurrentScopeKey()
    try {
      const keys = Object.keys(dictMap)
      if (keys.length === 0) {
        window.sessionStorage.removeItem(getStorageKey(scopeKey))
        return
      }
      const snapshot: Record<string, DictOptionVO[]> = {}
      for (const key of keys) {
        snapshot[key] = dictMap[key]
      }
      window.sessionStorage.setItem(getStorageKey(scopeKey), JSON.stringify(snapshot))
    } catch (err) {
      logWarn('DictStore', '写入 sessionStorage 字典热缓存失败，已忽略', err)
    }
  }

  function clearStorageSnapshots(scopeKey?: string) {
    if (typeof window === 'undefined' || !window.sessionStorage) return
    try {
      if (scopeKey) {
        window.sessionStorage.removeItem(getStorageKey(scopeKey))
        return
      }
      const keysToRemove: string[] = []
      for (let i = 0; i < window.sessionStorage.length; i += 1) {
        const k = window.sessionStorage.key(i)
        if (k && k.startsWith(DICT_CACHE_PREFIX)) {
          keysToRemove.push(k)
        }
      }
      for (const k of keysToRemove) {
        window.sessionStorage.removeItem(k)
      }
    } catch (err) {
      logWarn('DictStore', '清理 sessionStorage 字典热缓存失败，已忽略', err)
    }
  }

  /**
   * 按当前用户/组织/语言作用域同步水合 sessionStorage 热缓存。
   * 若作用域切换（如切换组织或账号），自动清空旧内存缓存并加载新作用域快照。
   */
  function ensureHydrated() {
    const scopeKey = getCurrentScopeKey()
    if (hydratedScopeKey === scopeKey) return

    const previousScope = hydratedScopeKey
    hydratedScopeKey = scopeKey

    if (previousScope !== null) {
      for (const k of Object.keys(dictMap)) {
        delete dictMap[k]
      }
      staleCodes.clear()
      revalidatingCodes.clear()
    }

    const snapshot = readStorageSnapshot(scopeKey)
    if (!snapshot) return
    for (const [code, items] of Object.entries(snapshot)) {
      if (Array.isArray(items) && !Object.prototype.hasOwnProperty.call(dictMap, code)) {
        dictMap[code] = items
        staleCodes.add(code)
      }
    }
  }

  function flushBatchQueue() {
    batchScheduled = false
    const codes = Array.from(pendingBatchCodes)
    pendingBatchCodes.clear()
    if (codes.length === 0) return

    const waitersByCode = new Map<string, BatchWaiter[]>()
    for (const code of codes) {
      const list = pendingBatchWaiters.get(code) || []
      pendingBatchWaiters.delete(code)
      waitersByCode.set(code, list)
    }

    const fetchPromise: Promise<Record<string, DictOptionVO[]>> =
      codes.length === 1
        ? dictApi.getActiveData(codes[0]).then((list) => ({ [codes[0]]: list || [] }))
        : dictApi.batchGetActiveData(codes)

    for (const code of codes) {
      const singlePromise = fetchPromise.then((map) => map[code] || [])
      // 若无并发调用方直接 await inflight，避免派生 Promise 触发全局 UnhandledRejection
      singlePromise.catch(() => undefined)
      inflight.set(code, singlePromise)
    }

    fetchPromise
      .then((res) => {
        for (const code of codes) {
          const items = res[code] || []
          dictMap[code] = items
          staleCodes.delete(code)
          revalidatingCodes.delete(code)
          for (const waiter of waitersByCode.get(code) || []) {
            waiter.resolve(items)
          }
        }
        persistSnapshot()
      })
      .catch((err) => {
        for (const code of codes) {
          revalidatingCodes.delete(code)
          for (const waiter of waitersByCode.get(code) || []) {
            waiter.reject(err)
          }
        }
      })
      .finally(() => {
        for (const code of codes) {
          inflight.delete(code)
          loadingCodes.delete(code)
        }
      })
  }

  function enqueueBatchFetch(code: string, isBackgroundRevalidate: boolean): Promise<DictOptionVO[]> {
    if (!isBackgroundRevalidate) {
      loadingCodes.add(code)
    }
    return new Promise<DictOptionVO[]>((resolve, reject) => {
      pendingBatchCodes.add(code)
      const list = pendingBatchWaiters.get(code)
      if (list) {
        list.push({ resolve, reject })
      } else {
        pendingBatchWaiters.set(code, [{ resolve, reject }])
      }
      if (!batchScheduled) {
        batchScheduled = true
        queueMicrotask(flushBatchQueue)
      }
    })
  }

  function triggerBackgroundRevalidate(code: string) {
    if (revalidatingCodes.has(code) || inflight.has(code)) return
    revalidatingCodes.add(code)
    void enqueueBatchFetch(code, true).catch((err: unknown) => {
      logWarn('DictStore', `后台校验刷新字典 [${code}] 失败，继续使用本地缓存`, err)
    })
  }

  async function ensureDict(code: string, force = false): Promise<DictOptionVO[]> {
    const normalized = code?.trim()
    if (!normalized) return []
    ensureHydrated()

    if (!force && Object.prototype.hasOwnProperty.call(dictMap, normalized)) {
      if (staleCodes.has(normalized)) {
        triggerBackgroundRevalidate(normalized)
      }
      return dictMap[normalized]
    }
    if (!force && inflight.has(normalized)) {
      return inflight.get(normalized)!
    }
    if (!force) {
      return enqueueBatchFetch(normalized, false)
    }

    loadingCodes.add(normalized)
    const task = dictApi
      .getActiveData(normalized)
      .then((list) => {
        dictMap[normalized] = list || []
        staleCodes.delete(normalized)
        revalidatingCodes.delete(normalized)
        persistSnapshot()
        return dictMap[normalized]
      })
      .finally(() => {
        inflight.delete(normalized)
        loadingCodes.delete(normalized)
      })
    inflight.set(normalized, task)
    return task
  }

  async function ensureDicts(codes: string[], force = false): Promise<Record<string, DictOptionVO[]>> {
    ensureHydrated()
    const unique = Array.from(new Set(codes.map((c) => c?.trim()).filter(Boolean)))
    const toFetch = force
      ? unique
      : unique.filter((c) => !Object.prototype.hasOwnProperty.call(dictMap, c) && !inflight.has(c))

    // 对命中的 SWR 缓存触发后台静默校验
    if (!force) {
      for (const code of unique) {
        if (Object.prototype.hasOwnProperty.call(dictMap, code) && staleCodes.has(code)) {
          triggerBackgroundRevalidate(code)
        }
      }
    }

    if (toFetch.length === 1) {
      await ensureDict(toFetch[0], force)
    } else if (toFetch.length > 1) {
      for (const code of toFetch) {
        loadingCodes.add(code)
      }
      const batchPromise = dictApi.batchGetActiveData(toFetch)
      for (const code of toFetch) {
        const singlePromise = batchPromise.then((map) => map[code] || [])
        singlePromise.catch(() => undefined)
        inflight.set(code, singlePromise)
      }
      try {
        const res = await batchPromise
        for (const code of toFetch) {
          dictMap[code] = res[code] || []
          staleCodes.delete(code)
          revalidatingCodes.delete(code)
        }
        persistSnapshot()
      } finally {
        for (const code of toFetch) {
          inflight.delete(code)
          loadingCodes.delete(code)
        }
      }
    }

    // 等待其他并发中的单个字典
    await Promise.all(
      unique
        .filter((c) => inflight.has(c))
        .map((c) =>
          inflight.get(c)!.catch((err: unknown) => {
            logWarn('DictStore', `加载字典 [${c}] 失败，已降级为空列表`, err)
            return []
          })
        )
    )

    const out: Record<string, DictOptionVO[]> = {}
    for (const code of unique) {
      out[code] = dictMap[code] || []
    }
    return out
  }

  function hasLoaded(code: string): boolean {
    const normalized = code?.trim()
    if (!normalized) return false
    ensureHydrated()
    return Object.prototype.hasOwnProperty.call(dictMap, normalized)
  }

  function isLoading(code: string): boolean {
    const normalized = code?.trim()
    if (!normalized) return false
    return loadingCodes.has(normalized)
  }

  function getItems(code: string): DictOptionVO[] {
    const normalized = code?.trim()
    if (!normalized) return []
    ensureHydrated()
    return dictMap[normalized] || []
  }

  function findItem(code: string, value: string | number | null | undefined): DictOptionVO | undefined {
    if (value === null || value === undefined || value === '') return undefined
    const strVal = String(value)
    return getItems(code).find((item) => item.value === strVal)
  }

  function getLabel(code: string, value: string | number | null | undefined, fallback?: string): string {
    const item = findItem(code, value)
    if (item) return item.label
    if (fallback !== undefined) return fallback
    return value === null || value === undefined || value === '' ? '-' : String(value)
  }

  function getTagType(
    code: string,
    value: string | number | null | undefined
  ): 'primary' | 'success' | 'warning' | 'danger' | 'info' | undefined {
    const t = findItem(code, value)?.tagType
    if (t === 'primary' || t === 'success' || t === 'warning' || t === 'danger' || t === 'info') {
      return t
    }
    return undefined
  }

  function invalidate(code?: string) {
    if (code) {
      const normalized = code.trim()
      delete dictMap[normalized]
      staleCodes.delete(normalized)
      revalidatingCodes.delete(normalized)
      persistSnapshot()
    } else {
      for (const k of Object.keys(dictMap)) {
        delete dictMap[k]
      }
      staleCodes.clear()
      revalidatingCodes.clear()
      hydratedScopeKey = null
      clearStorageSnapshots()
    }
  }

  return {
    dictMap,
    ensureDict,
    ensureDicts,
    hasLoaded,
    isLoading,
    getItems,
    findItem,
    getLabel,
    getTagType,
    invalidate
  }
})
