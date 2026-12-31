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

describe('StartDialog (WF-06)', () => {
  beforeEach(() => {
    i18n.global.locale.value = 'zh-CN'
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
})
