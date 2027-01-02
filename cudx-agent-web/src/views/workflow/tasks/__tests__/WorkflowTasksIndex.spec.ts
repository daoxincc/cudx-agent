import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, KeepAlive, nextTick, reactive, ref } from 'vue'
import { createPinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { i18n } from '@/locales'
import WorkflowTasksIndex from '../Index.vue'

vi.mock('@/api/dict', () => ({
  dictApi: {
    getActiveData: vi.fn().mockResolvedValue([]),
    batchGetActiveData: vi.fn().mockResolvedValue({})
  }
}))

const mockRoute = reactive<{ query: Record<string, any> }>({
  query: {}
})

vi.mock('vue-router', async (importOriginal) => {
  const actual = await importOriginal<typeof import('vue-router')>()
  return {
    ...actual,
    useRoute: () => mockRoute
  }
})

vi.mock('@/api/workflow', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/workflow')>()
  return {
    ...actual,
    workflowApi: {
      ...actual.workflowApi,
      pageMyTasks: vi.fn().mockResolvedValue({ records: [], total: 0 }),
      pageMyStarted: vi.fn().mockResolvedValue({ records: [], total: 0 }),
      pageMyCc: vi.fn().mockResolvedValue({ records: [], total: 0 })
    }
  }
})

describe('WorkflowTasksIndex (WF-14)', () => {
  const reloadSpy = vi.fn()

  beforeEach(() => {
    i18n.global.locale.value = 'zh-CN'
    mockRoute.query = {}
    reloadSpy.mockClear()
  })

  function createStubs() {
    return {
      CudxPage: { template: '<div><slot /><slot name="actions" /></div>' },
      CudxTable: {
        methods: { reload: reloadSpy },
        template: '<div class="cudx-table"><slot /></div>'
      },
      BizDictTag: { template: '<span />' },
      InstanceDetailDrawer: { template: '<div />' },
      'el-tabs': {
        props: ['modelValue'],
        emits: ['update:modelValue'],
        template: '<div class="el-tabs" :data-active-tab="modelValue"><slot /></div>'
      },
      'el-tab-pane': { props: ['name', 'label'], template: '<div><slot /></div>' },
      'el-input': { template: '<input />' },
      'el-button': { template: '<button><slot /></button>' },
      'el-table-column': { template: '<div />' },
      'el-tag': { template: '<span />' }
    }
  }

  function mountTasks() {
    return mount(WorkflowTasksIndex, {
      global: { plugins: [createPinia(), i18n], stubs: createStubs() }
    })
  }

  function mountKeepAliveTasks() {
    const showTasks = ref(true)
    const Host = defineComponent({
      setup() {
        return () => h(KeepAlive, null, showTasks.value ? [h(WorkflowTasksIndex)] : [])
      }
    })
    const wrapper = mount(Host, {
      global: { plugins: [createPinia(), i18n], stubs: createStubs() }
    })
    return { wrapper, showTasks }
  }

  it('activates STARTED tab on first entry when query.tab=STARTED', async () => {
    mockRoute.query = { tab: 'STARTED' }
    const wrapper = mountTasks()
    await flushPromises()

    expect(wrapper.find('.el-tabs').attributes('data-active-tab')).toBe('STARTED')
    wrapper.unmount()
  })

  it('switches to STARTED and reloads when reactivated from keep-alive cache with query.tab=STARTED', async () => {
    mockRoute.query = {}
    const { wrapper, showTasks } = mountKeepAliveTasks()
    await flushPromises()
    expect(wrapper.find('.el-tabs').attributes('data-active-tab')).toBe('TODO')

    // 离开页面进入 keep-alive 缓存，再带着 tab=STARTED 返回激活
    showTasks.value = false
    await nextTick()
    mockRoute.query = { tab: 'STARTED' }
    showTasks.value = true
    await nextTick()
    await flushPromises()

    expect(wrapper.find('.el-tabs').attributes('data-active-tab')).toBe('STARTED')
    expect(reloadSpy).toHaveBeenCalled()
    wrapper.unmount()
  })
})
