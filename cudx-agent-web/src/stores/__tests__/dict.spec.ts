import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useDictStore } from '@/stores/dict'
import { dictApi, type DictOptionVO } from '@/api/dict'

vi.mock('@/api/dict', () => ({
  dictApi: {
    getActiveData: vi.fn(),
    batchGetActiveData: vi.fn()
  }
}))

const OPT_A: DictOptionVO[] = [
  { dictCode: 'dict_a', label: '启用', value: 'ACTIVE', tagType: 'success', cssClass: '', isDefault: true, sortOrder: 1 }
]

const OPT_B: DictOptionVO[] = [
  { dictCode: 'dict_b', label: '高风险', value: 'HIGH', tagType: 'danger', cssClass: '', isDefault: false, sortOrder: 1 }
]

describe('useDictStore', () => {
  beforeEach(() => {
    window.sessionStorage.clear()
    vi.clearAllMocks()
    setActivePinia(createPinia())
  })

  it('coalesces multiple ensureDict calls in the same microtask into one batchGetActiveData request', async () => {
    vi.mocked(dictApi.batchGetActiveData).mockResolvedValueOnce({
      dict_a: OPT_A,
      dict_b: OPT_B
    })

    const store = useDictStore()
    const [resA, resB] = await Promise.all([store.ensureDict('dict_a'), store.ensureDict('dict_b')])

    expect(dictApi.getActiveData).not.toHaveBeenCalled()
    expect(dictApi.batchGetActiveData).toHaveBeenCalledTimes(1)
    expect(vi.mocked(dictApi.batchGetActiveData).mock.calls[0][0].sort()).toEqual(['dict_a', 'dict_b'])
    expect(resA).toEqual(OPT_A)
    expect(resB).toEqual(OPT_B)
  })

  it('hydrates synchronously from sessionStorage across page reloads and revalidates in background (SWR)', async () => {
    vi.mocked(dictApi.getActiveData).mockResolvedValueOnce(OPT_A)

    // 首次会话加载并写入 sessionStorage
    const firstStore = useDictStore()
    await firstStore.ensureDict('dict_a')
    expect(firstStore.getLabel('dict_a', 'ACTIVE')).toBe('启用')

    // 模拟浏览器刷新（重建 Pinia 内存状态，保留 sessionStorage）
    const updatedOptA: DictOptionVO[] = [
      { ...OPT_A[0], label: '已启用（最新）' }
    ]
    vi.mocked(dictApi.getActiveData).mockResolvedValueOnce(updatedOptA)

    setActivePinia(createPinia())
    const reloadedStore = useDictStore()

    // 刷新后 0ms 同步命中热缓存，不会出现未翻译的原始值
    expect(reloadedStore.hasLoaded('dict_a')).toBe(true)
    expect(reloadedStore.getLabel('dict_a', 'ACTIVE')).toBe('启用')

    // 触发 ensureDict 时立即返回热缓存，同时后台静默刷新为最新值
    const immediate = await reloadedStore.ensureDict('dict_a')
    expect(immediate[0].label).toBe('启用')

    await new Promise((r) => setTimeout(r, 0))
    expect(dictApi.getActiveData).toHaveBeenCalledTimes(2)
    expect(reloadedStore.getLabel('dict_a', 'ACTIVE')).toBe('已启用（最新）')
  })

  it('clears persisted sessionStorage snapshot when invalidate is called', async () => {
    vi.mocked(dictApi.getActiveData).mockResolvedValueOnce(OPT_A)

    const store = useDictStore()
    await store.ensureDict('dict_a')
    expect(store.hasLoaded('dict_a')).toBe(true)

    store.invalidate()

    setActivePinia(createPinia())
    const freshStore = useDictStore()
    expect(freshStore.hasLoaded('dict_a')).toBe(false)
  })
})
