import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxSplitLayout from '@/components/CudxSplitLayout.vue'
import { i18n } from '@/locales'

describe('Cudx common components', () => {
  const execCommandMock = vi.fn().mockReturnValue(true)

  beforeEach(() => {
    execCommandMock.mockClear()
    Object.defineProperty(document, 'execCommand', {
      value: execCommandMock,
      configurable: true
    })
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('CudxCodeBlock formats JSON strings and objects and supports copying', async () => {
    const wrapper = mount(CudxCodeBlock, {
      global: { plugins: [ElementPlus] },
      props: {
        title: '请求报文',
        content: '{"a":1,"b":"ok"}',
        formatJson: true
      }
    })

    const preText = wrapper.find('pre').text()
    expect(preText).toContain('"a": 1')
    expect(preText).toContain('"b": "ok"')

    await wrapper.find('button').trigger('click')
    await flushPromises()
    expect(wrapper.find('button').text()).toContain(i18n.global.t('common.copied'))
  })

  it('CudxCodeBlock renders empty placeholder without copy button when empty', () => {
    const wrapper = mount(CudxCodeBlock, {
      global: { plugins: [ElementPlus] },
      props: {
        title: '输出',
        content: '',
        emptyText: '(暂无输出)'
      }
    })

    expect(wrapper.find('pre').text()).toBe('(暂无输出)')
    expect(wrapper.find('button').exists()).toBe(false)
  })

  it('CudxCopyText handles empty/N/A fallback, copy action, and clickable emit', async () => {
    const emptyWrapper = mount(CudxCopyText, {
      global: { plugins: [ElementPlus] },
      props: { text: 'N/A', emptyText: '-' }
    })
    expect(emptyWrapper.text()).toBe('-')

    const wrapper = mount(CudxCopyText, {
      global: { plugins: [ElementPlus] },
      props: {
        text: 'trace-123456',
        label: 'TraceId',
        clickable: true
      }
    })

    await wrapper.find('a').trigger('click')
    expect(wrapper.emitted('click')?.[0]).toEqual(['trace-123456'])

    await wrapper.find('.cudx-copy-text__btn').trigger('click')
    await flushPromises()
    expect(wrapper.emitted('copied')?.[0]).toEqual(['trace-123456'])
  })

  it('CudxSplitLayout renders aside and main slots with modifier classes', () => {
    const wrapper = mount(CudxSplitLayout, {
      props: {
        gap: '16px',
        asideWidth: '280px',
        mainCard: true,
        mainScrollable: true
      },
      slots: {
        aside: '<div class="aside-slot">左侧</div>',
        default: '<div class="main-slot">右侧</div>'
      }
    })

    expect(wrapper.find('.aside-slot').exists()).toBe(true)
    expect(wrapper.find('.main-slot').exists()).toBe(true)
    expect(wrapper.find('.cudx-split-layout__main').classes()).toContain('is-card')
    expect(wrapper.find('.cudx-split-layout__main').classes()).toContain('is-scrollable')
  })
})
