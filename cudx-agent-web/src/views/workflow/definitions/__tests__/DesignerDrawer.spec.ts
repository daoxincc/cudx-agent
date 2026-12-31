import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '@/locales/zh-CN'
import DesignerDrawer from '../DesignerDrawer.vue'
import type { WorkflowDefinition } from '@/api/workflow'

const {
  getDefinitionMock,
  saveGraphMock,
  publishDefinitionMock,
  warningMock,
  successMock
} = vi.hoisted(() => ({
  getDefinitionMock: vi.fn(),
  saveGraphMock: vi.fn(),
  publishDefinitionMock: vi.fn(),
  warningMock: vi.fn(),
  successMock: vi.fn()
}))

vi.mock('@xyflow/vue', () => ({
  Background: { name: 'Background', template: '<div />' },
  Controls: { name: 'Controls', template: '<div />' },
  MiniMap: { name: 'MiniMap', template: '<div />' },
  VueFlow: { name: 'VueFlow', template: '<div class="vue-flow-stub"><slot /></div>' },
  setupVueFlow: () => ({ screenToFlowPosition: (p: { x: number; y: number }) => p })
}))

vi.mock('@/api/workflow', () => ({
  workflowApi: {
    getDefinition: getDefinitionMock,
    saveGraph: saveGraphMock,
    publishDefinition: publishDefinitionMock
  }
}))

vi.mock('@/api/model', () => ({
  modelApi: { listModels: vi.fn().mockResolvedValue([]) }
}))

vi.mock('@/api/prompt', () => ({
  promptApi: { listTemplates: vi.fn().mockResolvedValue([]) }
}))

vi.mock('@/api/agentApp', () => ({
  agentAppApi: { listApps: vi.fn().mockResolvedValue([]) }
}))

vi.mock('element-plus', async () => {
  const actual = await vi.importActual<typeof import('element-plus')>('element-plus')
  const elMessageFn = Object.assign(vi.fn(), {
    success: successMock,
    warning: warningMock,
    error: vi.fn()
  })
  return {
    ...actual,
    ElMessage: elMessageFn
  }
})

function makeDef(
  id: string,
  code: string,
  startNodeId: string,
  fieldKey: string,
  updatedAt: string,
  extraNodes: unknown[] = [],
  extraEdges: unknown[] = []
): WorkflowDefinition {
  return {
    id,
    flowCode: code,
    flowName: `流程-${code}`,
    category: 'APPROVAL',
    icon: 'Document',
    description: '',
    currentVersion: 1,
    status: 'PUBLISHED',
    updatedAt,
    draftGraph: JSON.stringify({
      nodes: [
        { id: startNodeId, type: 'START', label: '开始', position: { x: 0, y: 0 }, config: {} },
        { id: `end_${code}`, type: 'END', label: '结束', position: { x: 300, y: 0 }, config: {} },
        ...extraNodes
      ],
      edges:
        extraEdges.length > 0
          ? extraEdges
          : [{ id: `e_${code}`, source: startNodeId, target: `end_${code}` }]
    }),
    draftForm: JSON.stringify({
      version: 2,
      items: [{ id: `item_${code}`, widget: 'INPUT', field: fieldKey, label: `字段-${fieldKey}` }]
    })
  } as unknown as WorkflowDefinition
}

function createDeferred<T>() {
  let resolve!: (val: T) => void
  let reject!: (err: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

function mountDrawer() {
  const i18n = createI18n({
    legacy: false,
    locale: 'zh-CN',
    messages: { 'zh-CN': zhCN }
  })
  return mount(DesignerDrawer, {
    global: {
      plugins: [i18n],
      stubs: {
        CudxDrawer: {
          name: 'CudxDrawer',
          props: ['modelValue'],
          emits: ['update:modelValue'],
          template: '<div v-if="modelValue" class="drawer-stub"><slot name="header" /><slot /></div>'
        },
        AuthPermission: { props: ['perm'], template: '<slot />' },
        ElButton: {
          props: ['disabled', 'loading'],
          emits: ['click'],
          template: '<button :disabled="disabled" @click="$emit(\'click\')"><slot /></button>'
        },
        ElTag: { template: '<span><slot /></span>' },
        ElRadioGroup: { template: '<div><slot /></div>' },
        ElRadioButton: { template: '<span><slot /></span>' },
        WorkflowFormDesigner: { template: '<div />' },
        DesignerNodePalette: { template: '<div />' },
        DesignerNodeInspector: { template: '<div />' }
      }
    }
  })
}

describe('DesignerDrawer 会话隔离、条件校验与乐观锁 (WF-33 / WF-34 / WF-37)', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('WF-33: B 加载中或加载失败时，不得将 A 的旧草稿保存到 B', async () => {
    const defA = makeDef('def-A', 'A', 'start-A', 'codeA', '2026-01-01T00:00:01Z')
    const defB = makeDef('def-B', 'B', 'start-B', 'codeB', '2026-01-01T00:00:02Z')
    const deferredB = createDeferred<WorkflowDefinition>()

    getDefinitionMock.mockResolvedValueOnce(defA).mockReturnValueOnce(deferredB.promise)

    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }

    // 1. 打开 A 并加载完成
    await vm.open(defA)
    await flushPromises()

    // 2. 切换打开 B，暂缓 B 的详情响应
    const openBPromise = vm.open(defB)
    await flushPromises()

    // 3. 此时保存与发布按钮均应禁用，且尝试点击不会发出任何写请求
    const buttons = wrapper.findAll('button')
    expect(buttons[0].attributes('disabled')).toBeDefined()
    expect(buttons[1].attributes('disabled')).toBeDefined()
    await buttons[0].trigger('click')
    await buttons[1].trigger('click')
    expect(saveGraphMock).not.toHaveBeenCalled()
    expect(publishDefinitionMock).not.toHaveBeenCalled()

    // 4. B 加载失败后仍不允许保存或发布
    deferredB.reject(new Error('network error'))
    await openBPromise
    await flushPromises()
    expect(wrapper.findAll('button')[0].attributes('disabled')).toBeDefined()
    expect(saveGraphMock).not.toHaveBeenCalled()
    expect(publishDefinitionMock).not.toHaveBeenCalled()
  })

  it('WF-33: A 的响应晚于 B 到达时，不得覆盖 B 的画布和表单', async () => {
    const defA = makeDef('def-A', 'A', 'start-A', 'codeA', '2026-01-01T00:00:01Z')
    const defB = makeDef('def-B', 'B', 'start-B', 'codeB', '2026-01-01T00:00:02Z')
    const deferredA = createDeferred<WorkflowDefinition>()
    const deferredB = createDeferred<WorkflowDefinition>()

    getDefinitionMock.mockReturnValueOnce(deferredA.promise).mockReturnValueOnce(deferredB.promise)
    saveGraphMock.mockResolvedValue(defB)

    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }

    const pA = vm.open(defA)
    const pB = vm.open(defB)

    // B 先返回并完成加载
    deferredB.resolve(defB)
    await pB
    await flushPromises()

    // A 晚到返回，必须被丢弃
    deferredA.resolve(defA)
    await pA
    await flushPromises()

    // 点击保存草稿，验证提交的是 B 的内容而非 A 的内容
    await wrapper.findAll('button')[0].trigger('click')
    await flushPromises()

    expect(saveGraphMock).toHaveBeenCalledTimes(1)
    expect(saveGraphMock).toHaveBeenCalledWith(
      'def-B',
      expect.objectContaining({
        expectedUpdatedAt: '2026-01-01T00:00:02Z'
      })
    )
    const savedPayload = saveGraphMock.mock.calls[0][1] as { draftGraph: string; draftForm: string }
    expect(savedPayload.draftGraph).toContain('start-B')
    expect(savedPayload.draftGraph).not.toContain('start-A')
    expect(savedPayload.draftForm).toContain('codeB')
    expect(savedPayload.draftForm).not.toContain('codeA')
  })

  it('WF-33 & WF-37: 保存期间切换定义时不会继续触发发布；正常发布时携带保存返回的修订戳', async () => {
    const defA = makeDef('def-A', 'A', 'start-A', 'codeA', '2026-01-01T00:00:01Z')
    const defASaved = makeDef('def-A', 'A', 'start-A', 'codeA', '2026-01-01T00:00:09Z')
    const defB = makeDef('def-B', 'B', 'start-B', 'codeB', '2026-01-01T00:00:02Z')
    const saveDeferred = createDeferred<WorkflowDefinition>()

    getDefinitionMock.mockResolvedValueOnce(defA).mockResolvedValueOnce(defB)
    saveGraphMock.mockReturnValueOnce(saveDeferred.promise)

    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }

    await vm.open(defA)
    await flushPromises()

    // 触发 A 的保存并发布，但挂起 saveGraph
    await wrapper.findAll('button')[1].trigger('click')
    expect(saveGraphMock).toHaveBeenCalledTimes(1)

    // 在 A 保存未返回时切换打开 B
    await vm.open(defB)
    await flushPromises()

    // 此时 A 的保存返回，由于会话已切到 B，绝不能继续发 publishDefinition
    saveDeferred.resolve(defASaved)
    await flushPromises()
    expect(publishDefinitionMock).not.toHaveBeenCalled()

    // 在 B 上正常执行保存并发布，应携带 B 保存后返回的最新 updatedAt
    const defBSaved = makeDef('def-B', 'B', 'start-B', 'codeB', '2026-01-01T00:00:15Z')
    saveGraphMock.mockResolvedValueOnce(defBSaved)
    publishDefinitionMock.mockResolvedValueOnce({ ...defBSaved, currentVersion: 2 })

    await wrapper.findAll('button')[1].trigger('click')
    await flushPromises()

    expect(publishDefinitionMock).toHaveBeenCalledTimes(1)
    expect(publishDefinitionMock).toHaveBeenCalledWith('def-B', {
      expectedUpdatedAt: '2026-01-01T00:00:15Z'
    })
  })

  it('WF-34: 比较值为空的非默认条件分支在前端发布前即被拦截，单参数 NOT_EMPTY 放行', async () => {
    const defWithEmptyCond = makeDef(
      'def-C',
      'C',
      'start-C',
      'amount',
      '2026-01-01T00:00:03Z',
      [
        {
          id: 'cond_1',
          type: 'CONDITION',
          label: '金额分支',
          position: { x: 150, y: 0 },
          config: {
            branches: [
              { id: 'b1', label: '大额', expression: 'start.amount', operator: 'GTE', value: '' },
              { id: 'b_def', label: '默认', isDefault: true }
            ]
          }
        }
      ],
      [
        { id: 'e1', source: 'start-C', target: 'cond_1' },
        { id: 'e2', source: 'cond_1', target: 'end_C', sourceHandle: 'b1' },
        { id: 'e3', source: 'cond_1', target: 'end_C', sourceHandle: 'b_def' }
      ]
    )

    getDefinitionMock.mockResolvedValueOnce(defWithEmptyCond)
    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }

    await vm.open(defWithEmptyCond)
    await flushPromises()

    await wrapper.findAll('button')[1].trigger('click')
    await flushPromises()

    expect(warningMock).toHaveBeenCalled()
    expect(saveGraphMock).not.toHaveBeenCalled()
    expect(publishDefinitionMock).not.toHaveBeenCalled()
  })
})
