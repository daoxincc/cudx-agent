import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElMessage, ElMessageBox } from 'element-plus'
import { i18n } from '@/locales'
import { useAuthStore } from '@/stores/auth'
import { clearAllWorkflowStartRecords } from '@/utils/workflowStartTracker'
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

function makeUserProfile(id: string, activeOrgId = 'org-1') {
  return {
    id,
    username: id,
    nickname: id,
    email: `${id}@example.com`,
    status: 'ACTIVE',
    tenantId: 'tenant-1',
    isAdmin: false,
    activeOrgId,
    activeOrgName: '研发部',
    availableOrgs: [],
    dataScope: 'SELF',
    roles: ['USER'],
    permissions: ['wf:instance:start'],
    menus: []
  } as any
}

function mountDialog(pinia = createPinia()) {
  setActivePinia(pinia)
  return mount(StartDialog, {
    global: {
      plugins: [pinia, i18n],
      directives: { loading: () => {} },
      stubs: {
        CudxDialog: {
          props: ['modelValue', 'title'],
          template:
            '<div class="cudx-dialog" v-if="modelValue"><slot /><div class="dialog-footer"><slot name="footer" /></div></div>'
        },
        WorkflowFormRenderer: {
          props: ['modelValue'],
          methods: { validate: () => Promise.resolve(true) },
          template: '<div class="form-renderer">{{ JSON.stringify(modelValue) }}</div>'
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

describe('StartDialog (WF-06, WF-08, WF-11, WF-12 & WF-13)', () => {
  let pinia = createPinia()

  beforeEach(() => {
    i18n.global.locale.value = 'zh-CN'
    pinia = createPinia()
    setActivePinia(pinia)
    window.sessionStorage.clear()
    clearAllWorkflowStartRecords()
    useAuthStore(pinia).setUserSession(makeUserProfile('user-a', 'org-1'))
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

    const wrapper = mountDialog(pinia)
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

    const wrapper = mountDialog(pinia)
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

    const wrapper = mountDialog(pinia)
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

  it('tracks in-flight submission across reopen and keeps newer requestId when earlier timeout arrives late (WF-11)', async () => {
    const confirmSpy = vi.spyOn(ElMessageBox, 'confirm')
    const req1 = createDeferred<any>()
    const req2 = createDeferred<any>()
    vi.mocked(workflowApi.startInstance)
      .mockReturnValueOnce(req1.promise)
      .mockReturnValueOnce(req2.promise)

    const wrapper = mountDialog(pinia)
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    // 1. 发起第一次请求（尚未返回即关闭并重开）
    await wrapper.findAll('input')[0].setValue('第一笔申请')
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()
    const firstReqId = vi.mocked(workflowApi.startInstance).mock.calls[0][0].requestId

    await wrapper.findAll('button').find((b) => b.text().includes('取消'))!.trigger('click')
    await flushPromises()
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    // 重开后立即可见在途申请提示，不会无提示换号
    expect(wrapper.find('.uncertain-record-banner').exists()).toBe(true)

    // 在第一次仍在途期间，用户确认发起第二笔申请
    confirmSpy.mockResolvedValueOnce('confirm' as any)
    await wrapper.findAll('input')[0].setValue('第二笔申请')
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()
    expect(confirmSpy).toHaveBeenCalledTimes(1)
    const secondReqId = vi.mocked(workflowApi.startInstance).mock.calls[1][0].requestId
    expect(secondReqId).not.toBe(firstReqId)

    // 2. 第二次先超时，随后第一次迟到超时：较新的第二次请求号不得被覆盖丢失
    req2.reject(new ApiError('timeout-2', 504, 504, 'TIMEOUT'))
    await flushPromises()
    req1.reject(new ApiError('timeout-1', 504, 504, 'TIMEOUT'))
    await flushPromises()

    // 关闭重开后点击恢复，恢复的必须是较新的第二笔申请
    await wrapper.findAll('button').find((b) => b.text().includes('取消'))!.trigger('click')
    await flushPromises()
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    const restoreBtn = wrapper.findAll('button').find((b) => b.text().includes('恢复上次内容重试'))
    expect(restoreBtn).toBeDefined()
    await restoreBtn!.trigger('click')
    await flushPromises()
    expect((wrapper.findAll('input')[0].element as HTMLInputElement).value).toBe('第二笔申请')

    wrapper.unmount()
  })

  it('does not emit started navigation when stale submission A succeeds after switching to B (WF-12)', async () => {
    const reqA = createDeferred<any>()
    vi.mocked(workflowApi.getStartMeta).mockImplementation((defId: string) =>
      Promise.resolve({
        definitionId: defId,
        flowCode: defId === 'def-1' ? 'expense' : 'leave',
        flowName: defId === 'def-1' ? '费用报销' : '请假审批',
        version: 1,
        formSchema: '[]',
        fieldPermissions: {}
      })
    )
    vi.mocked(workflowApi.startInstance).mockReturnValueOnce(reqA.promise)

    const wrapper = mountDialog(pinia)
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }
    await vm.open(SAMPLE_DEF)
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()

    // 取消 A 并打开 B，输入 B 的标题
    await wrapper.findAll('button').find((b) => b.text().includes('取消'))!.trigger('click')
    await flushPromises()
    await vm.open(SAMPLE_DEF_B)
    await flushPromises()
    await wrapper.findAll('input')[0].setValue('请假 3 天')

    // 让 A 成功返回：不得发出 started 导航事件，B 弹窗与输入保持不变
    reqA.resolve({
      id: 'inst-A',
      definitionId: 'def-1',
      version: 1,
      flowCode: 'expense',
      flowName: '费用报销',
      title: '费用报销',
      bizKey: '',
      starterId: 'user-a',
      starterName: 'user-a',
      status: 'RUNNING',
      currentNodeIds: '[]',
      formData: '{}',
      startedAt: '2026-12-31T08:00:00Z',
      updatedAt: '2026-12-31T08:00:00Z'
    })
    await flushPromises()

    expect(wrapper.emitted('started')).toBeUndefined()
    expect(wrapper.find('.cudx-dialog').exists()).toBe(true)
    expect((wrapper.findAll('input')[0].element as HTMLInputElement).value).toBe('请假 3 天')

    wrapper.unmount()
  })

  it('isolates tracked start records by user/org scope and clears on logout without late writeback (WF-13)', async () => {
    const reqA = createDeferred<any>()
    vi.mocked(workflowApi.startInstance).mockReturnValueOnce(reqA.promise)

    const authStore = useAuthStore(pinia)
    const wrapper = mountDialog(pinia)
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }

    // 账号 A 提交后未返回即退出登录
    await vm.open(SAMPLE_DEF)
    await flushPromises()
    await wrapper.findAll('input')[0].setValue('账号A敏感申请')
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()

    authStore.clearSession()
    // 账号 A 的迟到超时在退出后才返回，严禁重新写入存储
    reqA.reject(new ApiError('late timeout', 504, 504, 'TIMEOUT'))
    await flushPromises()

    // 切换为账号 B 并打开同一流程定义，绝不显示账号 A 的恢复提示或内容
    authStore.setUserSession(makeUserProfile('user-b', 'org-1'))
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    expect(wrapper.find('.uncertain-record-banner').exists()).toBe(false)
    expect((wrapper.findAll('input')[0].element as HTMLInputElement).value).toBe('')

    wrapper.unmount()
  })

  it('sends expectedVersion and allows refreshing to latest version while preserving entered fields on 409 mismatch (WF-15)', async () => {
    vi.mocked(workflowApi.getStartMeta)
      .mockResolvedValueOnce({
        definitionId: 'def-1',
        flowCode: 'expense',
        flowName: '费用报销',
        version: 1,
        formSchema: JSON.stringify({
          version: 2,
          items: [{ field: 'reason', label: '事由', widget: 'INPUT' }]
        }),
        fieldPermissions: {}
      })
      .mockResolvedValueOnce({
        definitionId: 'def-1',
        flowCode: 'expense',
        flowName: '费用报销',
        version: 2,
        formSchema: JSON.stringify({
          version: 2,
          items: [
            { field: 'reason', label: '事由', widget: 'INPUT' },
            { field: 'remark', label: '备注', widget: 'INPUT' }
          ]
        }),
        fieldPermissions: {}
      })

    vi.mocked(workflowApi.startInstance)
      .mockRejectedValueOnce(
        new ApiError(
          '当前流程已发布新版本（v2），您正在填写的表单基于旧版本（v1），请刷新表单确认后再提交',
          409,
          409,
          'BUSINESS',
          undefined,
          undefined,
          'workflow.instance.start_version_mismatch'
        )
      )
      .mockResolvedValueOnce({
        id: 'inst-v2',
        definitionId: 'def-1',
        version: 2,
        flowCode: 'expense',
        flowName: '费用报销',
        title: '报销单-v2',
        bizKey: 'BIZ-V2',
        starterId: 'user-a',
        starterName: 'user-a',
        status: 'RUNNING',
        currentNodeIds: '[]',
        formData: '{}',
        startedAt: '2026-12-31T08:00:00Z',
        updatedAt: '2026-12-31T08:00:00Z'
      })

    const wrapper = mountDialog(pinia)
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    await wrapper.findAll('input')[0].setValue('报销单-v2')
    await wrapper.findAll('input')[1].setValue('BIZ-V2')
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()

    // 1. 首次提交携带 expectedVersion=1，收到版本冲突 409 后展示刷新提示条，且不残留待核对重试记录
    expect(vi.mocked(workflowApi.startInstance).mock.calls[0][0].expectedVersion).toBe(1)
    const refreshBtn = wrapper.findAll('button').find((b) => b.text().includes('刷新至最新版本表单'))
    expect(refreshBtn).toBeDefined()
    expect(wrapper.findAll('button').find((b) => b.text().includes('恢复上次内容重试'))).toBeUndefined()

    // 2. 点击刷新至最新版本后，保留已填标题/单号并以 expectedVersion=2 重新提交成功
    await refreshBtn!.trigger('click')
    await flushPromises()
    expect((wrapper.findAll('input')[0].element as HTMLInputElement).value).toBe('报销单-v2')
    expect((wrapper.findAll('input')[1].element as HTMLInputElement).value).toBe('BIZ-V2')

    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()
    expect(vi.mocked(workflowApi.startInstance).mock.calls[1][0].expectedVersion).toBe(2)
    expect(wrapper.emitted('started')?.length).toBe(1)

    wrapper.unmount()
  })

  it('preserves business field draft across failed version refresh retry (WF-19)', async () => {
    vi.mocked(workflowApi.getStartMeta)
      .mockResolvedValueOnce({
        definitionId: 'def-1',
        flowCode: 'expense',
        flowName: '费用报销',
        version: 1,
        formSchema: JSON.stringify({
          version: 2,
          items: [{ field: 'reason', label: '事由', widget: 'INPUT' }]
        }),
        fieldPermissions: {}
      })
      .mockRejectedValueOnce(new Error('temporary meta load error'))
      .mockResolvedValueOnce({
        definitionId: 'def-1',
        flowCode: 'expense',
        flowName: '费用报销',
        version: 2,
        formSchema: JSON.stringify({
          version: 2,
          items: [
            { field: 'reason', label: '事由', widget: 'INPUT' },
            { field: 'extra', label: '补充说明', widget: 'INPUT' }
          ]
        }),
        fieldPermissions: {}
      })

    vi.mocked(workflowApi.startInstance)
      .mockRejectedValueOnce(
        new ApiError('version mismatch', 409, 409, 'BUSINESS', undefined, undefined, 'workflow.instance.start_version_mismatch')
      )
      .mockResolvedValueOnce({
        id: 'inst-v2',
        definitionId: 'def-1',
        version: 2,
        flowCode: 'expense',
        flowName: '费用报销',
        title: '报销',
        bizKey: '',
        starterId: 'user-a',
        starterName: 'user-a',
        status: 'RUNNING',
        currentNodeIds: '[]',
        formData: '{"reason":"原始事由"}',
        startedAt: '2026-12-31T08:00:00Z',
        updatedAt: '2026-12-31T08:00:00Z'
      })

    const wrapper = mountDialog(pinia)
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    // 在 v1 业务字段填入「原始事由」，触发版本冲突
    ;(wrapper.findComponent({ ref: 'formRendererRef' }).props('modelValue') as Record<string, unknown>).reason =
      '原始事由'
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()

    // 点击刷新（首次失败）-> 再点重新加载（成功）
    await wrapper.findAll('button').find((b) => b.text().includes('刷新至最新版本表单'))!.trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text().includes('重新加载'))!.trigger('click')
    await flushPromises()

    // v2 表单中仍保留业务字段「原始事由」并随提交发送
    expect(wrapper.find('.form-renderer').text()).toContain('原始事由')
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()
    expect(vi.mocked(workflowApi.startInstance).mock.calls[1][0].formData).toEqual({
      reason: '原始事由',
      extra: ''
    })

    wrapper.unmount()
  })

  it('drops removed or type-incompatible old fields when migrating to empty or modified v2 schema (WF-20)', async () => {
    vi.mocked(workflowApi.getStartMeta)
      .mockResolvedValueOnce({
        definitionId: 'def-1',
        flowCode: 'expense',
        flowName: '费用报销',
        version: 1,
        formSchema: JSON.stringify({
          version: 2,
          items: [
            { field: 'reason', label: '事由', widget: 'INPUT' },
            { field: 'legacyField', label: '旧字段', widget: 'INPUT' }
          ]
        }),
        fieldPermissions: {}
      })
      .mockResolvedValueOnce({
        definitionId: 'def-1',
        flowCode: 'expense',
        flowName: '费用报销',
        version: 2,
        formSchema: JSON.stringify({ version: 2, items: [] }),
        fieldPermissions: {}
      })

    vi.mocked(workflowApi.startInstance)
      .mockRejectedValueOnce(
        new ApiError('version mismatch', 409, 409, 'BUSINESS', undefined, undefined, 'workflow.instance.start_version_mismatch')
      )
      .mockResolvedValueOnce({
        id: 'inst-empty-v2',
        definitionId: 'def-1',
        version: 2,
        flowCode: 'expense',
        flowName: '费用报销',
        title: '空表单申请',
        bizKey: '',
        starterId: 'user-a',
        starterName: 'user-a',
        status: 'RUNNING',
        currentNodeIds: '[]',
        formData: '{}',
        startedAt: '2026-12-31T08:00:00Z',
        updatedAt: '2026-12-31T08:00:00Z'
      })

    const wrapper = mountDialog(pinia)
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    const model = wrapper.findComponent({ ref: 'formRendererRef' }).props('modelValue') as Record<string, unknown>
    model.reason = '旧事由'
    model.legacyField = '旧值'

    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text().includes('刷新至最新版本表单'))!.trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()

    // 切换到空表单 v2 后，提交的 formData 必须为空对象，不得残留旧字段
    expect(vi.mocked(workflowApi.startInstance).mock.calls[1][0].formData).toEqual({})
    expect(vi.mocked(workflowApi.startInstance).mock.calls[1][0].expectedVersion).toBe(2)

    wrapper.unmount()
  })

  it('clears deleted static options, preserves renamed labels and trims partially invalid multi-select on version refresh (WF-22)', async () => {
    const warnSpy = vi.spyOn(ElMessage, 'warning').mockImplementation(() => undefined as any)
    vi.mocked(workflowApi.getStartMeta)
      .mockResolvedValueOnce({
        definitionId: 'def-1',
        flowCode: 'expense',
        flowName: '费用报销',
        version: 1,
        formSchema: JSON.stringify({
          version: 2,
          items: [
            {
              field: 'choice',
              label: '下拉选项',
              widget: 'SELECT',
              options: [{ label: '旧选项', value: 'OLD' }]
            },
            {
              field: 'level',
              label: '级别',
              widget: 'RADIO',
              options: [{ label: '高（旧名）', value: 'HIGH' }]
            },
            {
              field: 'tags',
              label: '多选标签',
              widget: 'CHECKBOX',
              options: [
                { label: '标签A', value: 'A' },
                { label: '旧标签', value: 'OLD_TAG' }
              ]
            }
          ]
        }),
        fieldPermissions: {}
      })
      .mockResolvedValueOnce({
        definitionId: 'def-1',
        flowCode: 'expense',
        flowName: '费用报销',
        version: 2,
        formSchema: JSON.stringify({
          version: 2,
          items: [
            {
              field: 'choice',
              label: '下拉选项',
              widget: 'SELECT',
              options: [{ label: '新选项', value: 'NEW' }]
            },
            {
              field: 'level',
              label: '级别',
              widget: 'RADIO',
              options: [{ label: '高（新名）', value: 'HIGH' }]
            },
            {
              field: 'tags',
              label: '多选标签',
              widget: 'CHECKBOX',
              options: [
                { label: '标签A', value: 'A' },
                { label: '标签B', value: 'B' }
              ]
            }
          ]
        }),
        fieldPermissions: {}
      })

    vi.mocked(workflowApi.startInstance)
      .mockRejectedValueOnce(
        new ApiError('version mismatch', 409, 409, 'BUSINESS', undefined, undefined, 'workflow.instance.start_version_mismatch')
      )
      .mockResolvedValueOnce({
        id: 'inst-v2-opt',
        definitionId: 'def-1',
        version: 2,
        flowCode: 'expense',
        flowName: '费用报销',
        title: '选项切版测试',
        bizKey: '',
        starterId: 'user-a',
        starterName: 'user-a',
        status: 'RUNNING',
        currentNodeIds: '[]',
        formData: '{}',
        startedAt: '2026-12-31T08:00:00Z',
        updatedAt: '2026-12-31T08:00:00Z'
      })

    const wrapper = mountDialog(pinia)
    const vm = wrapper.vm as unknown as { open: (def: WorkflowDefinition) => Promise<void> }
    await vm.open(SAMPLE_DEF)
    await flushPromises()

    const model = wrapper.findComponent({ ref: 'formRendererRef' }).props('modelValue') as Record<string, unknown>
    model.choice = 'OLD'
    model.level = 'HIGH'
    model.tags = ['A', 'OLD_TAG']

    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text().includes('刷新至最新版本表单'))!.trigger('click')
    await flushPromises()

    // 应提示「下拉选项」「多选标签」选项已变更需重新选择
    expect(warnSpy).toHaveBeenCalledWith(expect.stringContaining('下拉选项'))
    expect(warnSpy).toHaveBeenCalledWith(expect.stringContaining('多选标签'))

    await wrapper.findAll('button').find((b) => b.text().includes('提交发起'))!.trigger('click')
    await flushPromises()

    // 提交中不得包含已删除的 OLD 或 OLD_TAG，仅改标签的 HIGH 和仍有效的 A 必须保留
    expect(vi.mocked(workflowApi.startInstance).mock.calls[1][0].formData).toEqual({
      choice: '',
      level: 'HIGH',
      tags: ['A']
    })

    warnSpy.mockRestore()
    wrapper.unmount()
  })
})
