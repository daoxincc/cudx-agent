import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ElMessageBox } from 'element-plus'
import { i18n } from '@/locales'
import StartDialog from '../StartDialog.vue'
import { workflowApi, type WorkflowDefinition } from '@/api/workflow'
import { ApiError } from '@/utils/http'

vi.mock('@/api/workflow', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/workflow')>()
  return {
    ...actual,
    workflowApi: {
      ...actual.workflowApi,
      getStartMeta: vi.fn(),
      startInstance: vi.fn()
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

const SAMPLE_DEF: WorkflowDefinition = {
  id: 'def-1',
  tenantId: 'default',
  flowCode: 'expense',
  flowName: '费用报销',
  category: 'APPROVAL',
  icon: 'Share',
  description: '',
  currentVersion: 1,
  draftGraph: '{}',
  draftForm: '[]',
  status: 'PUBLISHED',
  createdBy: 'u1',
  createdAt: '2026-12-31T08:00:00Z',
  updatedBy: 'u1',
  updatedAt: '2026-12-31T08:00:00Z'
}

const SAMPLE_DEF_B: WorkflowDefinition = {
  ...SAMPLE_DEF,
  id: 'def-2',
  flowCode: 'leave',
  flowName: '请假审批'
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

function mountDialog() {
  return mount(StartDialog, {
    global: {
      plugins: [i18n],
      directives: { loading: () => {} },
      stubs: {
        CudxDialog: {
          props: ['modelValue', 'title'],
          template:
            '<div class="cudx-dialog" v-if="modelValue"><slot /><div class="dialog-footer"><slot name="footer" /></div></div>'
        },
        WorkflowFormRenderer: {
          methods: { validate: () => Promise.resolve(true) },
          template: '<div class="form-renderer" />'
        },
        'el-form': { template: '<form><slot /></form>' },
        'el-row': { template: '<div><slot /></div>' },
        'el-col': { template: '<div><slot /></div>' },
        'el-form-item': { template: '<div><slot /></div>' },
        'el-divider': { template: '<hr />' },
        'el-alert': { template: '<div />' },
        'el-input': {
          props: ['modelValue', 'placeholder'],
          emits: ['update:modelValue'],
          template:
            '<input :placeholder="placeholder" :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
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

describe('StartDialog (WF-06, WF-08 & WF-11)', () => {
  beforeEach(() => {
    i18n.global.locale.value = 'zh-CN'
    window.sessionStorage.clear()
    vi.clearAllMocks()
    vi.mocked(workflowApi.getStartMeta).mockResolvedValue({
      definitionId: 'def-1',
      flowCode: 'expense',
      flowName: '费用报销',
      version: 1,
      formSchema: '[]',
      fieldPermissions: {}
    })
  })

  it('reuses requestId on identical retry and whitespace-only title changes, and rotates after confirmation when title actually changes', async () => {
    const confirmSpy = vi.spyOn(ElMessageBox, 'confirm')
    vi.mocked(workflowApi.startInstance)
      .mockRejectedValueOnce(new ApiError('timeout', 504, 504, 'TIMEOUT'))
      .mockRejectedValueOnce(new ApiError('timeout', 504, 504, 'TIMEOUT'))
      .mockRejectedValueOnce(new ApiError('timeout', 504, 504, 'TIMEOUT'))
      .mockResolvedValueOnce({
        id: 'inst-1',
        definitionId: 'def-1',
        version: 1,
        flowCode: 'expense',
        flowName: '费用报销',
        title: '差旅报销-修改版',
        bizKey: '',
        starterId: 'u1',
        starterName: '张三',
        status: 'RUNNING',
        currentNodeIds: '[]',
        formData: '{}',
        startedAt: '2026-12-31T08:00:00Z',
        updatedAt: '2026-12-31T08:00:00Z'
      })

    const wrapper = mountDialog()
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    const inputs = wrapper.findAll('input')
    const titleInput = inputs[0]
    const submitBtn = wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!

    // 1. 首次提交（超时结果未知）
    await titleInput.setValue('差旅报销')
    await submitBtn.trigger('click')
    await flushPromises()
    const firstReqId = vi.mocked(workflowApi.startInstance).mock.calls[0][0].requestId
    expect(firstReqId).toBeTruthy()

    // 2. 原样重试：直接复用同一 requestId，不弹确认框
    await submitBtn.trigger('click')
    await flushPromises()
    expect(vi.mocked(workflowApi.startInstance).mock.calls[1][0].requestId).toBe(firstReqId)
    expect(confirmSpy).not.toHaveBeenCalled()

    // 3. 仅增减首尾空格：规范化快照相同，仍复用同一 requestId，不弹确认框
    await titleInput.setValue('  差旅报销  ')
    await submitBtn.trigger('click')
    await flushPromises()
    expect(vi.mocked(workflowApi.startInstance).mock.calls[2][0].requestId).toBe(firstReqId)
    expect(confirmSpy).not.toHaveBeenCalled()

    // 4. 实际改名：先弹确认提示核对原申请；取消时不发请求
    await titleInput.setValue('差旅报销-修改版')
    confirmSpy.mockRejectedValueOnce('cancel')
    await submitBtn.trigger('click')
    await flushPromises()
    expect(confirmSpy).toHaveBeenCalledTimes(1)
    expect(workflowApi.startInstance).toHaveBeenCalledTimes(3)

    // 5. 确认后换用新 requestId 发起，不触发旧 requestId 摘要冲突
    confirmSpy.mockResolvedValueOnce('confirm' as any)
    await submitBtn.trigger('click')
    await flushPromises()
    expect(workflowApi.startInstance).toHaveBeenCalledTimes(4)
    const rotatedReqId = vi.mocked(workflowApi.startInstance).mock.calls[3][0].requestId
    expect(rotatedReqId).toBeTruthy()
    expect(rotatedReqId).not.toBe(firstReqId)

    wrapper.unmount()
  })

  it('prevents stale meta response or failure from unlocking or corrupting switched definition (WF-08)', async () => {
    const metaA = createDeferred<any>()
    const metaB = createDeferred<any>()
    vi.mocked(workflowApi.getStartMeta).mockImplementation((defId: string) =>
      defId === 'def-1' ? metaA.promise : metaB.promise
    )

    const wrapper = mountDialog()
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }

    // 1. A 先返回：打开 A 未完成即切 B，此时让 A 返回成功，B 的提交按钮必须仍为禁用
    const openA = vm.open(SAMPLE_DEF)
    const openB = vm.open(SAMPLE_DEF_B)
    metaA.resolve({
      definitionId: 'def-1',
      flowCode: 'expense',
      flowName: '费用报销',
      version: 1,
      formSchema: '[]',
      fieldPermissions: {}
    })
    await openA
    await flushPromises()

    const submitBtnWhileBLoading = wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!
    expect(submitBtnWhileBLoading.attributes('disabled')).toBeDefined()

    // B 随后返回成功，此时 B 的提交按钮才可用
    metaB.resolve({
      definitionId: 'def-2',
      flowCode: 'leave',
      flowName: '请假审批',
      version: 1,
      formSchema: '[]',
      fieldPermissions: {}
    })
    await openB
    await flushPromises()
    expect(wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.attributes('disabled')).toBeUndefined()

    // 2. A 后返回失败：重新打开 A、立即切 B，让 B 先成功，再让 A 失败，B 仍保持可用且无加载错误
    const metaA2 = createDeferred<any>()
    const metaB2 = createDeferred<any>()
    vi.mocked(workflowApi.getStartMeta).mockImplementation((defId: string) =>
      defId === 'def-1' ? metaA2.promise : metaB2.promise
    )
    const openA2 = vm.open(SAMPLE_DEF)
    const openB2 = vm.open(SAMPLE_DEF_B)
    metaB2.resolve({
      definitionId: 'def-2',
      flowCode: 'leave',
      flowName: '请假审批',
      version: 1,
      formSchema: '[]',
      fieldPermissions: {}
    })
    await openB2
    await flushPromises()

    metaA2.reject(new Error('stale A failed'))
    await openA2
    await flushPromises()
    expect(wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.attributes('disabled')).toBeUndefined()
    expect(wrapper.text()).not.toContain('重新加载')

    wrapper.unmount()
  })

  it('preserves uncertain submission across dialog close/reopen and supports restore-retry or dismiss-new (WF-11)', async () => {
    vi.mocked(workflowApi.startInstance)
      .mockRejectedValueOnce(new ApiError('timeout', 504, 504, 'TIMEOUT'))
      .mockResolvedValueOnce({
        id: 'inst-1',
        definitionId: 'def-1',
        version: 1,
        flowCode: 'expense',
        flowName: '费用报销',
        title: '超时报销单',
        bizKey: 'BIZ-01',
        starterId: 'u1',
        starterName: '张三',
        status: 'RUNNING',
        currentNodeIds: '[]',
        formData: '{}',
        startedAt: '2026-12-31T08:00:00Z',
        updatedAt: '2026-12-31T08:00:00Z'
      })

    const wrapper = mountDialog()
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    const inputs = wrapper.findAll('input')
    await inputs[0].setValue('超时报销单')
    await inputs[1].setValue('BIZ-01')
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()
    const firstReqId = vi.mocked(workflowApi.startInstance).mock.calls[0][0].requestId

    // 关闭弹窗后重新打开同一流程：应展示待核对提示条
    await wrapper.findAll('button').find((b) => b.text().includes('取消'))!.trigger('click')
    await flushPromises()
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    const restoreBtn = wrapper.findAll('button').find((b) => b.text().includes('恢复上次内容重试'))
    expect(restoreBtn).toBeDefined()

    // 点击「恢复上次内容重试」后再次提交，应复用原 requestId
    await restoreBtn!.trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()

    expect(workflowApi.startInstance).toHaveBeenCalledTimes(2)
    expect(vi.mocked(workflowApi.startInstance).mock.calls[1][0].requestId).toBe(firstReqId)
    expect(vi.mocked(workflowApi.startInstance).mock.calls[1][0].title).toBe('超时报销单')

    // 成功后会话记录应自动清理，再次打开不再提示
    await vm.open(SAMPLE_DEF)
    await flushPromises()
    expect(wrapper.findAll('button').find((b) => b.text().includes('恢复上次内容重试'))).toBeUndefined()

    wrapper.unmount()
  })
})
