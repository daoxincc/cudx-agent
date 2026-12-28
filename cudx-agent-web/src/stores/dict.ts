import { defineStore } from 'pinia'
import { reactive } from 'vue'
import { dictApi, type DictOptionVO } from '@/api/dict'
import { logWarn } from '@/utils/errorLog'

/**
 * 平台级数据字典 Pinia 缓存仓库。
 * <p>
 * 按字典编码缓存启用状态的字典项，自动合并并发请求，支持批量预热与局部/全量失效。
 */
export const useDictStore = defineStore('dict', () => {
  const dictMap = reactive<Record<string, DictOptionVO[]>>({})
  const inflight = new Map<string, Promise<DictOptionVO[]>>()

  async function ensureDict(code: string, force = false): Promise<DictOptionVO[]> {
    const normalized = code?.trim()
    if (!normalized) return []
    if (!force && dictMap[normalized]) {
      return dictMap[normalized]
    }
    if (!force && inflight.has(normalized)) {
      return inflight.get(normalized)!
    }
    const task = dictApi
      .getActiveData(normalized)
      .then((list) => {
        dictMap[normalized] = list || []
        return dictMap[normalized]
      })
      .finally(() => {
        inflight.delete(normalized)
      })
    inflight.set(normalized, task)
    return task
  }

  async function ensureDicts(codes: string[], force = false): Promise<Record<string, DictOptionVO[]>> {
    const unique = Array.from(new Set(codes.map((c) => c?.trim()).filter(Boolean)))
    const toFetch = force ? unique : unique.filter((c) => !dictMap[c] && !inflight.has(c))

    if (toFetch.length === 1) {
      await ensureDict(toFetch[0], force)
    } else if (toFetch.length > 1) {
      const batchPromise = dictApi.batchGetActiveData(toFetch)
      for (const code of toFetch) {
        inflight.set(
          code,
          batchPromise.then((map) => map[code] || [])
        )
      }
      try {
        const res = await batchPromise
        for (const code of toFetch) {
          dictMap[code] = res[code] || []
        }
      } finally {
        for (const code of toFetch) {
          inflight.delete(code)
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

  function getItems(code: string): DictOptionVO[] {
    return dictMap[code] || []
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
      delete dictMap[code]
    } else {
      for (const k of Object.keys(dictMap)) {
        delete dictMap[k]
      }
    }
  }

  return {
    dictMap,
    ensureDict,
    ensureDicts,
    getItems,
    findItem,
    getLabel,
    getTagType,
    invalidate
  }
})
