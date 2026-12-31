import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { ApiError } from '@/utils/http'
import { i18n } from '@/locales'
import InstanceDetailDrawer from '../InstanceDetailDrawer.vue'
import { workflowApi, type WorkflowInstanceDetail, type WorkflowTask } from '@/api/workflow'

vi.mock('@/api/workflow', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/workflow')>()
  return {
    ...actual,
    workflowApi: {
      ...actual.workflowApi,
      getInstanceDetail: vi.fn(),
      listInstanceListenerLogs: vi.fn(),
      handleTask: vi.fn()
    }
  }
})

vi.mock('@/utils/http', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/utils/http')>()
  return {
    ...actual,
    showApiError: vi.fn()
  }
})

function createDeferred<T>() {
  let resolve!: (val: T) => void
  let reject!: (err: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

function makeTask(id: string, instanceId: string, title: string): WorkflowTask {
  return {
    id,
    instanceId,
    nodeExecutionId: `exec-${id}`,
    flowName: '采购审批',
    instanceTitle: title,
    starterName: '张三',
    nodeId: 'approve_1',
    nodeName: '部门审批',
    assigneeId: 'u-approver',
    assigneeName: '李四',
    approvalMode: 'ANY',
    sequenceOrder: 1,
    status: 'PENDING',
    comment: '',
    createdAt: '2026-12-31T08:00:00Z'
  }
}

function makeDetail(task: WorkflowTask, amount: number): WorkflowInstanceDetail {
  return {
    instance: {
      id: task.instanceId,
      definitionId: 'def-1',
      version: 1,
      flowCode: 'purchase',
      flowName: task.flowName,
      title: task.instanceTitle,
      bizKey: '',
      starterId: 'u-starter',
      starterName: task.starterName,
      status: 'WAITING_HUMAN',
      currentNodeIds: '["approve_1"]',
      formData: JSON.stringify({ amount }),
      startedAt: '2026-12-31T08:00:00Z',
      updatedAt: '2026-12-31T08:00:00Z'
    },
    graphJson: JSON.stringify({
      nodes: [
        { id: 'start', type: 'START', label: '开始', position: { x: 0, y: 0 }, config: {} },
        { id: 'approve_1', type: 'APPROVAL', label: '部门审批', position: { x: 100, y: 0 }, config: {} }
      ],
      edges: [{ id: 'e1', source: 'start', target: 'approve_1' }]
    }),
    formSchema: JSON.stringify({
      version: 2,
      items: [{ field: 'amount', label: '金额', widget: 'NUMBER' }]
    }),
    fieldPermissions: { amount: 'EDIT' },
    executions: [
      {
        id: task.nodeExecutionId,
        instanceId: task.instanceId,
        nodeId: 'approve_1',
        nodeName: '部门审批',
        nodeType: 'APPROVAL',
        status: 'WAITING',
        inputData: '{}',
        outputData: '{}',
        tokenUsage: '{}',
        durationMs: 0,
        startedAt: '2026-12-31T08:00:00Z'
      }
    ],
    tasks: [task]
  }
}

function mountDrawer() {
  return mount(InstanceDetailDrawer, {
    props: { showExecutionJson: true },
    global: {
      plugins: [i18n],
      directives: { loading: () => {} },
      stubs: {
        CudxDrawer: {
          props: ['modelValue', 'title'],
          template:
            '<div class="cudx-drawer" v-if="modelValue"><div class="drawer-title">{{ title }}</div><slot /><div class="drawer-footer"><slot name="footer" /></div></div>'
        },
        AuthPermission: { template: '<div><slot /></div>' },
        WorkflowFormRenderer: {
          props: ['modelValue'],
          methods: { validate: () => Promise.resolve(true) },
          template: '<div class="form-renderer">{{ JSON.stringify(modelValue) }}</div>'
        },
        WorkflowStatusGraph: { template: '<div class="status-graph" />' },
        InstanceExecutionTimeline: { template: '<div class="timeline" />' },
        InstanceListenerLogs: {
          props: ['logs'],
          template: '<div class="listener-logs">{{ logs.map((l) => l.id).join(",") }}</div>'
        },
        TaskAdvancedActionDialog: {
          props: ['returnableNodes'],
          template: '<div class="advanced-dialog">{{ returnableNodes.map((item) => item.nodeId).join(",") }}</div>'
        },
        'el-descriptions': { template: '<div><slot /></div>' },
        'el-descriptions-item': { template: '<div><slot /></div>' },
        'el-tag': { template: '<span><slot /></span>' },
        'el-empty': { template: '<div />' },
        'el-input': { template: '<textarea />' },
        'el-alert': {
          props: ['title', 'description'],
          template: '<div class="el-alert">{{ title }} {{ description }}</div>'
        },
        'el-button': {
          props: ['disabled', 'loading'],
          emits: ['click'],
          template: '<button :disabled="disabled" @click="$emit(\'click\')"><slot /></button>'
        }
      }
    }
  })
}

describe('InstanceDetailDrawer (WF-02 & WF-04)', () => {
  beforeEach(() => {
    i18n.global.locale.value = 'zh-CN'
    vi.clearAllMocks()
  })

  it.each(['PREVIOUS', 'USER_SELECT'])('退回策略 %s 不展示并行兄弟和无法重新汇聚的分支', async (strategy) => {
    const task = makeTask('task-return', 'inst-return', '退回复核')
    const detail = makeDetail(task, 100)
    detail.graphJson = JSON.stringify({
      nodes: [
        { id: 'start', type: 'START' },
        { id: 'head', type: 'APPROVAL' },
        { id: 'fork', type: 'PARALLEL', config: { mode: 'FORK' } },
        { id: 'sibling', type: 'APPROVAL' },
        { id: 'branch', type: 'APPROVAL' },
        { id: task.nodeId, type: 'APPROVAL', config: { rejectStrategy: strategy } },
        { id: 'join', type: 'PARALLEL', config: { mode: 'JOIN', joinStrategy: 'ALL' } }
      ],
      edges: [
        ['start', 'head'], ['head', 'fork'], ['fork', 'sibling'], ['fork', 'branch'],
        ['branch', task.nodeId], ['sibling', 'join'], [task.nodeId, 'join']
      ].map(([source, target]) => ({ source, target }))
    })
    const current = detail.executions[0]!
    detail.executions.unshift(...['head', 'branch', 'sibling'].map((nodeId) => ({
      ...current, nodeId, id: nodeId, status: 'COMPLETED' as const
    })))
    vi.mocked(workflowApi.getInstanceDetail).mockResolvedValue(detail)
    vi.mocked(workflowApi.listInstanceListenerLogs).mockResolvedValue([])
    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as { open: (id: string, task?: WorkflowTask) => Promise<void> }
    await vm.open(task.instanceId, task)
    await flushPromises()
    expect(wrapper.get('.advanced-dialog').text()).toBe('head')
    wrapper.unmount()
  })

  it('ignores out-of-order detail and listener log responses and submits only the active task B (WF-02)', async () => {
    const taskA = makeTask('task-A', 'inst-A', '采购单 A')
    const taskB = makeTask('task-B', 'inst-B', '采购单 B')
    const detailDeferredA = createDeferred<WorkflowInstanceDetail>()
    const detailDeferredB = createDeferred<WorkflowInstanceDetail>()
    const logDeferredA = createDeferred<any[]>()
    const logDeferredB = createDeferred<any[]>()

    vi.mocked(workflowApi.getInstanceDetail).mockImplementation((instanceId: string) =>
      instanceId === 'inst-A' ? detailDeferredA.promise : detailDeferredB.promise
    )
    vi.mocked(workflowApi.listInstanceListenerLogs).mockImplementation((instanceId: string) =>
      instanceId === 'inst-A' ? logDeferredA.promise : logDeferredB.promise
    )
    vi.mocked(workflowApi.handleTask).mockResolvedValue({
      id: 'inst-B',
      status: 'COMPLETED',
      currentNodeIds: '[]',
      updatedAt: '2026-12-31T08:05:00Z'
    })

    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as { open: (id: string, task?: WorkflowTask) => Promise<void> }

    // 打开 A，随后立即切换到 B
    const openA = vm.open('inst-A', taskA)
    const openB = vm.open('inst-B', taskB)

    // B 先返回，随后 A 乱序晚到
    detailDeferredB.resolve(makeDetail(taskB, 200))
    logDeferredB.resolve([{ id: 'log-B' }])
    await flushPromises()

    detailDeferredA.resolve(makeDetail(taskA, 100))
    logDeferredA.resolve([{ id: 'log-A' }])
    await Promise.all([openA, openB])
    await flushPromises()

    // 页面标题、表单与监听日志均必须保持为 B，不被迟到的 A 覆盖
    expect(wrapper.find('.drawer-title').text()).toBe('采购单 B')
    expect(wrapper.find('.form-renderer').text()).toContain('200')
    expect(wrapper.find('.form-renderer').text()).not.toContain('100')
    expect(wrapper.find('.listener-logs').text()).toBe('log-B')

    // 点击同意按钮，提交的 taskId 属于 B；因未修改表单字段，不回传未改动的 amount
    const approveBtn = wrapper.findAll('button').find((b) => b.text().includes('同意'))
    expect(approveBtn).toBeDefined()
    await approveBtn!.trigger('click')
    await flushPromises()

    expect(workflowApi.handleTask).toHaveBeenCalledTimes(1)
    expect(workflowApi.handleTask).toHaveBeenCalledWith(
      'task-B',
      expect.objectContaining({
        action: 'APPROVE',
        formData: undefined,
        baseFormData: undefined
      })
    )
    wrapper.unmount()
  })

  it('disables approval actions while loading or after load failure, and enables them after retry succeeds (WF-04)', async () => {
    const task = makeTask('task-1', 'inst-1', '报销单 1')
    const firstDeferred = createDeferred<WorkflowInstanceDetail>()
    vi.mocked(workflowApi.getInstanceDetail)
      .mockReturnValueOnce(firstDeferred.promise)
      .mockResolvedValueOnce(makeDetail(task, 500))
    vi.mocked(workflowApi.listInstanceListenerLogs).mockResolvedValue([])
    vi.mocked(workflowApi.handleTask).mockResolvedValue({
      id: 'inst-1',
      status: 'COMPLETED',
      currentNodeIds: '[]',
      updatedAt: '2026-12-31T08:05:00Z'
    })

    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as { open: (id: string, t?: WorkflowTask) => Promise<void> }

    const openPromise = vm.open('inst-1', task)
    await flushPromises()

    // 1. 加载未完成时，不渲染审批页脚按钮
    expect(wrapper.findAll('button').find((b) => b.text().includes('同意'))).toBeUndefined()
    expect(workflowApi.handleTask).not.toHaveBeenCalled()

    // 2. 加载失败时，展示错误提示与重试按钮，仍不渲染审批按钮
    firstDeferred.reject(new Error('network error'))
    await openPromise
    await flushPromises()
    expect(wrapper.find('.el-alert').exists()).toBe(true)
    expect(wrapper.findAll('button').find((b) => b.text().includes('同意'))).toBeUndefined()
    expect(workflowApi.handleTask).not.toHaveBeenCalled()

    // 3. 点击重新加载成功后，审批按钮可用并可正常提交
    const retryBtn = wrapper.findAll('button').find((b) => b.text().includes('重新加载'))
    expect(retryBtn).toBeDefined()
    await retryBtn!.trigger('click')
    await flushPromises()

    const approveBtn = wrapper.findAll('button').find((b) => b.text().includes('同意'))
    expect(approveBtn).toBeDefined()
    await approveBtn!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenCalledTimes(1)
    expect(workflowApi.handleTask).toHaveBeenCalledWith('task-1', expect.objectContaining({ action: 'APPROVE' }))
    wrapper.unmount()
  })

  it('does not close the newly opened task B drawer when previous approval A completes later (WF-09)', async () => {
    const taskA = makeTask('task-A', 'inst-A', '采购单 A')
    const taskB = makeTask('task-B', 'inst-B', '采购单 B')
    const approveDeferredA = createDeferred<any>()

    vi.mocked(workflowApi.getInstanceDetail).mockImplementation((instanceId: string) =>
      Promise.resolve(instanceId === 'inst-A' ? makeDetail(taskA, 100) : makeDetail(taskB, 200))
    )
    vi.mocked(workflowApi.listInstanceListenerLogs).mockResolvedValue([])
    vi.mocked(workflowApi.handleTask).mockReturnValueOnce(approveDeferredA.promise)

    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as { open: (id: string, task?: WorkflowTask) => Promise<void> }

    // 打开 A 并点击同意（请求暂缓返回）
    await vm.open('inst-A', taskA)
    await flushPromises()
    const approveBtnA = wrapper.findAll('button').find((b) => b.text().includes('同意'))!
    await approveBtnA.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenCalledWith('task-A', expect.objectContaining({ action: 'APPROVE' }))

    // 在 A 尚未返回时切换到 B，确认标题为 B 且 B 的同意按钮可用
    await vm.open('inst-B', taskB)
    await flushPromises()
    expect(wrapper.find('.drawer-title').text()).toBe('采购单 B')
    expect(wrapper.findAll('button').find((b) => b.text().includes('同意'))!.attributes('disabled')).toBeUndefined()

    // 让 A 成功返回：应触发 handled 刷新列表，但不能关闭 B 抽屉
    approveDeferredA.resolve({
      id: 'inst-A',
      status: 'COMPLETED',
      currentNodeIds: '[]',
      updatedAt: '2026-12-31T08:05:00Z'
    })
    await flushPromises()

    expect(wrapper.emitted('handled')?.length).toBe(1)
    expect(wrapper.find('.cudx-drawer').exists()).toBe(true)
    expect(wrapper.find('.drawer-title').text()).toBe('采购单 B')
    expect(wrapper.findAll('button').find((b) => b.text().includes('同意'))!.attributes('disabled')).toBeUndefined()

    wrapper.unmount()
  })

  it('omits unchanged fields, preserves high-precision decimals, and surfaces 409 field conflict (WF-16 & WF-17)', async () => {
    const task = makeTask('task-hp', 'inst-hp', '高精度审批单')
    const hpDetail: WorkflowInstanceDetail = {
      ...makeDetail(task, 0),
      instance: {
        ...makeDetail(task, 0).instance,
        // 原始 JSON 中的高精度小数（JS Number 会将其舍入为 100）
        formData: '{"amount":99.999999999999999,"remark":"原备注"}'
      },
      formSchema: JSON.stringify({
        version: 2,
        items: [
          { field: 'amount', label: '金额', widget: 'NUMBER' },
          { field: 'remark', label: '备注', widget: 'INPUT' }
        ]
      }),
      fieldPermissions: { amount: 'EDIT', remark: 'EDIT' }
    }

    vi.mocked(workflowApi.getInstanceDetail).mockResolvedValue(hpDetail)
    vi.mocked(workflowApi.listInstanceListenerLogs).mockResolvedValue([])
    vi.mocked(workflowApi.handleTask)
      .mockResolvedValueOnce({
        id: 'inst-hp',
        status: 'WAITING_HUMAN',
        currentNodeIds: '["approve_1"]',
        updatedAt: '2026-12-31T08:05:00Z'
      })
      .mockResolvedValueOnce({
        id: 'inst-hp',
        status: 'WAITING_HUMAN',
        currentNodeIds: '["approve_1"]',
        updatedAt: '2026-12-31T08:06:00Z'
      })
      .mockRejectedValueOnce(
        new ApiError(
          '字段「金额」已被其他审批人修改，请刷新详情核对最新内容后再提交',
          409,
          409,
          'BUSINESS',
          undefined,
          undefined,
          'workflow.form.field_concurrent_conflict'
        )
      )

    const wrapper = mountDrawer()
    const vm = wrapper.vm as unknown as {
      open: (id: string, t?: WorkflowTask) => Promise<void>
      editableFormData: Record<string, unknown>
    }

    // 1. 打开后高精度金额以精确十进制字符串保留，未被舍入为 100；直接同意不回传 amount
    await vm.open('inst-hp', task)
    await flushPromises()
    expect(wrapper.find('.form-renderer').text()).toContain('99.999999999999999')
    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      1,
      'task-hp',
      expect.objectContaining({ action: 'APPROVE', formData: undefined, baseFormData: undefined })
    )

    // 2. 重开后只修改 remark，仅回传 remark 与 baseFormData.remark，不回传未改动的 amount
    await vm.open('inst-hp', task)
    await flushPromises()
    ;(wrapper.findComponent({ ref: 'formRendererRef' }).props('modelValue') as Record<string, unknown>).remark =
      '仅改备注'
    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      2,
      'task-hp',
      expect.objectContaining({
        action: 'APPROVE',
        formData: { remark: '仅改备注' },
        baseFormData: { remark: '原备注' }
      })
    )

    // 3. 主动修改高精度金额末位，收到 409 并发冲突后保持抽屉打开并展示刷新提示
    await vm.open('inst-hp', task)
    await flushPromises()
    ;(wrapper.findComponent({ ref: 'formRendererRef' }).props('modelValue') as Record<string, unknown>).amount =
      '99.999999999999998'
    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      3,
      'task-hp',
      expect.objectContaining({
        action: 'APPROVE',
        formData: { amount: '99.999999999999998' },
        baseFormData: { amount: '99.999999999999999' }
      })
    )
    expect(wrapper.find('.cudx-drawer').exists()).toBe(true)
    expect(wrapper.findAll('button').find((b) => b.text().includes('刷新最新详情'))).toBeDefined()

    wrapper.unmount()
  })

  it('preserves high-precision decimals and first-time switch null baseline with real WorkflowFormRenderer and Element Plus (WF-17 & WF-21)', async () => {
    const task = makeTask('task-real', 'inst-real', '真实控件审批单')
    const realDetail: WorkflowInstanceDetail = {
      ...makeDetail(task, 0),
      instance: {
        ...makeDetail(task, 0).instance,
        formData: '{"amount":99.999999999999999,"remark":"原备注"}'
      },
      formSchema: JSON.stringify({
        version: 2,
        items: [
          { id: 'f_amount', field: 'amount', label: '金额', widget: 'NUMBER' },
          { id: 'f_remark', field: 'remark', label: '备注', widget: 'INPUT' },
          { id: 'f_flag', field: 'flag', label: '加急开关', widget: 'SWITCH' }
        ]
      }),
      fieldPermissions: { amount: 'EDIT', remark: 'EDIT', flag: 'EDIT' }
    }

    vi.mocked(workflowApi.getInstanceDetail).mockResolvedValue(realDetail)
    vi.mocked(workflowApi.listInstanceListenerLogs).mockResolvedValue([])
    vi.mocked(workflowApi.handleTask).mockResolvedValue({
      id: 'inst-real',
      status: 'WAITING_HUMAN',
      currentNodeIds: '["approve_1"]',
      updatedAt: '2026-12-31T08:10:00Z'
    })

    const wrapper = mount(InstanceDetailDrawer, {
      props: { showExecutionJson: false },
      global: {
        plugins: [i18n, ElementPlus],
        stubs: {
          CudxDrawer: {
            props: ['modelValue', 'title'],
            template:
              '<div class="cudx-drawer" v-if="modelValue"><div class="drawer-title">{{ title }}</div><slot /><div class="drawer-footer"><slot name="footer" /></div></div>'
          },
          AuthPermission: { template: '<div><slot /></div>' },
          WorkflowStatusGraph: { template: '<div />' },
          InstanceExecutionTimeline: { template: '<div />' },
          InstanceListenerLogs: { template: '<div />' },
          TaskAdvancedActionDialog: { template: '<div />' }
        }
      }
    })
    const vm = wrapper.vm as unknown as { open: (id: string, t?: WorkflowTask) => Promise<void> }

    // 1. 挂载真实表单控件：金额输入框必须显示原始精确值 99.999999999999999，直接同意不回传任何表单字段
    await vm.open('inst-real', task)
    await flushPromises()
    const inputs = wrapper.findAll('input')
    const amountInput = inputs.find((el) => (el.element as HTMLInputElement).value === '99.999999999999999')
    expect(amountInput).toBeDefined()

    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      1,
      'task-real',
      expect.objectContaining({ action: 'APPROVE', formData: undefined, baseFormData: undefined })
    )

    // 2. 重开后只修改备注，不回传未改动的 amount
    await vm.open('inst-real', task)
    await flushPromises()
    const remarkInput = wrapper.findAll('input').find((el) => (el.element as HTMLInputElement).value === '原备注')
    expect(remarkInput).toBeDefined()
    await remarkInput!.setValue('修改后的备注')
    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      2,
      'task-real',
      expect.objectContaining({
        action: 'APPROVE',
        formData: { remark: '修改后的备注' },
        baseFormData: { remark: '原备注' }
      })
    )

    // 3. 重开后主动修改高精度金额末位，并首次打开服务端缺失的开关 flag -> 精确提交金额且 baseFormData.flag 为 null
    await vm.open('inst-real', task)
    await flushPromises()
    const amountInputEdit = wrapper
      .findAll('input')
      .find((el) => (el.element as HTMLInputElement).value === '99.999999999999999')
    expect(amountInputEdit).toBeDefined()
    await amountInputEdit!.setValue('99.999999999999998')
    const switchEl = wrapper.find('.el-switch')
    expect(switchEl.exists()).toBe(true)
    await switchEl.trigger('click')
    await flushPromises()

    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      3,
      'task-real',
      expect.objectContaining({
        action: 'APPROVE',
        formData: { amount: '99.999999999999998', flag: true },
        baseFormData: { amount: '99.999999999999999', flag: null }
      })
    )

    wrapper.unmount()
  })

  it('handles required switch toggle-off, negative/out-of-range numbers without clamping, and large integer input with real controls (WF-25, WF-26 & WF-27)', async () => {
    const task = makeTask('task-r6', 'inst-r6', '第六轮真实控件回归')
    const baseRealSchema = JSON.stringify({
      version: 2,
      items: [
        {
          id: 'f_amount',
          field: 'amount',
          label: '金额',
          widget: 'NUMBER',
          props: { precision: 2, min: 0 },
          rules: { min: -10, max: 100 }
        },
        { id: 'f_remark', field: 'remark', label: '备注', widget: 'INPUT' },
        { id: 'f_flag', field: 'flag', label: '必填开关', widget: 'SWITCH' }
      ]
    })

    const makeR6Detail = (
      rawFormData: string,
      perms: Record<string, 'EDIT' | 'REQUIRED' | 'READONLY' | 'HIDDEN'>,
      schema = baseRealSchema
    ): WorkflowInstanceDetail => ({
      ...makeDetail(task, 0),
      instance: { ...makeDetail(task, 0).instance, formData: rawFormData },
      formSchema: schema,
      fieldPermissions: perms
    })

    vi.mocked(workflowApi.listInstanceListenerLogs).mockResolvedValue([])
    vi.mocked(workflowApi.handleTask).mockResolvedValue({
      id: 'inst-r6',
      status: 'WAITING_HUMAN',
      currentNodeIds: '["approve_1"]',
      updatedAt: '2026-12-31T08:15:00Z'
    })

    const wrapper = mount(InstanceDetailDrawer, {
      props: { showExecutionJson: false },
      global: {
        plugins: [i18n, ElementPlus],
        stubs: {
          CudxDrawer: {
            props: ['modelValue', 'title'],
            template:
              '<div class="cudx-drawer" v-if="modelValue"><div class="drawer-title">{{ title }}</div><slot /><div class="drawer-footer"><slot name="footer" /></div></div>'
          },
          AuthPermission: { template: '<div><slot /></div>' },
          WorkflowStatusGraph: { template: '<div />' },
          InstanceExecutionTimeline: { template: '<div />' },
          InstanceListenerLogs: { template: '<div />' },
          TaskAdvancedActionDialog: { template: '<div />' }
        }
      }
    })
    const vm = wrapper.vm as unknown as { open: (id: string, t?: WorkflowTask) => Promise<void> }

    // 1. WF-25：必填开关原始缺失，先打开再关闭后同意 -> 提交 formData.flag=false, baseFormData.flag=null
    vi.mocked(workflowApi.getInstanceDetail).mockResolvedValueOnce(
      makeR6Detail('{}', { amount: 'READONLY', remark: 'EDIT', flag: 'REQUIRED' })
    )
    await vm.open('inst-r6', task)
    await flushPromises()
    const switchEl = wrapper.find('.el-switch')
    await switchEl.trigger('click')
    await switchEl.trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      1,
      'task-r6',
      expect.objectContaining({
        action: 'APPROVE',
        formData: { flag: false },
        baseFormData: { flag: null }
      })
    )

    // 2. WF-25：已存 flag=false 且未编辑直接同意 -> 不提交 flag（避免恢复全表单回写）
    vi.mocked(workflowApi.getInstanceDetail).mockResolvedValueOnce(
      makeR6Detail('{"flag":false}', { amount: 'READONLY', remark: 'EDIT', flag: 'REQUIRED' })
    )
    await vm.open('inst-r6', task)
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      2,
      'task-r6',
      expect.objectContaining({ action: 'APPROVE', formData: undefined, baseFormData: undefined })
    )

    // 3. WF-26：历史冲突配置 props.min=0 / rules.min=-10，存量值为 -5 时原样显示且直接同意/只改备注均不回传 amount
    vi.mocked(workflowApi.getInstanceDetail).mockResolvedValueOnce(
      makeR6Detail('{"amount":-5,"remark":"原备注"}', { amount: 'EDIT', remark: 'EDIT', flag: 'READONLY' })
    )
    await vm.open('inst-r6', task)
    await flushPromises()
    expect(wrapper.findAll('input').some((el) => (el.element as HTMLInputElement).value === '-5')).toBe(true)
    const remarkEl = wrapper.findAll('input').find((el) => (el.element as HTMLInputElement).value === '原备注')!
    await remarkEl.setValue('只改备注')
    await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
    await flushPromises()
    expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
      3,
      'task-r6',
      expect.objectContaining({
        action: 'APPROVE',
        formData: { remark: '只改备注' },
        baseFormData: { remark: '原备注' }
      })
    )

    // 4. WF-27：未配置最大值时，分别从空值与 80 开始输入超大整数 9007199254740992 / 9007199254740993，显示与提交均无损
    const bigIntSchema = JSON.stringify({
      version: 2,
      items: [{ id: 'f_big', field: 'amount', label: '大整数金额', widget: 'NUMBER', props: { precision: 2 } }]
    })
    for (const [callIndex, initialJson, inputVal, expectedBase] of [
      [4, '{}', '9007199254740992', null],
      [5, '{"amount":80}', '9007199254740993', 80]
    ] as const) {
      vi.mocked(workflowApi.getInstanceDetail).mockResolvedValueOnce(
        makeR6Detail(initialJson, { amount: 'EDIT' }, bigIntSchema)
      )
      await vm.open('inst-r6', task)
      await flushPromises()
      const amountEl = wrapper.find('input[inputmode="decimal"]')
      expect(amountEl.exists()).toBe(true)
      await amountEl.setValue(inputVal)
      await amountEl.trigger('blur')
      await flushPromises()
      expect((amountEl.element as HTMLInputElement).value).toBe(inputVal)

      await wrapper.findAll('button').find((b) => b.text().includes('同意'))!.trigger('click')
      await flushPromises()
      expect(workflowApi.handleTask).toHaveBeenNthCalledWith(
        callIndex,
        'task-r6',
        expect.objectContaining({
          action: 'APPROVE',
          formData: { amount: inputVal },
          baseFormData: { amount: expectedBase }
        })
      )
    }

    wrapper.unmount()
  })
})
