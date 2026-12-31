import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElInputNumber } from 'element-plus'
import { nextTick } from 'vue'
import { afterEach, expect, it, vi } from 'vitest'
import { i18n } from '@/locales'
import { jobApi, type JobInfoItem } from '@/api/job'
import Form from '../list/Form.vue'
import TriggerDialog from '../list/TriggerDialog.vue'
import CleanDialog from '../logs/CleanDialog.vue'

const shell = {
  props: ['modelValue'],
  template: '<div v-if="modelValue"><slot/><slot name="footer"/></div>'
}
const global = {
  plugins: [ElementPlus, i18n],
  stubs: { CudxDialog: shell, CudxDrawer: shell, BizDictRadio: true, BizDictSelect: true, BizUserSelector: true }
}
const row = {
  id: 'a', jobName: 'alpha', jobCode: 'alpha', handlerName: 'test', serviceName: 'svc',
  scheduleConf: '0 0/5 * * * ?'
} as JobInfoItem
const second = { ...row, id: 'b', jobName: 'beta' }

afterEach(() => vi.restoreAllMocks())

it('上一次触发返回时不关闭新任务，也不解除新任务的提交锁', async () => {
  let finish!: (id: string) => void
  const trigger = vi.spyOn(jobApi, 'triggerJob')
    .mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    .mockImplementationOnce(() => new Promise(() => {}))
  const dialog = mount(TriggerDialog, { global })
  dialog.vm.open(row)
  await nextTick()
  const button = dialog.get('button.el-button--primary')
  await Promise.all([button.trigger('click'), button.trigger('click')])
  expect(trigger).toHaveBeenCalledTimes(1)
  dialog.vm.open(second)
  await nextTick()
  await button.trigger('click')
  finish('old')
  await flushPromises()
  expect(dialog.text()).toContain('beta')
  expect(button.classes()).toContain('is-loading')
  expect(trigger.mock.calls.map(([id]) => id)).toEqual(['a', 'b'])
  dialog.unmount()
})

it('切换编辑对象后丢弃旧任务的校验和预览结果', async () => {
  const update = vi.spyOn(jobApi, 'updateJob').mockResolvedValue(row)
  const preview = vi.spyOn(jobApi, 'previewNextTimes').mockResolvedValue(['2027-01-01T00:00:00Z'])
  const dialog = mount(Form, { global, props: { executors: [], loadingExecutors: false } })
  dialog.vm.openEdit(row)
  await flushPromises()
  const buttons = dialog.findAll('button.el-button')
  void buttons.find(button => button.text() === i18n.global.t('ops.jobs.form.previewBtn'))!.trigger('click')
  void dialog.get('button.el-button--primary').trigger('click')
  dialog.vm.openEdit(second)
  await flushPromises()
  expect(preview).toHaveBeenCalledOnce()
  expect(update).not.toHaveBeenCalled()
  expect(dialog.find('.preview-box').exists()).toBe(false)
  await dialog.get('button.el-button--primary').trigger('click')
  await flushPromises()
  expect(update).toHaveBeenCalledWith('b', expect.objectContaining({ jobName: 'beta' }))
  dialog.unmount()
})

it('清空保留天数后无法清理，旧请求完成不关闭重新打开的窗口', async () => {
  const clean = vi.spyOn(jobApi, 'cleanLogs').mockResolvedValue(1)
  const dialog = mount(CleanDialog, { global })
  dialog.vm.open()
  await nextTick()
  const button = dialog.get('button.el-button--danger')
  const input = dialog.getComponent(ElInputNumber).get('input')
  await input.setValue('')
  await input.trigger('change')
  await button.trigger('click')
  expect(clean).not.toHaveBeenCalled()
  dialog.vm.open()
  await nextTick()
  void button.trigger('click')
  dialog.vm.open()
  await flushPromises()
  expect(clean).toHaveBeenCalledWith(30)
  expect(dialog.find('button.el-button--danger').exists()).toBe(true)
  dialog.unmount()
})
