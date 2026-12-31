import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '@/locales/zh-CN'
import WorkflowFormDesigner from '../WorkflowFormDesigner.vue'
import FormDesignerInspector from '../FormDesignerInspector.vue'
import WorkflowFormRenderer from '@/components/workflow/WorkflowFormRenderer.vue'
import {
  createDefaultFormItem,
  createEmptyFormSchema,
  flattenFormFields,
  validateFormFieldKey,
  validateFormSchemaFields,
  validateStaticOptionValues,
  type FormFieldItem,
  type FormSchemaV2
} from '@/utils/workflowForm'

function mountFormDesigner(schema: FormSchemaV2) {
  const i18n = createI18n({
    legacy: false,
    locale: 'zh-CN',
    messages: { 'zh-CN': zhCN }
  })
  return mount(WorkflowFormDesigner, {
    props: { schema },
    global: {
      plugins: [i18n],
      stubs: {
        FormDesignerPalette: { template: '<div />' },
        FormDesignerInspector: { template: '<div />' },
        FormPreviewDialog: { template: '<div />' },
        ElButton: { template: '<button @click="$emit(\'click\')"><slot /></button>' },
        FormDesignerCanvasNode: {
          name: 'FormDesignerCanvasNode',
          props: ['items', 'containerId'],
          emits: ['duplicate', 'select', 'select-container', 'move', 'remove', 'drop-widget', 'drop-move'],
          template: `
            <div class="canvas-stub">
              <button
                v-for="(item, idx) in items"
                :key="item.id"
                class="dup-btn"
                :data-idx="idx"
                @click="$emit('duplicate', containerId, idx)"
              >dup</button>
            </div>
          `
        }
      }
    }
  })
}

describe('WorkflowFormDesigner 复制查重与字段标识空白校验 (WF-35 / WF-36)', () => {
  it('WF-35: 连续两次复制同一控件以及复制分组/栅格时，生成全表单唯一字段标识', async () => {
    const schema: FormSchemaV2 = {
      ...createEmptyFormSchema(),
      items: [
        { id: 'f_1', widget: 'INPUT', field: 'codeA', label: '编码A' },
        {
          id: 'sec_1',
          widget: 'SECTION',
          label: '分组1',
          children: [{ id: 'f_2', widget: 'INPUT', field: 'nestedKey', label: '分组字段' }]
        }
      ]
    }
    const wrapper = mountFormDesigner(schema)

    // 在原始控件 codeA 上连续触发两次复制
    await wrapper.find('.dup-btn[data-idx="0"]').trigger('click')
    await wrapper.find('.dup-btn[data-idx="0"]').trigger('click')

    const topFields = flattenFormFields(schema).map((f) => f.field)
    expect(topFields.filter((f) => f.startsWith('codeA'))).toEqual(['codeA', 'codeA_copy_2', 'codeA_copy'])
    expect(new Set(topFields).size).toBe(topFields.length)

    // 复制分组（索引 3），连续复制两次，验证跨分组字段也全部唯一
    await wrapper.find('.dup-btn[data-idx="3"]').trigger('click')
    await wrapper.find('.dup-btn[data-idx="3"]').trigger('click')

    const allFields = flattenFormFields(schema).map((f) => f.field)
    expect(new Set(allFields).size).toBe(allFields.length)
    expect(validateFormSchemaFields(schema)).toBeNull()
  })

  it('WF-36 & WF-35: validateFormFieldKey 拒绝首尾空格、空字符串与重名标识', () => {
    expect(validateFormFieldKey('')).toBe('字段标识不能为空')
    expect(validateFormFieldKey('   ')).toBe('字段标识不能为空')
    expect(validateFormFieldKey(' code ')).toBe('字段标识不能包含首尾空格')
    expect(validateFormFieldKey('codeA', ['codeA'])).toContain('已存在')
    expect(validateFormFieldKey('codeB', ['codeA'])).toBeNull()

    const paddedSchema: FormSchemaV2 = {
      ...createEmptyFormSchema(),
      items: [{ id: 'f_1', widget: 'INPUT', field: ' code ', label: '编码' }]
    }
    expect(validateFormSchemaFields(paddedSchema)?.message).toBe('字段标识不能包含首尾空格')
  })

  it('WF-38 & WF-39: 删除再新增单选项不产生重复值，真实单选控件仅选中唯一项，且拦截空值/大小写/空格冲突', async () => {
    const i18n = createI18n({
      legacy: false,
      locale: 'zh-CN',
      messages: { 'zh-CN': zhCN }
    })
    const radioItem = createDefaultFormItem('RADIO') as FormFieldItem
    radioItem.field = 'choice'
    const schema: FormSchemaV2 = {
      ...createEmptyFormSchema(),
      items: [radioItem]
    }

    const inspector = mount(FormDesignerInspector, {
      props: {
        schema,
        selectedItem: radioItem,
        activeTab: 'item'
      },
      global: {
        plugins: [i18n, ElementPlus]
      }
    })

    // 删除第一项（opt1）后再新增一项 -> 新选项值必须跳过已存在的 opt2
    const removeBtn = inspector.find('.option-row button')
    await removeBtn.trigger('click')
    const addBtn = inspector.findAll('button').find((b) => b.text().includes('添加选项'))
    expect(addBtn).toBeDefined()
    await addBtn!.trigger('click')

    const values = (radioItem.options || []).map((o) => o.value)
    expect(values).toEqual(['opt2', 'opt3'])
    expect(new Set(values).size).toBe(2)

    // 挂载真实 WorkflowFormRenderer + ElementPlus 回填 opt2，断言仅 1 个单选项被选中
    const renderer = mount(WorkflowFormRenderer, {
      props: {
        schema,
        modelValue: { choice: 'opt2' }
      },
      global: {
        plugins: [i18n, ElementPlus]
      }
    })
    expect(renderer.findAll('.el-radio.is-checked').length).toBe(1)

    // WF-38 / WF-39: 静态选项校验拦截空值、重复值、大小写冲突与首尾空格
    expect(validateStaticOptionValues([{ label: '甲', value: '' }])).toContain('未配置选项值')
    expect(
      validateStaticOptionValues([
        { label: '甲', value: 'opt2' },
        { label: '乙', value: 'opt2' }
      ])
    ).toContain('重复')
    expect(
      validateStaticOptionValues([
        { label: '大写A', value: 'A' },
        { label: '小写a', value: 'a' }
      ])
    ).toContain('大小写')
    expect(
      validateStaticOptionValues([
        { label: '甲', value: 'A' },
        { label: '乙', value: ' A ' }
      ])
    ).toContain('首尾空格')
  })
})
