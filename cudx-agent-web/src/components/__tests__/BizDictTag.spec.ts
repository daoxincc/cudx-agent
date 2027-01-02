import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick, onMounted, onUnmounted, onUpdated } from 'vue'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDictStore } from '@/stores/dict'
import { dictApi, type DictOptionVO } from '@/api/dict'

vi.mock('@/api/dict', () => ({
  dictApi: {
    getActiveData: vi.fn().mockResolvedValue([]),
    batchGetActiveData: vi.fn().mockResolvedValue({})
  }
}))

const SAMPLE_OPTIONS: DictOptionVO[] = [
  { dictCode: 'demo_status', label: '待处理', value: 'PENDING', tagType: 'warning', cssClass: 'cls-pending', isDefault: false, sortOrder: 10 },
  { dictCode: 'demo_status', label: '已完成', value: 'DONE', tagType: 'success', cssClass: 'cls-done', isDefault: true, sortOrder: 20 },
  { dictCode: 'demo_status', label: '已取消', value: 'CANCELLED', tagType: 'info', cssClass: '', isDefault: false, sortOrder: 30 }
]

function createTrackingElTag() {
  const stats = {
    mounted: 0,
    unmounted: 0,
    updated: 0
  }

  const StubElTag = defineComponent({
    name: 'ElTag',
    props: {
      type: String,
      size: String,
      effect: String,
      disableTransitions: Boolean
    },
    setup(props, { slots }) {
      onMounted(() => {
        stats.mounted += 1
      })
      onUnmounted(() => {
        stats.unmounted += 1
      })
      onUpdated(() => {
        stats.updated += 1
      })
      return () =>
        h(
          'span',
          {
            class: 'stub-el-tag',
            'data-type': props.type ?? '',
            'data-size': props.size ?? '',
            'data-effect': props.effect ?? '',
            'data-disable-transitions': String(Boolean(props.disableTransitions))
          },
          slots.default?.()
        )
    }
  })

  return { StubElTag, stats }
}

function seedDict() {
  const store = useDictStore()
  store.dictMap.demo_status = [...SAMPLE_OPTIONS]
}

describe('BizDictTag', () => {
  beforeEach(() => {
    window.sessionStorage.clear()
    vi.clearAllMocks()
    setActivePinia(createPinia())
    seedDict()
  })

  it('reuses el-tag instance and DOM node in place when single value changes', async () => {
    const { StubElTag, stats } = createTrackingElTag()
    const wrapper = mount(BizDictTag, {
      props: {
        code: 'demo_status',
        value: 'PENDING'
      },
      global: {
        stubs: {
          'el-tag': StubElTag
        }
      }
    })

    const elBefore = wrapper.find('.stub-el-tag').element
    expect(wrapper.text()).toBe('待处理')
    expect(wrapper.find('.stub-el-tag').attributes('data-type')).toBe('warning')
    expect(wrapper.find('.stub-el-tag').attributes('data-disable-transitions')).toBe('true')
    expect(stats).toEqual({ mounted: 1, unmounted: 0, updated: 0 })

    await wrapper.setProps({ value: 'DONE' })

    const elAfter = wrapper.find('.stub-el-tag').element
    expect(elAfter).toBe(elBefore)
    expect(wrapper.text()).toBe('已完成')
    expect(wrapper.find('.stub-el-tag').attributes('data-type')).toBe('success')
    expect(stats).toEqual({ mounted: 1, unmounted: 0, updated: 1 })
  })

  it('skips re-rendering unchanged tags when only one item in multi-value array changes', async () => {
    const { StubElTag, stats } = createTrackingElTag()
    const wrapper = mount(BizDictTag, {
      props: {
        code: 'demo_status',
        value: ['PENDING', 'DONE']
      },
      global: {
        stubs: {
          'el-tag': StubElTag
        }
      }
    })

    const elsBefore = wrapper.findAll('.stub-el-tag').map((item) => item.element)
    expect(wrapper.findAll('.stub-el-tag').map((item) => item.text())).toEqual(['待处理', '已完成'])
    expect(stats).toEqual({ mounted: 2, unmounted: 0, updated: 0 })

    // 仅第二个值变更，第一个值保持不变
    await wrapper.setProps({ value: ['PENDING', 'CANCELLED'] })

    const elsAfter = wrapper.findAll('.stub-el-tag').map((item) => item.element)
    expect(elsAfter[0]).toBe(elsBefore[0])
    expect(elsAfter[1]).toBe(elsBefore[1])
    expect(wrapper.findAll('.stub-el-tag').map((item) => item.text())).toEqual(['待处理', '已取消'])
    // 只有第二个 tag 触发了 updated，第一个 tag 被 v-memo 跳过
    expect(stats).toEqual({ mounted: 2, unmounted: 0, updated: 1 })
  })

  it('renders emptyText when value is empty', () => {
    const { StubElTag } = createTrackingElTag()
    const wrapper = mount(BizDictTag, {
      props: {
        code: 'demo_status',
        value: '',
        emptyText: '--'
      },
      global: {
        stubs: {
          'el-tag': StubElTag
        }
      }
    })

    expect(wrapper.find('.biz-dict-empty').text()).toBe('--')
    expect(wrapper.findAll('.stub-el-tag')).toHaveLength(0)
  })

  it('renders skeleton placeholder instead of raw code while cold dictionary is loading, then transitions to label', async () => {
    let resolveFetch!: (items: DictOptionVO[]) => void
    vi.mocked(dictApi.getActiveData).mockImplementationOnce(
      () =>
        new Promise<DictOptionVO[]>((resolve) => {
          resolveFetch = resolve
        })
    )

    const { StubElTag } = createTrackingElTag()
    const wrapper = mount(BizDictTag, {
      props: {
        code: 'cold_status',
        value: 'INDEXED'
      },
      global: {
        stubs: {
          'el-tag': StubElTag
        }
      }
    })

    // 字典尚未返回前显示中性占位骨架，不闪烁原始英文码
    expect(wrapper.findAll('.biz-dict-skeleton')).toHaveLength(1)
    expect(wrapper.findAll('.stub-el-tag')).toHaveLength(0)
    expect(wrapper.text()).not.toContain('INDEXED')

    await Promise.resolve()
    resolveFetch([
      {
        dictCode: 'cold_status',
        label: '已索引',
        value: 'INDEXED',
        tagType: 'success',
        cssClass: '',
        isDefault: false,
        sortOrder: 1
      }
    ])
    await new Promise((r) => setTimeout(r, 0))
    await nextTick()

    expect(wrapper.findAll('.biz-dict-skeleton')).toHaveLength(0)
    expect(wrapper.find('.stub-el-tag').text()).toBe('已索引')
    expect(wrapper.find('.stub-el-tag').attributes('data-type')).toBe('success')
  })

  it('falls back to raw value when cold dictionary request fails', async () => {
    vi.mocked(dictApi.getActiveData).mockRejectedValueOnce(new Error('network error'))

    const { StubElTag } = createTrackingElTag()
    const wrapper = mount(BizDictTag, {
      props: {
        code: 'broken_status',
        value: 'RAW_CODE'
      },
      global: {
        stubs: {
          'el-tag': StubElTag
        }
      }
    })

    await new Promise((r) => setTimeout(r, 0))
    await nextTick()

    expect(wrapper.findAll('.biz-dict-skeleton')).toHaveLength(0)
    expect(wrapper.find('.stub-el-tag').text()).toBe('RAW_CODE')
  })
})
