import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { expect, it, vi } from 'vitest'
import { i18n } from '@/locales'
import { dictApi } from '@/api/dict'
import { jobApi } from '@/api/job'
import JobLogs from '../Index.vue'

it('日志首屏按任务编号加载，切换任务、修改编码和重置均更新查询范围', async () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/jobs/logs', component: JobLogs }]
  })
  await router.push('/jobs/logs?jobId=first&jobCode=alpha')
  const dictSpy = vi.spyOn(dictApi, 'batchGetActiveData').mockResolvedValue({})
  const dictSingleSpy = vi.spyOn(dictApi, 'getActiveData').mockResolvedValue([])
  const page = vi.spyOn(jobApi, 'pageLogs').mockResolvedValue({ records: [], total: 0, pageNum: 1, pageSize: 20 })
  const wrapper = mount(JobLogs, {
    global: {
      plugins: [createPinia(), router, i18n, ElementPlus],
      stubs: { AuthPermission: true, BizDictSelect: true, DetailDrawer: true, CleanDialog: true }
    }
  })
  try {
    await flushPromises()
    expect(page).toHaveBeenCalledTimes(1)
    expect(page.mock.lastCall?.[0].jobId).toBe('first')
    expect(page.mock.lastCall?.[0].jobCode).toBeFalsy()
    await router.push('/jobs/logs?jobId=second&jobCode=beta')
    await flushPromises()
    expect(page.mock.lastCall?.[0].jobId).toBe('second')
    const input = wrapper.get('input.el-input__inner')
    await input.setValue('gamma')
    await input.trigger('keyup', { key: 'Enter' })
    await flushPromises()
    expect(page.mock.lastCall?.[0].jobId).toBeFalsy()
    expect(page.mock.lastCall?.[0].jobCode).toBe('gamma')
    const reset = wrapper.findAll('button').find(button => button.text() === i18n.global.t('common.reset'))
    await reset!.trigger('click')
    await flushPromises()
    expect(page.mock.lastCall?.[0].jobId).toBeFalsy()
    expect(page.mock.lastCall?.[0].jobCode).toBeFalsy()
  } finally {
    wrapper.unmount()
    page.mockRestore()
    dictSpy.mockRestore()
    dictSingleSpy.mockRestore()
  }
})
