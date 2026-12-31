import { describe, expect, it } from 'vitest'
import {
  compareDecimalValues,
  compileFormRules,
  computeApprovalFormDiff,
  createDefaultFormItem,
  createEmptyFormSchema,
  hasInvalidFormPath,
  validateFormSchemaFields,
  isFormFieldValueEqual,
  migrateFormDataForSchemaWithReport,
  normalizeExactDecimal,
  parseFormDataPreservingDecimals,
  validateFormFieldKey,
  type FormFieldItem,
  type FormSchemaV2
} from '../workflowForm'

describe('数字范围与精度联查 WF-48', () => {
  it.each([
    [1.001, 1.009, 2, false],
    [-1.009, -1.001, 2, false],
    [0.1, 0.9, 0, false],
    [1.001, 1.001, 2, false],
    [1.001, 1.01, 2, true],
    [-1.009, -1, 2, true],
    [-0.1, 0.1, 0, true],
    [1.009, 1.011, 2, true],
    [1.001, 1.009, undefined, true]
  ] as const)('范围 %s 至 %s、精度 %s，可发布 %s', (min, max, precision, valid) => {
    const schema = createEmptyFormSchema()
    const field = createDefaultFormItem('NUMBER') as FormFieldItem
    field.rules = { required: true, min, max }
    field.props = { precision }
    schema.items.push(field)
    expect(validateFormSchemaFields(schema) === null).toBe(valid)
  })
})

describe('工作流发布校验 WF-45 至 WF-47', () => {
  it('拒绝无效正则并按整个输入匹配候选分支', () => {
    const schema = createEmptyFormSchema()
    const field = createDefaultFormItem('INPUT') as FormFieldItem
    schema.items.push(field)
    field.rules = { pattern: '[' }
    expect(validateFormSchemaFields(schema)?.field).toBe(field)
    field.rules.pattern = '[0-9]+|OK'
    expect(validateFormSchemaFields(schema)).toBeNull()
    const rules = compileFormRules(schema)[field.field] as Array<{
      validator: (rule: unknown, value: string, callback: (err?: Error) => void) => void
    }>
    const check = (value: string) => new Promise<boolean>((resolve) => {
      rules[0]!.validator({}, value, (err) => resolve(!err))
    })
    return Promise.all(['123', 'OK', 'abc123', '123abc', 'xOK'].map(check)).then((results) => {
      expect(results).toEqual([true, true, false, false, false])
    })
  })

  it('比较数字和文本长度边界，允许单边和相等边界', () => {
    const schema = createEmptyFormSchema()
    const field = createDefaultFormItem('NUMBER') as FormFieldItem
    schema.items.push(field)
    field.rules = { min: 5, max: 3 }
    expect(validateFormSchemaFields(schema)?.field).toBe(field)
    field.rules = { min: 0, max: 0 }
    expect(validateFormSchemaFields(schema)).toBeNull()
    field.rules = { max: -1 }
    expect(validateFormSchemaFields(schema)).toBeNull()
    field.widget = 'TEXTAREA'
    field.rules = { minLength: 6, maxLength: 2 }
    expect(validateFormSchemaFields(schema)?.field).toBe(field)
  })

  it('拒绝表单路径空段和段外空格，保留模板与动态输出', () => {
    for (const path of ['start. total', 'form .x', 'form.x..id', 'start.x.', '{{ }}', '{{start.x', 'start.x}}', '{{{{start.x}}}}', 'ai_1..risk']) {
      expect(hasInvalidFormPath(path)).toBe(true)
    }
    expect(hasInvalidFormPath('{{ start.total }}')).toBe(false)
    expect(hasInvalidFormPath('{{ ai_1.risk }}')).toBe(false)
    expect(hasInvalidFormPath('ai_1.risk')).toBe(false)
  })
})

describe('workflowForm (WF-21, WF-22, WF-23)', () => {
  it('preserves high-precision scientific notation consistently with plain decimals (WF-23)', () => {
    const plain = parseFormDataPreservingDecimals('{"amount":0.0000000001234567890123456789}')
    const negExp = parseFormDataPreservingDecimals('{"amount":1.234567890123456789E-10}')
    const shiftedNegExp = parseFormDataPreservingDecimals('{"amount":12.34567890123456789e-11}')

    expect(negExp.amount).toBe('0.0000000001234567890123456789')
    expect(plain.amount).toBe(negExp.amount)
    expect(shiftedNegExp.amount).toBe(negExp.amount)

    const posExp = parseFormDataPreservingDecimals('{"amount":1.234567890123456789e+20}')
    const plainBig = parseFormDataPreservingDecimals('{"amount":123456789012345678900}')
    expect(posExp.amount).toBe('123456789012345678900')
    expect(posExp.amount).toBe(plainBig.amount)

    // 同一数值的普通表示、正指数、负指数比较完全等价
    expect(normalizeExactDecimal('1.234567890123456789E-10')).toBe('0.0000000001234567890123456789')
    expect(isFormFieldValueEqual('1.234567890123456789E-10', '0.0000000001234567890123456789', 'NUMBER')).toBe(true)
    expect(isFormFieldValueEqual('1.234567890123456789e+20', '123456789012345678900', 'NUMBER')).toBe(true)
    expect(compareDecimalValues('1.234567890123456789E-10', '1.234567890123456788E-10')).toBe(1)
    expect(compareDecimalValues('99.999999999999999', 100)).toBe(-1)

    // 不丢失精度的普通科学计数法（如 1e2）仍保持数字语义并与 100 一致
    expect(parseFormDataPreservingDecimals('{"amount":1e2}').amount).toBe(100)
    expect(isFormFieldValueEqual(100, '1e2', 'NUMBER')).toBe(true)
  })

  it('validates static options on schema migration while keeping renamed labels and dynamic widgets (WF-22)', () => {
    const v2Schema: FormSchemaV2 = {
      version: 2,
      formConfig: { labelWidth: 110, labelPosition: 'right', gutter: 16 },
      items: [
        {
          id: 'f1',
          field: 'choice',
          label: '下拉选择',
          widget: 'SELECT',
          options: [{ label: '新选项', value: 'NEW' }]
        },
        {
          id: 'f2',
          field: 'renamed',
          label: '仅改标签',
          widget: 'RADIO',
          options: [{ label: '新版标签名', value: 'KEEP' }]
        },
        {
          id: 'f3',
          field: 'tags',
          label: '多选标签',
          widget: 'CHECKBOX',
          options: [
            { label: '标签A', value: 'A' },
            { label: '标签B', value: 'B' }
          ]
        },
        {
          id: 'f4',
          field: 'dictVal',
          label: '数据字典',
          widget: 'DICT_SELECT',
          dictCode: 'biz_type'
        },
        {
          id: 'f5',
          field: 'owner',
          label: '负责人',
          widget: 'USER_SELECT'
        }
      ]
    }

    const report = migrateFormDataForSchemaWithReport(
      v2Schema,
      {
        choice: 'OLD',
        renamed: 'KEEP',
        tags: ['A', 'REMOVED'],
        dictVal: 'CUSTOM_DICT_CODE',
        owner: 'user-1'
      },
      {},
      'EDIT'
    )

    expect(report.formData.choice).toBe('')
    expect(report.formData.renamed).toBe('KEEP')
    expect(report.formData.tags).toEqual(['A'])
    expect(report.formData.dictVal).toBe('CUSTOM_DICT_CODE')
    expect(report.formData.owner).toBe('user-1')
    expect(report.invalidOptionFields).toEqual(['下拉选择', '多选标签'])
  })

  it('uses raw server baseline (null for missing fields) instead of synthesized UI defaults in approval diff (WF-21)', () => {
    const schema: FormSchemaV2 = {
      version: 2,
      formConfig: { labelWidth: 110, labelPosition: 'right', gutter: 16 },
      items: [{ id: 'sw1', field: 'flag', label: '加急开关', widget: 'SWITCH' }]
    }

    // 1. 服务端从未填写（rawServerData = {}），UI 补值为 false，用户打开改为 true -> baseFormData.flag 必须为 null
    const firstFill = computeApprovalFormDiff(
      schema,
      { flag: 'EDIT' },
      { flag: false },
      { flag: true },
      'READONLY',
      {}
    )
    expect(firstFill).toEqual({
      formData: { flag: true },
      baseFormData: { flag: null }
    })

    // 2. 服务端已存 false，用户打开改为 true -> baseFormData.flag 为 false
    const fromStoredFalse = computeApprovalFormDiff(
      schema,
      { flag: 'EDIT' },
      { flag: false },
      { flag: true },
      'READONLY',
      { flag: false }
    )
    expect(fromStoredFalse).toEqual({
      formData: { flag: true },
      baseFormData: { flag: false }
    })

    // 3. 审批节点设为 REQUIRED 且服务端缺失时，即使保留 UI 默认值 false 也应随 baseFormData.flag=null 提交，避免后端必填拦截
    const requiredDefaultFill = computeApprovalFormDiff(
      schema,
      { flag: 'REQUIRED' },
      { flag: false },
      { flag: false },
      'READONLY',
      {}
    )
    expect(requiredDefaultFill).toEqual({
      formData: { flag: false },
      baseFormData: { flag: null }
    })

    // 4. 非必填开关服务端缺失时，若用户主动操作过（如先开再关），应显式提交 false + base=null；未操作不提交
    expect(
      computeApprovalFormDiff(schema, { flag: 'EDIT' }, { flag: false }, { flag: false }, 'READONLY', {}, new Set(['flag']))
    ).toEqual({
      formData: { flag: false },
      baseFormData: { flag: null }
    })
    expect(
      computeApprovalFormDiff(schema, { flag: 'EDIT' }, { flag: false }, { flag: false }, 'READONLY', {}, new Set())
    ).toEqual({})
  })

  it('clears old values when static options become empty array [] and omits default props.min on NUMBER (WF-22 & WF-26)', () => {
    const emptyOptsSchema: FormSchemaV2 = {
      version: 2,
      formConfig: { labelWidth: 110, labelPosition: 'right', gutter: 16 },
      items: [
        { id: 's1', field: 'choice', label: '下拉选择', widget: 'SELECT', options: [] },
        { id: 'r1', field: 'level', label: '单选级别', widget: 'RADIO', options: [] },
        { id: 'c1', field: 'tags', label: '多选标签', widget: 'CHECKBOX', options: [] },
        { id: 'd1', field: 'dictVal', label: '动态字典', widget: 'DICT_SELECT', dictCode: 'sys_status' }
      ]
    }
    const report = migrateFormDataForSchemaWithReport(
      emptyOptsSchema,
      { choice: 'OLD', level: 'HIGH', tags: ['A'], dictVal: 'ACTIVE' },
      {},
      'EDIT'
    )
    expect(report.formData).toEqual({
      choice: '',
      level: '',
      tags: [],
      dictVal: 'ACTIVE'
    })
    expect(report.invalidOptionFields).toEqual(['下拉选择', '单选级别', '多选标签'])

    const numberItem = createDefaultFormItem('NUMBER') as FormFieldItem
    expect(numberItem.props?.min).toBeUndefined()
  })

  it('validates reserved/dotted field keys and enforces decimal precision 0/2/6/unset while preserving unedited legacy values (WF-31 & WF-32)', async () => {
    // WF-31：字段标识保留名与带点号校验
    expect(validateFormFieldKey('title')).toContain('保留')
    expect(validateFormFieldKey('starterId')).toContain('保留')
    expect(validateFormFieldKey('starterName')).toContain('保留')
    expect(validateFormFieldKey('cost.total')).toContain('点号')
    expect(validateFormFieldKey('budget_total')).toBeNull()

    // WF-32：小数精度校验（0、2、6、不设置）及未编辑存量原值保护
    const schema: FormSchemaV2 = {
      version: 2,
      formConfig: { labelWidth: 110, labelPosition: 'right', gutter: 16 },
      items: [
        { id: 'n0', field: 'qty', label: '数量', widget: 'NUMBER', props: { precision: 0 } },
        { id: 'n2', field: 'amount', label: '金额', widget: 'NUMBER', props: { precision: 2 } },
        { id: 'n6', field: 'rate', label: '汇率', widget: 'NUMBER', props: { precision: 6 } },
        { id: 'nu', field: 'rawNum', label: '无限制', widget: 'NUMBER' }
      ]
    }
    const runValidator = (rulesMap: ReturnType<typeof compileFormRules>, field: string, value: unknown) =>
      new Promise<string | null>((resolve) => {
        const list = rulesMap[field] as Array<{ validator?: (r: unknown, v: unknown, cb: (e?: Error) => void) => void }>
        const validator = list?.[0]?.validator
        if (!validator) return resolve(null)
        validator({}, value, (err?: Error) => resolve(err ? err.message : null))
      })

    const rules = compileFormRules(schema, {}, 'EDIT', false)
    expect(await runValidator(rules, 'qty', '12')).toBeNull()
    expect(await runValidator(rules, 'qty', '12.5')).toContain('整数')
    expect(await runValidator(rules, 'amount', '12.34')).toBeNull()
    expect(await runValidator(rules, 'amount', '12.3456')).toContain('最多允许 2 位小数')
    expect(await runValidator(rules, 'rate', '1.123456')).toBeNull()
    expect(await runValidator(rules, 'rate', '1.1234567')).toContain('最多允许 6 位小数')
    expect(await runValidator(rules, 'rawNum', '99.999999999999999')).toBeNull()

    // 审批态保留未编辑的存量超精度值，但主动编辑为其他超精度值时拦截
    const approvalRules = compileFormRules(schema, { amount: 'EDIT' }, 'READONLY', false, {
      amount: '99.999999999999999'
    })
    expect(await runValidator(approvalRules, 'amount', '99.999999999999999')).toBeNull()
    expect(await runValidator(approvalRules, 'amount', '12.3456')).toContain('最多允许 2 位小数')
  })
})
