import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import { expect, it, vi } from 'vitest'
import { i18n } from '@/locales'
import { jobApi, type ExecutorServiceItem } from '@/api/job'
import JobList from '../list/Index.vue'
import JobForm from '../list/Form.vue'

it('编辑时刷新执行器，迟到的首屏响应不能覆盖新清单', async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [] })
  let finish!: (services: ExecutorServiceItem[]) => void
  const latest = [{ serviceName: 'new', instanceCount: 1, instances: ['instance'], handlers: [] }]
  const list = vi.spyOn(jobApi, 'listExecutors')
    .mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    .mockResolvedValueOnce(latest)
  const wrapper = mount(JobList, {
    global: {
      plugins: [router, i18n, ElementPlus],
      stubs: { AuthPermission: true, CudxTable: true, JobForm: true, TriggerDialog: true }
    }
  })
  try {
    const form = wrapper.getComponent(JobForm)
    form.vm.$emit('refresh-executors')
    await flushPromises()
    expect(form.props('executors')).toEqual(latest)
    finish([])
    await flushPromises()
    expect(form.props('executors')).toEqual(latest)
    expect(form.props('loadingExecutors')).toBe(false)
  } finally {
    wrapper.unmount()
    list.mockRestore()
  }
})
