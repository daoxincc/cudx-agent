import { defineStore } from 'pinia'
import { reactive, ref, watch } from 'vue'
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
 *    页面刷新时 0ms 同步恢复已加载字典，并在后台静默校验更新；
 * 2. ensureDict / ensureDicts 统一经微任务合批（DataLoader 模式）与单飞去重，消除同帧重复请求与竞态；
 * 3. 通过世代号（epoch）隔离失效与作用域切换期间的过期在途请求，并暴露响应式 cacheVersion 驱动活跃消费方自动恢复。
 */
export const useDictStore = defineStore('dict', () => {
  const dictMap = reactive<Record<string, DictOptionVO[]>>({})
  const loadingCodes = reactive(new Set<string>())
  /** 缓存失效/作用域切换单调递增版本号，供活跃消费方感知并按需重拉 */
  const cacheVersion = ref(0)

  const inflight = new Map<string, Promise<DictOptionVO[]>>()
  const inflightEpoch = new Map<string, number>()
  const staleCodes = new Set<string>()
  const revalidatingCodes = new Set<string>()

  /** 全局世代号与单字典世代号：防止 invalidate / 作用域切换后的过期在途响应污染新状态 */
  let globalEpoch = 0
  const codeEpochs = new Map<string, number>()

  /** 当前已水合的缓存作用域键（userId:orgId:locale） */
  let hydratedScopeKey: string | null = null

  /** 微任务合批队列（DataLoader 模式，供 ensureDict 与 ensureDicts 统一复用） */
  interface BatchWaiter {
    resolve: (items: DictOptionVO[]) => void
    reject: (err: unknown) => void
  }
  const pendingBatchCodes = new Set<string>()
  const pendingForceCodes = new Set<string>()
  const pendingBatchWaiters = new Map<string, BatchWaiter[]>()
  let batchScheduled = false

  function getCodeEpoch(code: string): number {
    return Math.max(globalEpoch, codeEpochs.get(code) || 0)
  }

  function isEpochCurrent(code: string, epoch: number): boolean {
    return getCodeEpoch(code) === epoch
  }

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
      const snapshot: Record<string, DictOptionVO[]> = {}
      let nonEmptyCount = 0
      for (const key of Object.keys(dictMap)) {
        const items = dictMap[key]
        // 仅持久化非空字典项，避免瞬态空结果被 sessionStorage 长期毒化
        if (Array.isArray(items) && items.length > 0) {
          snapshot[key] = items
          nonEmptyCount += 1
        }
      }
      if (nonEmptyCount === 0) {
        window.sessionStorage.removeItem(getStorageKey(scopeKey))
        return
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
   * 同步切换并水合指定作用域的 sessionStorage 热缓存。
   * 若作用域发生切换，清空旧内存缓存、递增世代号作废旧在途请求并通知活跃消费方重拉。
   */
  function syncScopeHydration(scopeKey: string) {
    if (hydratedScopeKey === scopeKey) return

    const previousScope = hydratedScopeKey
    hydratedScopeKey = scopeKey

    if (previousScope !== null) {
      globalEpoch += 1
      for (const k of Object.keys(dictMap)) {
        delete dictMap[k]
      }
      inflight.clear()
      inflightEpoch.clear()
      loadingCodes.clear()
      staleCodes.clear()
      revalidatingCodes.clear()
      cacheVersion.value += 1
    }

    const snapshot = readStorageSnapshot(scopeKey)
    if (!snapshot) return
    for (const [code, items] of Object.entries(snapshot)) {
      if (Array.isArray(items) && items.length > 0 && !(code in dictMap)) {
        dictMap[code] = items
        staleCodes.add(code)
      }
    }
  }

  function ensureHydrated() {
    syncScopeHydration(getCurrentScopeKey())
  }

  // 响应式监听用户/组织/语言作用域变化，自动清理旧作用域缓存并递增 cacheVersion
  watch(
    getCurrentScopeKey,
    (nextScope) => {
      syncScopeHydration(nextScope)
    },
    { immediate: true }
  )

  function flushBatchQueue() {
    batchScheduled = false
    const queuedCodes = Array.from(pendingBatchCodes)
    pendingBatchCodes.clear()
    if (queuedCodes.length === 0) {
      pendingForceCodes.clear()
      return
    }

    const waitersByCode = new Map<string, BatchWaiter[]>()
    const forceFlags = new Map<string, boolean>()
    for (const code of queuedCodes) {
      waitersByCode.set(code, pendingBatchWaiters.get(code) || [])
      pendingBatchWaiters.delete(code)
      forceFlags.set(code, pendingForceCodes.has(code))
      pendingForceCodes.delete(code)
    }

    const codesToRequest: string[] = []
    const epochByCode = new Map<string, number>()

    for (const code of queuedCodes) {
      const isForce = forceFlags.get(code) === true
      // 非强刷且在微任务等待期间已有缓存或同世代在途请求时，直接复用，杜绝重复请求
      if (!isForce && code in dictMap && !staleCodes.has(code)) {
        loadingCodes.delete(code)
        const cached = dictMap[code]
        for (const waiter of waitersByCode.get(code) || []) {
          waiter.resolve(cached)
        }
        continue
      }
      if (!isForce && inflight.has(code)) {
        const existing = inflight.get(code)!
        existing
          .then((items) => {
            for (const waiter of waitersByCode.get(code) || []) {
              waiter.resolve(items)
            }
          })
          .catch((err) => {
            for (const waiter of waitersByCode.get(code) || []) {
              waiter.reject(err)
            }
          })
        continue
      }
      codesToRequest.push(code)
      epochByCode.set(code, getCodeEpoch(code))
    }

    if (codesToRequest.length === 0) return

    const fetchPromise: Promise<Record<string, DictOptionVO[]>> =
      codesToRequest.length === 1
        ? dictApi.getActiveData(codesToRequest[0]).then((list) => ({ [codesToRequest[0]]: list || [] }))
        : dictApi.batchGetActiveData(codesToRequest)

    for (const code of codesToRequest) {
      const epoch = epochByCode.get(code)!
      const singlePromise = fetchPromise.then((map) => (map && Array.isArray(map[code]) ? map[code] : []))
      // 若无并发调用方直接 await inflight，避免派生 Promise 触发全局 UnhandledRejection
      singlePromise.catch(() => undefined)
      inflight.set(code, singlePromise)
      inflightEpoch.set(code, epoch)
    }

    fetchPromise
      .then((res) => {
        let mutated = false
        for (const code of codesToRequest) {
          const epoch = epochByCode.get(code)!
          const items = res && Array.isArray(res[code]) ? res[code] : []
          if (isEpochCurrent(code, epoch)) {
            dictMap[code] = items
            staleCodes.delete(code)
            revalidatingCodes.delete(code)
            mutated = true
          }
          for (const waiter of waitersByCode.get(code) || []) {
            waiter.resolve(items)
          }
        }
        if (mutated) {
          persistSnapshot()
        }
      })
      .catch((err) => {
        for (const code of codesToRequest) {
          const epoch = epochByCode.get(code)!
          if (isEpochCurrent(code, epoch)) {
            revalidatingCodes.delete(code)
          }
          for (const waiter of waitersByCode.get(code) || []) {
            waiter.reject(err)
          }
        }
      })
      .finally(() => {
        for (const code of codesToRequest) {
          const epoch = epochByCode.get(code)!
          if (inflightEpoch.get(code) === epoch) {
            inflight.delete(code)
            inflightEpoch.delete(code)
          }
          if (isEpochCurrent(code, epoch)) {
            loadingCodes.delete(code)
          }
        }
      })
  }

  function enqueueBatchFetch(
    code: string,
    options: { isBackgroundRevalidate: boolean; force: boolean }
  ): Promise<DictOptionVO[]> {
    if (!options.isBackgroundRevalidate) {
      loadingCodes.add(code)
    }
    if (options.force) {
      pendingForceCodes.add(code)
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
    if (revalidatingCodes.has(code) || inflight.has(code) || pendingBatchCodes.has(code)) return
    revalidatingCodes.add(code)
    void enqueueBatchFetch(code, { isBackgroundRevalidate: true, force: false }).catch((err: unknown) => {
      logWarn('DictStore', `后台校验刷新字典 [${code}] 失败，继续使用本地缓存`, err)
    })
  }

  async function ensureDict(code: string, force = false): Promise<DictOptionVO[]> {
    const normalized = code?.trim()
    if (!normalized) return []
    ensureHydrated()

    if (!force && normalized in dictMap) {
      if (staleCodes.has(normalized)) {
        triggerBackgroundRevalidate(normalized)
      }
      return dictMap[normalized]
    }
    if (!force && inflight.has(normalized)) {
      return inflight.get(normalized)!
    }
    return enqueueBatchFetch(normalized, { isBackgroundRevalidate: false, force })
  }

  async function ensureDicts(codes: string[], force = false): Promise<Record<string, DictOptionVO[]>> {
    ensureHydrated()
    const unique = Array.from(new Set(codes.map((c) => c?.trim()).filter(Boolean)))
    if (unique.length === 0) return {}

    await Promise.all(
      unique.map((code) =>
        ensureDict(code, force).catch((err: unknown) => {
          logWarn('DictStore', `加载字典 [${code}] 失败，已降级为空列表`, err)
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
    // 使用 in 运算符触发 Vue 3 Proxy 的 has 依赖追踪，确保缓存写入/删除后 computed 响应式更新
    return normalized in dictMap
  }

  function isLoading(code: string): boolean {
    const normalized = code?.trim()
    if (!normalized) return false
    return loadingCodes.has(normalized)
  }

  function getItems(code: string): DictOptionVO[] {
    const normalized = code?.trim()
    if (!normalized) return []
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
      if (!normalized) return
      codeEpochs.set(normalized, getCodeEpoch(normalized) + 1)
      delete dictMap[normalized]
      inflight.delete(normalized)
      inflightEpoch.delete(normalized)
      loadingCodes.delete(normalized)
      staleCodes.delete(normalized)
      revalidatingCodes.delete(normalized)
      cacheVersion.value += 1
      persistSnapshot()
    } else {
      globalEpoch += 1
      for (const k of Object.keys(dictMap)) {
        delete dictMap[k]
      }
      inflight.clear()
      inflightEpoch.clear()
      loadingCodes.clear()
      staleCodes.clear()
      revalidatingCodes.clear()
      hydratedScopeKey = null
      clearStorageSnapshots()
      cacheVersion.value += 1
    }
  }

  return {
    dictMap,
    cacheVersion,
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
