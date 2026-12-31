import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { describe, expect, it, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from '@/locales/zh-CN'
import WorkflowFormDesigner from '../WorkflowFormDesigner.vue'
import FormDesignerInspector from '../FormDesignerInspector.vue'
import WorkflowFormRenderer from '@/components/workflow/WorkflowFormRenderer.vue'
import {
  createDefaultFormItem,
  createEmptyFormSchema,
  flattenFormFields,
  parseFormSchema,
  validateFormFieldKey,
  validateFormSchemaFields,
  validateStaticOptionValues,
  type ConditionFieldReference,
  type FormFieldItem,
  type FormGridItem,
  type FormSchemaV2
} from '@/utils/workflowForm'

function mountFormDesigner(schema: FormSchemaV2, conditionReferences?: ConditionFieldReference[]) {
  const i18n = createI18n({
    legacy: false,
    locale: 'zh-CN',
    messages: { 'zh-CN': zhCN }
  })
  return mount(WorkflowFormDesigner, {
    props: { schema, conditionReferences },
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
              <button
                v-for="(item, idx) in items"
                :key="'rm-' + item.id"
                class="rm-btn"
                :data-idx="idx"
                @click="$emit('remove', containerId, idx)"
              >rm</button>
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

    // WF-39 延伸：统一 Unicode 小写比较口径，I/ı 与 σ/ς 允许共存，Σ/σ 与 A/a 拒绝
    expect(
      validateStaticOptionValues([
        { label: '拉丁I', value: 'I' },
        { label: '无点i', value: '\u0131' }
      ])
    ).toBeNull()
    expect(
      validateStaticOptionValues([
        { label: '普通sigma', value: '\u03c3' },
        { label: '词尾sigma', value: '\u03c2' }
      ])
    ).toBeNull()
    expect(
      validateStaticOptionValues([
        { label: '大写Sigma', value: '\u03a3' },
        { label: '小写sigma', value: '\u03c3' }
      ])
    ).toContain('大小写')
  })

  it('WF-43: 栅格缩列（双列转单列再切回、三列转两列、含嵌套分组及删列）按序迁移子项且持久化重开完整保留', async () => {
    const i18n = createI18n({
      legacy: false,
      locale: 'zh-CN',
      messages: { 'zh-CN': zhCN }
    })

    // 1. 双列第二列放数字控件 -> 切单列 -> 再切回双列，子控件及规则不得丢失
    const gridTwoCols: FormGridItem = {
      id: 'grid_1',
      widget: 'GRID',
      gutter: 16,
      cols: [
        { id: 'col_1', span: 12, children: [] },
        {
          id: 'col_2',
          span: 12,
          children: [
            {
              id: 'num_1',
              widget: 'NUMBER',
              field: 'amount',
              label: '申请金额',
              rules: { required: true, min: 1 }
            }
          ]
        }
      ]
    }
    const schema1: FormSchemaV2 = { ...createEmptyFormSchema(), items: [gridTwoCols] }
    const inspector1 = mount(FormDesignerInspector, {
      props: { schema: schema1, selectedItem: gridTwoCols, activeTab: 'item' },
      global: { plugins: [i18n, ElementPlus] }
    })

    const singlePresetBtn = inspector1.findAll('.preset-btns button').find((b) => b.text().includes('单列'))
    const twoPresetBtn = inspector1.findAll('.preset-btns button').find((b) => b.text().includes('两列均分'))
    expect(singlePresetBtn).toBeDefined()
    expect(twoPresetBtn).toBeDefined()

    await singlePresetBtn!.trigger('click')
    expect(gridTwoCols.cols.length).toBe(1)
    expect(gridTwoCols.cols[0].children.map((c) => c.id)).toEqual(['num_1'])

    await twoPresetBtn!.trigger('click')
    expect(gridTwoCols.cols.length).toBe(2)
    const fieldsAfterRoundTrip = flattenFormFields(schema1)
    expect(fieldsAfterRoundTrip.length).toBe(1)
    expect(fieldsAfterRoundTrip[0].id).toBe('num_1')
    expect(fieldsAfterRoundTrip[0].field).toBe('amount')
    expect(fieldsAfterRoundTrip[0].rules).toEqual({ required: true, min: 1 })

    // 2. 三列转两列，第三列包含普通字段与嵌套分组 -> 按序迁入第二列末尾，保存重开（parseFormSchema）完全保留
    const gridThreeCols: FormGridItem = {
      id: 'grid_3',
      widget: 'GRID',
      gutter: 16,
      cols: [
        {
          id: 'c1',
          span: 8,
          children: [{ id: 'f_a', widget: 'INPUT', field: 'fieldA', label: '字段A' }]
        },
        {
          id: 'c2',
          span: 8,
          children: [{ id: 'f_b', widget: 'INPUT', field: 'fieldB', label: '字段B' }]
        },
        {
          id: 'c3',
          span: 8,
          children: [
            { id: 'f_c', widget: 'NUMBER', field: 'fieldC', label: '字段C', rules: { max: 999 } },
            {
              id: 'sec_nested',
              widget: 'SECTION',
              label: '嵌套分组',
              children: [{ id: 'f_d', widget: 'INPUT', field: 'fieldD', label: '嵌套字段D' }]
            }
          ]
        }
      ]
    }
    const schema3: FormSchemaV2 = { ...createEmptyFormSchema(), items: [gridThreeCols] }
    const inspector3 = mount(FormDesignerInspector, {
      props: { schema: schema3, selectedItem: gridThreeCols, activeTab: 'item' },
      global: { plugins: [i18n, ElementPlus] }
    })
    const toTwoBtn = inspector3.findAll('.preset-btns button').find((b) => b.text().includes('两列均分'))
    await toTwoBtn!.trigger('click')

    expect(gridThreeCols.cols.length).toBe(2)
    expect(gridThreeCols.cols[0].children.map((c) => c.id)).toEqual(['f_a'])
    expect(gridThreeCols.cols[1].children.map((c) => c.id)).toEqual(['f_b', 'f_c', 'sec_nested'])

    // 模拟保存草稿后重新打开
    const reopened = parseFormSchema(JSON.stringify(schema3))
    expect(flattenFormFields(reopened).map((f) => f.field)).toEqual(['fieldA', 'fieldB', 'fieldC', 'fieldD'])

    // 3. 手动点击删除第二列按钮 -> 第二列子项迁入第一列末尾
    const deleteColBtns = inspector3.findAll('.col-editor-row button')
    await deleteColBtns[1].trigger('click')
    expect(gridThreeCols.cols.length).toBe(1)
    expect(gridThreeCols.cols[0].children.map((c) => c.id)).toEqual(['f_a', 'f_b', 'f_c', 'sec_nested'])
  })

  it('WF-42: 字段被条件引用时在属性面板列出受影响条件，删除前确认并支持取消', async () => {
    const i18n = createI18n({
      legacy: false,
      locale: 'zh-CN',
      messages: { 'zh-CN': zhCN }
    })
    const amountField: FormFieldItem = { id: 'f_amt', widget: 'NUMBER', field: 'amount', label: '金额' }
    const schema: FormSchemaV2 = { ...createEmptyFormSchema(), items: [amountField] }
    const refs: ConditionFieldReference[] = [
      {
        nodeId: 'cond_1',
        nodeName: '金额分支',
        branchId: 'b1',
        branchLabel: '大额审批',
        expression: 'start.amount',
        fieldKey: 'amount',
        firstSegment: 'amount',
        namespace: 'start'
      }
    ]

    const inspector = mount(FormDesignerInspector, {
      props: { schema, selectedItem: amountField, activeTab: 'item', conditionReferences: refs },
      global: { plugins: [i18n, ElementPlus] }
    })
    expect(inspector.find('.wf-fd-cond-ref-tip').text()).toContain('金额分支/大额审批 (start.amount)')

    // 删除被引用字段：用户取消时保留，确认后才移除
    const confirmSpy = vi.spyOn(ElMessageBox, 'confirm')
    confirmSpy.mockRejectedValueOnce('cancel').mockResolvedValueOnce('confirm' as never)

    const designer = mountFormDesigner(schema, refs)
    await designer.find('.rm-btn[data-idx="0"]').trigger('click')
    await flushPromises()
    expect(schema.items.length).toBe(1)

    await designer.find('.rm-btn[data-idx="0"]').trigger('click')
    await flushPromises()
    expect(schema.items.length).toBe(0)
    confirmSpy.mockRestore()
  })
})
