import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import BizDictCheckBox from '@/components/BizDictCheckBox.vue'
import { useDictStore } from '@/stores/dict'
import type { DictOptionVO } from '@/api/dict'

vi.mock('@/api/dict', () => ({
  dictApi: {
    getActiveData: vi.fn().mockResolvedValue([]),
    batchGetActiveData: vi.fn().mockResolvedValue({})
  }
}))

const SAMPLE_OPTIONS: DictOptionVO[] = [
  { dictCode: 'demo_status', label: '待处理', value: 'PENDING', tagType: 'warning', cssClass: '', isDefault: false, sortOrder: 10 },
  { dictCode: 'demo_status', label: '已完成', value: 'DONE', tagType: 'success', cssClass: '', isDefault: true, sortOrder: 20 },
  { dictCode: 'demo_status', label: '已取消', value: 'CANCELLED', tagType: 'info', cssClass: '', isDefault: false, sortOrder: 30 }
]

const elementStubs = {
  'el-select': {
    name: 'ElSelect',
    props: ['modelValue', 'multiple', 'disabled', 'size'],
    emits: ['update:modelValue'],
    template: '<div class="stub-select" :data-size="size ?? \'\'"><slot /></div>'
  },
  'el-option': {
    name: 'ElOption',
    props: ['label', 'value', 'disabled'],
    template: '<div class="stub-option" :data-value="value" :data-disabled="String(Boolean(disabled))">{{ label }}</div>'
  },
  'el-radio-group': {
    name: 'ElRadioGroup',
    props: ['modelValue', 'disabled', 'size'],
    emits: ['update:modelValue'],
    template: '<div class="stub-radio-group" :data-size="size ?? \'\'"><slot /></div>'
  },
  'el-radio': {
    name: 'ElRadio',
    props: ['value', 'disabled', 'border'],
    template: '<div class="stub-radio" :data-value="value" :data-disabled="String(Boolean(disabled))"><slot /></div>'
  },
  'el-radio-button': {
    name: 'ElRadioButton',
    props: ['value', 'disabled'],
    template: '<div class="stub-radio-btn" :data-value="value" :data-disabled="String(Boolean(disabled))"><slot /></div>'
  },
  'el-checkbox-group': {
    name: 'ElCheckboxGroup',
    props: ['modelValue', 'disabled', 'size', 'min', 'max'],
    emits: ['update:modelValue'],
    template: '<div class="stub-checkbox-group" :data-size="size ?? \'\'"><slot /></div>'
  },
  'el-checkbox': {
    name: 'ElCheckbox',
    props: ['value', 'disabled', 'border'],
    template: '<div class="stub-checkbox" :data-value="value" :data-disabled="String(Boolean(disabled))"><slot /></div>'
  },
  'el-checkbox-button': {
    name: 'ElCheckboxButton',
    props: ['value', 'disabled'],
    template: '<div class="stub-checkbox-btn" :data-value="value" :data-disabled="String(Boolean(disabled))"><slot /></div>'
  }
}

function seedDict() {
  const store = useDictStore()
  store.dictMap.demo_status = [...SAMPLE_OPTIONS]
}

describe('BizDictSelect / BizDictRadio / BizDictCheckBox common contract', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    seedDict()
  })

  it('BizDictSelect supports excludeValues, disabledValues, inherited size and change event', async () => {
    const wrapper = mount(BizDictSelect, {
      props: {
        code: 'demo_status',
        modelValue: 'PENDING',
        disabledValues: ['DONE'],
        excludeValues: ['CANCELLED']
      },
      global: { stubs: elementStubs }
    })

    expect(wrapper.find('.stub-select').attributes('data-size')).toBe('')
    const opts = wrapper.findAll('.stub-option')
    expect(opts.map((o) => o.attributes('data-value'))).toEqual(['PENDING', 'DONE'])
    expect(opts[0].attributes('data-disabled')).toBe('false')
    expect(opts[1].attributes('data-disabled')).toBe('true')

    wrapper.findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 'DONE')
    await wrapper.vm.$nextTick()

    expect(wrapper.emitted('update:modelValue')?.[0]).toEqual(['DONE'])
    expect(wrapper.emitted('change')?.[0]?.[0]).toBe('DONE')
    expect((wrapper.emitted('change')?.[0]?.[1] as DictOptionVO)?.label).toBe('已完成')
  })

  it('BizDictRadio supports excludeValues, disabledValues, inherited size and change event', async () => {
    const wrapper = mount(BizDictRadio, {
      props: {
        code: 'demo_status',
        modelValue: 'PENDING',
        disabledValues: ['DONE'],
        excludeValues: ['CANCELLED']
      },
      global: { stubs: elementStubs }
    })

    expect(wrapper.find('.stub-radio-group').attributes('data-size')).toBe('')
    const radios = wrapper.findAll('.stub-radio')
    expect(radios.map((r) => r.attributes('data-value'))).toEqual(['PENDING', 'DONE'])
    expect(radios[1].attributes('data-disabled')).toBe('true')

    wrapper.findComponent({ name: 'ElRadioGroup' }).vm.$emit('update:modelValue', 'DONE')
    await wrapper.vm.$nextTick()

    expect(wrapper.emitted('update:modelValue')?.[0]).toEqual(['DONE'])
    expect(wrapper.emitted('change')?.[0]?.[0]).toBe('DONE')
  })

  it('BizDictCheckBox supports excludeValues, disabledValues, inherited size and multi-select change event', async () => {
    const wrapper = mount(BizDictCheckBox, {
      props: {
        code: 'demo_status',
        modelValue: ['PENDING'],
        disabledValues: ['DONE'],
        excludeValues: ['CANCELLED']
      },
      global: { stubs: elementStubs }
    })

    expect(wrapper.find('.stub-checkbox-group').attributes('data-size')).toBe('')
    const boxes = wrapper.findAll('.stub-checkbox')
    expect(boxes.map((b) => b.attributes('data-value'))).toEqual(['PENDING', 'DONE'])
    expect(boxes[1].attributes('data-disabled')).toBe('true')

    wrapper.findComponent({ name: 'ElCheckboxGroup' }).vm.$emit('update:modelValue', ['PENDING', 'DONE'])
    await wrapper.vm.$nextTick()

    expect(wrapper.emitted('update:modelValue')?.[0]).toEqual([['PENDING', 'DONE']])
    expect(wrapper.emitted('change')?.[0]?.[0]).toEqual(['PENDING', 'DONE'])
    expect((wrapper.emitted('change')?.[0]?.[1] as DictOptionVO[]).map((i) => i.value)).toEqual(['PENDING', 'DONE'])
  })
})
