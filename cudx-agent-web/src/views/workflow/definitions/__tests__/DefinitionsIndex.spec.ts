import { flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '@/locales/zh-CN'
import DefinitionsIndex from '../Index.vue'
import type { WorkflowDefinition } from '@/api/workflow'

const { publishDefinitionMock, pageDefinitionsMock, reloadMock, successMock } = vi.hoisted(() => ({
  publishDefinitionMock: vi.fn(),
  pageDefinitionsMock: vi.fn(),
  reloadMock: vi.fn(),
  successMock: vi.fn()
}))

vi.mock('@/api/dict', () => ({
  dictApi: {
    getActiveData: vi.fn().mockResolvedValue([]),
    batchGetActiveData: vi.fn().mockResolvedValue({})
  }
}))

vi.mock('@/api/workflow', () => ({
  workflowApi: {
    pageDefinitions: pageDefinitionsMock,
    publishDefinition: publishDefinitionMock,
    toggleDefinitionStatus: vi.fn(),
    deleteDefinition: vi.fn()
  }
}))

vi.mock('element-plus', async () => {
  const actual = await vi.importActual<typeof import('element-plus')>('element-plus')
  const elMessageFn = Object.assign(vi.fn(), {
    success: successMock,
    warning: vi.fn(),
    error: vi.fn()
  })
  return {
    ...actual,
    ElMessage: elMessageFn
  }
})

const sampleRow = {
  id: 'def-1',
  flowCode: 'demo',
  flowName: '演示流程',
  category: 'APPROVAL',
  currentVersion: 1,
  status: 'PUBLISHED',
  updatedAt: '2026-01-01T00:00:01Z'
} as unknown as WorkflowDefinition

function mountIndex() {
  const i18n = createI18n({
    legacy: false,
    locale: 'zh-CN',
    messages: { 'zh-CN': zhCN }
  })
  return mount(DefinitionsIndex, {
    global: {
      plugins: [createPinia(), i18n],
      stubs: {
        CudxPage: { template: '<div><slot name="actions" /><slot /></div>' },
        CudxTable: {
          name: 'CudxTable',
          setup(_props: unknown, { expose }: { expose: (exposed: Record<string, unknown>) => void }) {
            expose({ reload: reloadMock, removeAndReload: reloadMock, loading: false })
            return {}
          },
          template: '<div><slot /></div>'
        },
        ElTableColumn: {
          props: ['label'],
          setup() {
            return { row: sampleRow }
          },
          template: '<div><slot :row="row" /></div>'
        },
        AuthPermission: { props: ['perm'], template: '<slot />' },
        CudxLinkButton: {
          emits: ['click'],
          template: '<button @click="$emit(\'click\')"><slot /></button>'
        },
        ElButton: {
          emits: ['click'],
          template: '<button @click="$emit(\'click\')"><slot /></button>'
        },
        ElInput: { template: '<input />' },
        BizDictSelect: { template: '<div />' },
        BizDictTag: { template: '<span />' },
        DefinitionForm: { template: '<div />' },
        DesignerDrawer: { template: '<div />' }
      }
    }
  })
}

describe('DefinitionsIndex 列表发布修订校验 (WF-37)', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('列表点击发布时携带 row.updatedAt，遇到 409 冲突后自动刷新列表', async () => {
    publishDefinitionMock.mockRejectedValueOnce({
      code: 409,
      messageCode: 'workflow.definition.draft_conflict',
      message: '流程草稿已被其他成员更新'
    })

    const wrapper = mountIndex()
    const publishBtn = wrapper.findAll('button').find((b) => b.text().trim() === '发布')
    expect(publishBtn).toBeDefined()

    await publishBtn!.trigger('click')
    await flushPromises()

    expect(publishDefinitionMock).toHaveBeenCalledWith('def-1', {
      expectedUpdatedAt: '2026-01-01T00:00:01Z'
    })
    expect(reloadMock).toHaveBeenCalledTimes(1)
  })
})
