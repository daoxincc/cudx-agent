import type { FormItemRule, FormRules } from 'element-plus'
import type { FieldPermission, WorkflowFormField } from '@/api/workflow'
import { logWarn } from './errorLog'
import { i18n } from '@/locales'

export type FormLayoutWidget = 'GRID' | 'SECTION' | 'DIVIDER'
export type FormFieldWidget =
  | 'INPUT'
  | 'TEXTAREA'
  | 'NUMBER'
  | 'SELECT'
  | 'RADIO'
  | 'CHECKBOX'
  | 'SWITCH'
  | 'DATE'
  | 'DATERANGE'
  | 'DICT_SELECT'
  | 'USER_SELECT'

export type FormWidgetType = FormLayoutWidget | FormFieldWidget

export interface FormValidationRules {
  required?: boolean
  requiredMessage?: string
  minLength?: number
  maxLength?: number
  min?: number
  max?: number
  patternPreset?: string
  pattern?: string
  patternMessage?: string
}

export interface FormOptionItem {
  label: string
  value: string
}

export interface FormFieldItem {
  id: string
  widget: FormFieldWidget
  field: string
  label: string
  placeholder?: string
  defaultValue?: any
  span?: number
  options?: FormOptionItem[]
  dictCode?: string
  multiple?: boolean
  props?: Record<string, any>
  rules?: FormValidationRules
}

export interface FormGridCol {
  id: string
  span: number
  children: FormItem[]
}

export interface FormGridItem {
  id: string
  widget: 'GRID'
  gutter?: number
  cols: FormGridCol[]
}

export interface FormSectionItem {
  id: string
  widget: 'SECTION'
  label: string
  description?: string
  children: FormItem[]
}

export interface FormDividerItem {
  id: string
  widget: 'DIVIDER'
  label: string
}

export type FormItem = FormFieldItem | FormGridItem | FormSectionItem | FormDividerItem

export interface FormSchemaConfig {
  labelWidth: number
  labelPosition: 'left' | 'right' | 'top'
  gutter: number
}

export interface FormSchemaV2 {
  version: 2
  formConfig: FormSchemaConfig
  items: FormItem[]
}

export interface PatternPreset {
  key: string
  label: string
  pattern: string
  message: string
}

export const PATTERN_PRESETS: PatternPreset[] = [
  { key: '', label: '无预设', pattern: '', message: '' },
  {
    key: 'PHONE',
    label: '中国大陆手机号',
    pattern: '^1[3-9]\\d{9}$',
    message: '请输入正确的 11 位手机号'
  },
  {
    key: 'EMAIL',
    label: '电子邮箱',
    pattern: '^[\\w.-]+@[\\w.-]+\\.[a-zA-Z]{2,}$',
    message: '请输入正确的电子邮箱地址'
  },
  {
    key: 'ID_CARD',
    label: '身份证号',
    pattern: '^(?:\\d{15}|\\d{17}[\\dXx])$',
    message: '请输入正确的身份证号码'
  },
  {
    key: 'URL',
    label: '网址链接（HTTP/HTTPS）',
    pattern: '^https?://\\S+$',
    message: '请输入以 http:// 或 https:// 开头的有效网址'
  },
  {
    key: 'POS_INT',
    label: '正整数',
    pattern: '^[1-9]\\d*$',
    message: '请输入大于 0 的整数'
  }
]

export const WIDGET_LABELS: Record<FormWidgetType, string> = {
  GRID: '栅格分栏',
  SECTION: '分组区块',
  DIVIDER: '分割线',
  INPUT: '单行文本',
  TEXTAREA: '多行文本',
  NUMBER: '数字 / 金额',
  SELECT: '下拉选择',
  RADIO: '单选框组',
  CHECKBOX: '多选框组',
  SWITCH: '开关',
  DATE: '日期选择',
  DATERANGE: '日期范围',
  DICT_SELECT: '数据字典',
  USER_SELECT: '人员选择'
}

export const FIELD_PERMISSION_OPTIONS: Array<{
  value: FieldPermission
  label: string
  tagType: 'primary' | 'danger' | 'info' | 'warning'
}> = [
  { value: 'EDIT', label: '可修改', tagType: 'primary' },
  { value: 'REQUIRED', label: '强制必填', tagType: 'danger' },
  { value: 'READONLY', label: '只读', tagType: 'info' },
  { value: 'HIDDEN', label: '隐藏', tagType: 'warning' }
]

let uidCounter = 1

export function nextFormUid(prefix: string): string {
  uidCounter += 1
  return `${prefix}_${Date.now().toString(36).slice(-4)}${uidCounter.toString(36)}`
}

export function createEmptyFormSchema(): FormSchemaV2 {
  return {
    version: 2,
    formConfig: {
      labelWidth: 110,
      labelPosition: 'right',
      gutter: 16
    },
    items: []
  }
}

export function isLayoutWidget(item: FormItem): item is FormGridItem | FormSectionItem | FormDividerItem {
  return item.widget === 'GRID' || item.widget === 'SECTION' || item.widget === 'DIVIDER'
}

export function isFieldWidget(item: FormItem): item is FormFieldItem {
  return !isLayoutWidget(item)
}

export function createDefaultFormItem(widget: FormWidgetType): FormItem {
  const id = nextFormUid(widget.toLowerCase())
  if (widget === 'GRID') {
    return {
      id,
      widget: 'GRID',
      gutter: 16,
      cols: [
        { id: nextFormUid('col'), span: 12, children: [] },
        { id: nextFormUid('col'), span: 12, children: [] }
      ]
    }
  }
  if (widget === 'SECTION') {
    return {
      id,
      widget: 'SECTION',
      label: '分组信息',
      description: '',
      children: []
    }
  }
  if (widget === 'DIVIDER') {
    return {
      id,
      widget: 'DIVIDER',
      label: '分割标题'
    }
  }

  const baseField: FormFieldItem = {
    id,
    widget,
    field: `field_${id.slice(-5)}`,
    label: WIDGET_LABELS[widget] || '字段',
    placeholder: '',
    rules: { required: false }
  }

  if (widget === 'NUMBER') {
    baseField.props = { precision: 2 }
    baseField.placeholder = '请输入数字'
  } else if (widget === 'TEXTAREA') {
    baseField.props = { rows: 3 }
    baseField.placeholder = '请输入内容'
  } else if (widget === 'SELECT' || widget === 'RADIO' || widget === 'CHECKBOX') {
    baseField.options = [
      { label: '选项一', value: 'opt1' },
      { label: '选项二', value: 'opt2' }
    ]
    if (widget === 'CHECKBOX') {
      baseField.defaultValue = []
    }
  } else if (widget === 'SWITCH') {
    baseField.defaultValue = false
  } else if (widget === 'DATE') {
    baseField.props = { valueFormat: 'YYYY-MM-DD', type: 'date' }
    baseField.placeholder = '请选择日期'
  } else if (widget === 'DATERANGE') {
    baseField.props = { valueFormat: 'YYYY-MM-DD' }
    baseField.defaultValue = []
  } else if (widget === 'DICT_SELECT') {
    baseField.dictCode = ''
    baseField.multiple = false
    baseField.placeholder = '请选择字典项'
  } else if (widget === 'USER_SELECT') {
    baseField.multiple = false
    baseField.placeholder = '请选择人员'
  } else {
    baseField.placeholder = '请输入'
  }
  return baseField
}

/**
 * 解析表单 Schema JSON，自动兼容 Phase 1 平铺数组格式并升级为 v2 树形布局结构。
 */
export function parseFormSchema(raw?: string | null): FormSchemaV2 {
  if (!raw || !raw.trim()) {
    return createEmptyFormSchema()
  }
  try {
    const parsed = JSON.parse(raw)
    if (Array.isArray(parsed)) {
      const legacyFields = parsed as WorkflowFormField[]
      const items: FormItem[] = legacyFields
        .filter((f) => f && f.field)
        .map((f) => {
          const widget: FormFieldWidget =
            f.type === 'number'
              ? 'NUMBER'
              : f.type === 'textarea'
                ? 'TEXTAREA'
                : f.type === 'select'
                  ? 'SELECT'
                  : 'INPUT'
          return {
            id: nextFormUid('legacy'),
            widget,
            field: f.field,
            label: f.label || f.field,
            placeholder: f.placeholder || '',
            options: Array.isArray(f.options)
              ? f.options.map((opt) => ({ label: opt, value: opt }))
              : undefined,
            props: widget === 'TEXTAREA' ? { rows: 3 } : undefined,
            rules: { required: Boolean(f.required) }
          }
        })
      return {
        version: 2,
        formConfig: { labelWidth: 110, labelPosition: 'right', gutter: 16 },
        items
      }
    }
    if (parsed && typeof parsed === 'object' && Array.isArray(parsed.items)) {
      return {
        version: 2,
        formConfig: {
          labelWidth: Number(parsed.formConfig?.labelWidth) || 110,
          labelPosition: parsed.formConfig?.labelPosition || 'right',
          gutter: Number(parsed.formConfig?.gutter) || 16
        },
        items: parsed.items
      }
    }
  } catch (err: unknown) {
    logWarn('WorkflowForm', '解析表单 Schema JSON 失败，已回退为空表单定义', err)
    return createEmptyFormSchema()
  }
  return createEmptyFormSchema()
}

/**
 * 递归提取表单中所有业务字段定义（按展示顺序）。
 */
export function flattenFormFields(schema: FormSchemaV2): FormFieldItem[] {
  const result: FormFieldItem[] = []
  const walk = (list: FormItem[]) => {
    for (const item of list) {
      if (item.widget === 'GRID') {
        for (const col of item.cols || []) {
          walk(col.children || [])
        }
      } else if (item.widget === 'SECTION') {
        walk(item.children || [])
      } else if (item.widget === 'DIVIDER') {
        continue
      } else if (item.field) {
        result.push(item)
      }
    }
  }
  walk(schema.items || [])
  return result
}

const DECIMAL_LITERAL_RE = /^([+-]?)(\d+)(?:\.(\d+))?(?:[eE]([+-]?\d+))?$/
const MAX_DECIMAL_EXP = 350

/**
 * 将十进制数字字面量（支持普通小数与正/负科学计数法）无损规范化为去除多余前导零与小数尾零的纯十进制字符串。
 * 超过安全指数上界或格式非法时返回 null。
 */
export function normalizeExactDecimal(raw: string): string | null {
  const trimmed = raw.trim()
  const match = DECIMAL_LITERAL_RE.exec(trimmed)
  if (!match) {
    return null
  }
  const negative = match[1] === '-'
  const rawInt = match[2]
  const rawFrac = match[3] || ''
  const rawExp = match[4]
  const exp = rawExp ? Number(rawExp) : 0
  if (!Number.isSafeInteger(exp) || Math.abs(exp) > MAX_DECIMAL_EXP) {
    return null
  }

  const digits = `${rawInt}${rawFrac}`
  if (/^0+$/.test(digits)) {
    return '0'
  }

  const pointPos = rawInt.length + exp
  let plain: string
  if (pointPos <= 0) {
    plain = `0.${'0'.repeat(-pointPos)}${digits}`
  } else if (pointPos >= digits.length) {
    plain = `${digits}${'0'.repeat(pointPos - digits.length)}`
  } else {
    plain = `${digits.slice(0, pointPos)}.${digits.slice(pointPos)}`
  }

  const [intPartRaw, fracPartRaw = ''] = plain.split('.')
  const intPart = intPartRaw.replace(/^0+(?=\d)/, '')
  const fracPart = fracPartRaw.replace(/0+$/, '')
  if (intPart === '0' && fracPart === '') {
    return '0'
  }
  return `${negative ? '-' : ''}${intPart}${fracPart ? `.${fracPart}` : ''}`
}

/**
 * 无损比较两个十进制数值（支持 number 与普通/科学计数法字符串）。
 * 返回 -1 / 0 / 1；若任一参数无法解析为有限十进制数则返回 null。
 */
export function compareDecimalValues(a: string | number, b: string | number): number | null {
  const normA = normalizeExactDecimal(String(a))
  const normB = normalizeExactDecimal(String(b))
  if (normA === null || normB === null) {
    return null
  }
  if (normA === normB) {
    return 0
  }
  const negA = normA.startsWith('-')
  const negB = normB.startsWith('-')
  if (negA !== negB) {
    return negA ? -1 : 1
  }
  const bodyA = negA ? normA.slice(1) : normA
  const bodyB = negB ? normB.slice(1) : normB
  const [intA, fracA = ''] = bodyA.split('.')
  const [intB, fracB = ''] = bodyB.split('.')

  let magCmp = 0
  if (intA.length !== intB.length) {
    magCmp = intA.length < intB.length ? -1 : 1
  } else if (intA !== intB) {
    magCmp = intA < intB ? -1 : 1
  } else {
    const maxFrac = Math.max(fracA.length, fracB.length)
    const paddedA = fracA.padEnd(maxFrac, '0')
    const paddedB = fracB.padEnd(maxFrac, '0')
    if (paddedA !== paddedB) {
      magCmp = paddedA < paddedB ? -1 : 1
    }
  }
  return negA ? -magCmp : magCmp
}

/**
 * 判断 JSON 数字字面量转成 JavaScript Number 后是否会发生精度丢失（统一覆盖普通小数与科学计数法）。
 */
export function wouldLoseJsNumberPrecision(rawLiteral: string): boolean {
  const num = Number(rawLiteral)
  if (!Number.isFinite(num)) {
    return true
  }
  const normalizedRaw = normalizeExactDecimal(rawLiteral)
  if (normalizedRaw === null) {
    return true
  }
  if (!normalizedRaw.includes('.') && !Number.isSafeInteger(num)) {
    return true
  }
  const normalizedJs = normalizeExactDecimal(String(num))
  return normalizedJs === null || normalizedRaw !== normalizedJs
}

/**
 * 解析表单 JSON 对象字符串：对超出 JS Number 精确表示的高精度十进制数字（含科学计数法）
 * 自动无损规范化并保留为纯十进制字符串，避免审批详情初始化时被原生 JSON.parse 静默舍入。
 */
export function parseFormDataPreservingDecimals(rawJson?: string | null): Record<string, unknown> {
  if (!rawJson || !rawJson.trim()) {
    return {}
  }
  let out = ''
  let i = 0
  const len = rawJson.length
  while (i < len) {
    const ch = rawJson[i]
    if (ch === '"') {
      // 跳过 JSON 字符串字面量（正确处理转义引号）
      const start = i
      i += 1
      while (i < len) {
        if (rawJson[i] === '\\') {
          i += 2
        } else if (rawJson[i] === '"') {
          i += 1
          break
        } else {
          i += 1
        }
      }
      out += rawJson.slice(start, i)
      continue
    }
    if (ch === '-' || (ch >= '0' && ch <= '9')) {
      const start = i
      i += 1
      while (i < len && /[0-9.eE+-]/.test(rawJson[i])) {
        i += 1
      }
      const token = rawJson.slice(start, i)
      if (/^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?$/.test(token) && wouldLoseJsNumberPrecision(token)) {
        const normalized = normalizeExactDecimal(token) ?? token
        out += `"${normalized}"`
      } else {
        out += token
      }
      continue
    }
    out += ch
    i += 1
  }
  const parsed = JSON.parse(out)
  return parsed && typeof parsed === 'object' && !Array.isArray(parsed)
    ? (parsed as Record<string, unknown>)
    : {}
}

/**
 * 深拷贝单个表单字段值（兼容数组与纯对象）。
 */
export function cloneFormValue<T>(value: T): T {
  if (Array.isArray(value)) {
    return value.map((item) => cloneFormValue(item)) as T
  }
  if (value !== null && typeof value === 'object') {
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      out[k] = cloneFormValue(v)
    }
    return out as T
  }
  return value
}

/**
 * 提取静态选项控件（SELECT / RADIO / CHECKBOX）的合法选项值集合；
 * 当明确声明了 options 数组（含空数组 []）时返回合法值 Set（空数组返回空 Set，拒绝任何非空值）；
 * 未声明 options 或动态数据源控件（DICT_SELECT / USER_SELECT）返回 null。
 */
function getStaticOptionValues(field: FormFieldItem): Set<string> | null {
  if (field.widget !== 'SELECT' && field.widget !== 'RADIO' && field.widget !== 'CHECKBOX') {
    return null
  }
  if (!Array.isArray(field.options)) {
    return null
  }
  return new Set(
    field.options
      .map((opt) => (opt && opt.value !== undefined && opt.value !== null ? String(opt.value) : ''))
      .filter((v) => v.trim() !== '')
  )
}

/**
 * 判断候选值是否与目标表单字段控件类型及静态选项定义兼容。
 */
export function isValueCompatibleWithField(field: FormFieldItem, value: unknown): boolean {
  if (value === undefined || value === null) {
    return true
  }
  if (field.widget === 'NUMBER') {
    if (typeof value === 'number') {
      return Number.isFinite(value)
    }
    if (typeof value === 'string') {
      const trimmed = value.trim()
      return trimmed === '' || (normalizeExactDecimal(trimmed) !== null && Number.isFinite(Number(trimmed)))
    }
    return false
  }
  if (field.widget === 'SWITCH') {
    return typeof value === 'boolean'
  }
  if (field.widget === 'CHECKBOX' || field.widget === 'DATERANGE' || field.multiple) {
    if (!Array.isArray(value)) {
      return false
    }
    const allowed = getStaticOptionValues(field)
    if (allowed) {
      return value.every((item) => item !== null && item !== undefined && allowed.has(String(item)))
    }
    return true
  }
  if (Array.isArray(value) || typeof value === 'object') {
    return false
  }
  const allowed = getStaticOptionValues(field)
  if (allowed) {
    const str = String(value)
    return str === '' || allowed.has(str)
  }
  return true
}

/**
 * 获取表单字段的默认初始值。
 */
function getFieldDefaultValue(field: FormFieldItem): unknown {
  if (field.defaultValue !== undefined) {
    const cloned = cloneFormValue(field.defaultValue)
    if (isValueCompatibleWithField(field, cloned)) {
      return cloned
    }
  }
  if (field.widget === 'NUMBER') {
    return undefined
  }
  if (field.widget === 'SWITCH') {
    return false
  }
  if (field.widget === 'CHECKBOX' || field.widget === 'DATERANGE' || field.multiple) {
    return []
  }
  return ''
}

/**
 * 根据 Schema 和已有值初始化表单数据对象。
 */
export function buildInitialFormData(
  schema: FormSchemaV2,
  existing?: Record<string, any>
): Record<string, any> {
  const data: Record<string, any> = existing ? cloneFormValue(existing) : {}
  const fields = flattenFormFields(schema)
  for (const f of fields) {
    if (data[f.field] !== undefined) {
      continue
    }
    data[f.field] = getFieldDefaultValue(f)
  }
  return data
}

export interface SchemaMigrationResult {
  formData: Record<string, unknown>
  /** 因新版静态选项删除或变更而被清空/剔除失效项的字段标题列表 */
  invalidOptionFields: string[]
}

/**
 * 流程版本刷新/表单迁移专用初始化（带迁移报告）：
 * 仅保留新版 Schema 中存在、当前节点可写且类型与静态选项兼容的字段；
 * 多选静态选项部分失效时保留仍有效的选项并记录字段标题以便提示用户重新核对。
 */
export function migrateFormDataForSchemaWithReport(
  schema: FormSchemaV2,
  existing?: Record<string, unknown>,
  permissions?: Record<string, FieldPermission>,
  defaultPerm: FieldPermission = 'EDIT'
): SchemaMigrationResult {
  const fields = flattenFormFields(schema)
  if (fields.length === 0) {
    return { formData: {}, invalidOptionFields: [] }
  }
  const result: Record<string, unknown> = {}
  const invalidOptionFields: string[] = []
  for (const f of fields) {
    const perm = getEffectivePermission(f.field, permissions, defaultPerm, false)
    const writable = perm === 'EDIT' || perm === 'REQUIRED'
    const hasExisting =
      writable &&
      existing &&
      Object.prototype.hasOwnProperty.call(existing, f.field) &&
      existing[f.field] !== undefined

    if (!hasExisting) {
      result[f.field] = getFieldDefaultValue(f)
      continue
    }

    const oldVal = existing[f.field]
    const allowedOptions = getStaticOptionValues(f)
    if (allowedOptions && (f.widget === 'CHECKBOX' || f.multiple) && Array.isArray(oldVal)) {
      const filtered = oldVal.filter((item) => item !== null && item !== undefined && allowedOptions.has(String(item)))
      if (filtered.length < oldVal.length) {
        invalidOptionFields.push(f.label || f.field)
      }
      result[f.field] = cloneFormValue(filtered)
      continue
    }

    if (isValueCompatibleWithField(f, oldVal)) {
      result[f.field] = cloneFormValue(oldVal)
    } else {
      if (allowedOptions && oldVal !== null && oldVal !== '') {
        invalidOptionFields.push(f.label || f.field)
      }
      result[f.field] = getFieldDefaultValue(f)
    }
  }
  return { formData: result, invalidOptionFields }
}

/**
 * 流程版本刷新/表单迁移专用初始化：仅保留新版 Schema 中存在、当前节点可写且类型与静态选项兼容的字段，
 * 丢弃已删除、不可写、类型不兼容或静态选项已失效的旧字段；若新版为空表单则返回空对象。
 */
export function migrateFormDataForSchema(
  schema: FormSchemaV2,
  existing?: Record<string, unknown>,
  permissions?: Record<string, FieldPermission>,
  defaultPerm: FieldPermission = 'EDIT'
): Record<string, unknown> {
  return migrateFormDataForSchemaWithReport(schema, existing, permissions, defaultPerm).formData
}

/**
 * 语义对比两个表单字段值是否相等（区分主动清空，兼容高精度数字不同表示法、数组与嵌套对象）。
 */
export function isFormFieldValueEqual(a: unknown, b: unknown, widget?: FormFieldWidget): boolean {
  if (Object.is(a, b)) {
    return true
  }
  if ((a === undefined || a === null || a === '') && (b === undefined || b === null || b === '')) {
    return true
  }
  if (widget === 'NUMBER' && (typeof a === 'number' || typeof a === 'string') && (typeof b === 'number' || typeof b === 'string')) {
    const cmp = compareDecimalValues(a, b)
    if (cmp !== null) {
      return cmp === 0
    }
  }
  if (Array.isArray(a) && Array.isArray(b)) {
    if (a.length !== b.length) return false
    return a.every((item, idx) => isFormFieldValueEqual(item, b[idx]))
  }
  if (a !== null && b !== null && typeof a === 'object' && typeof b === 'object') {
    const keysA = Object.keys(a as Record<string, unknown>)
    const keysB = Object.keys(b as Record<string, unknown>)
    if (keysA.length !== keysB.length) return false
    return keysA.every((k) =>
      isFormFieldValueEqual((a as Record<string, unknown>)[k], (b as Record<string, unknown>)[k])
    )
  }
  return false
}

/**
 * 计算审批节点实际发生改动的表单增量（仅包含可写且值相对控件初始快照变化的字段）及对应服务端基线原值。
 * 未编辑的字段不回传，防止会签并发覆盖他人修改或回传被舍入的高精度数字；
 * baseFormData 严格取自服务端原始快照（缺失字段显式传 null），避免控件默认补值引发并发冲突误报。
 */
export function computeApprovalFormDiff(
  schema: FormSchemaV2,
  permissions: Record<string, FieldPermission> | undefined,
  initialUiData: Record<string, unknown>,
  currentData: Record<string, unknown>,
  defaultPerm: FieldPermission = 'READONLY',
  rawServerData?: Record<string, unknown>,
  touchedFields?: ReadonlySet<string>
): { formData?: Record<string, unknown>; baseFormData?: Record<string, unknown> } {
  const fields = flattenFormFields(schema)
  const formData: Record<string, unknown> = {}
  const baseFormData: Record<string, unknown> = {}
  let changed = false

  for (const f of fields) {
    const perm = getEffectivePermission(f.field, permissions, defaultPerm, false)
    if (perm !== 'EDIT' && perm !== 'REQUIRED') {
      continue
    }
    const initialVal = initialUiData[f.field]
    const currentVal = currentData[f.field]
    const uiChanged = !isFormFieldValueEqual(initialVal, currentVal, f.widget)
    const isRequiredAtNode = perm === 'REQUIRED' || Boolean(f.rules?.required)
    const serverMissing =
      Boolean(rawServerData) &&
      (!Object.prototype.hasOwnProperty.call(rawServerData, f.field) ||
        rawServerData?.[f.field] === undefined ||
        rawServerData?.[f.field] === null ||
        rawServerData?.[f.field] === '')
    const currentNonEmpty =
      currentVal !== undefined &&
      currentVal !== null &&
      currentVal !== '' &&
      (!Array.isArray(currentVal) || currentVal.length > 0)
    const explicitlyTouchedMissing = Boolean(touchedFields?.has(f.field)) && serverMissing && currentNonEmpty

    if (uiChanged || (isRequiredAtNode && serverMissing && currentNonEmpty) || explicitlyTouchedMissing) {
      changed = true
      // 保留主动清空语义（例如将数字清空为 null 或文本清空为 ''）
      formData[f.field] = currentVal === undefined ? null : cloneFormValue(currentVal)
      if (rawServerData) {
        const hasServerVal =
          Object.prototype.hasOwnProperty.call(rawServerData, f.field) && rawServerData[f.field] !== undefined
        baseFormData[f.field] = hasServerVal ? cloneFormValue(rawServerData[f.field]) : null
      } else {
        baseFormData[f.field] = initialVal === undefined ? null : cloneFormValue(initialVal)
      }
    }
  }

  return changed ? { formData, baseFormData } : {}
}

/**
 * 计算某个字段在当前节点的有效权限。
 */
export function getEffectivePermission(
  field: string,
  permissions?: Record<string, FieldPermission>,
  defaultPerm: FieldPermission = 'EDIT',
  readonlyAll = false
): FieldPermission {
  const raw = permissions?.[field] || defaultPerm
  if (raw === 'HIDDEN') {
    return 'HIDDEN'
  }
  if (readonlyAll) {
    return 'READONLY'
  }
  return raw
}

/** start 命名空间被系统元数据占用的保留字段标识（不区分大小写） */
export const RESERVED_FORM_FIELD_KEYS = new Set(['starterid', 'startername', 'title'])

/** 合法表单字段标识正则：禁止点号等路径分隔符与空白，避免破坏表达式路径解析 */
const VALID_FORM_FIELD_KEY_RE = /^[a-zA-Z_][a-zA-Z0-9_-]*$/

/**
 * 校验表单字段标识是否合法（拒绝空标识、首尾空格、系统保留变量名、含点号/非法字符及全表单重名）。
 * 合法返回 null，否则返回中文校验错误原因。
 */
export function validateFormFieldKey(
  rawField?: string | null,
  existingFields?: Iterable<string>
): string | null {
  const raw = rawField ?? ''
  if (!raw.trim()) {
    return '字段标识不能为空'
  }
  if (raw !== raw.trim()) {
    return '字段标识不能包含首尾空格'
  }
  if (RESERVED_FORM_FIELD_KEYS.has(raw.toLowerCase())) {
    return `字段标识「${raw}」为系统保留变量名（starterId / starterName / title），请更换其他标识`
  }
  if (!VALID_FORM_FIELD_KEY_RE.test(raw)) {
    return `字段标识「${raw}」格式不合法，仅支持字母、数字、下划线或短横线，且不能包含空白或点号`
  }
  if (existingFields) {
    for (const existing of existingFields) {
      if (existing === raw) {
        return `字段标识「${raw}」在当前表单中已存在，请更换唯一标识`
      }
    }
  }
  return null
}

/**
 * 为复制出的表单字段生成全表单内唯一的字段标识，并将结果登记到 usedFields 集合中。
 */
export function generateUniqueFieldKey(baseField: string, usedFields: Set<string>): string {
  const trimmed = (baseField || '').trim()
  const base = trimmed || 'field'
  let candidate = `${base}_copy`
  let suffix = 2
  while (usedFields.has(candidate)) {
    candidate = `${base}_copy_${suffix}`
    suffix += 1
  }
  usedFields.add(candidate)
  return candidate
}

/** 静态选项控件类型集合 */
const STATIC_OPTION_WIDGETS = new Set<FormWidgetType>(['SELECT', 'RADIO', 'CHECKBOX'])

/**
 * 统一选项值大小写无关归一化口径（去除首尾空白并按 Unicode 小写归一化），
 * 与后端 WorkflowTextNormalizer.normalizeCaseInsensitive 保持完全一致。
 */
export function normalizeCaseInsensitiveOptionValue(raw?: string | null): string {
  return (raw ?? '').trim().toLowerCase()
}

/**
 * 为静态选项控件生成不与已有选项（按忽略大小写与去空白后的等价类）冲突的新选项值。
 */
export function generateUniqueOptionValue(
  options?: Array<{ label?: string; value?: string }>
): { value: string; index: number } {
  const used = new Set(
    (options || [])
      .map((opt) => normalizeCaseInsensitiveOptionValue(opt?.value))
      .filter((v) => v.length > 0)
  )
  let index = (options?.length ?? 0) + 1
  while (used.has(`opt${index}`)) {
    index += 1
  }
  return { value: `opt${index}`, index }
}

/**
 * 校验静态选项控件（SELECT / RADIO / CHECKBOX）的原始选项列表：
 * 拒绝空列表、空选项值、含首尾空格的选项值，以及重复或仅大小写不同的选项值（与条件路由比较口径保持一致）。
 */
export function validateStaticOptionValues(
  options?: Array<{ label?: string; value?: string }>,
  fieldLabel?: string
): string | null {
  const prefix = fieldLabel ? `表单字段「${fieldLabel}」` : ''
  if (!Array.isArray(options) || options.length === 0) {
    return `${prefix}至少需要配置一个有效选项`
  }
  const seenNormalized = new Set<string>()
  for (const opt of options) {
    const rawVal = opt?.value ?? ''
    if (!rawVal.trim()) {
      return `${prefix}存在未配置选项值的选项，请补充后再发布`
    }
    if (rawVal !== rawVal.trim()) {
      return `${prefix}的选项值「${rawVal}」不能包含首尾空格`
    }
    const normalized = normalizeCaseInsensitiveOptionValue(rawVal)
    if (seenNormalized.has(normalized)) {
      return `${prefix}存在重复或仅大小写不同的选项值「${rawVal}」，请确保选项值唯一`
    }
    seenNormalized.add(normalized)
  }
  return null
}

/**
 * 按目标列宽数组调整栅格列配置：缩减列数时将被移除列中的子控件按原顺序依次迁入最后一列，
 * 完整保留控件 ID、字段标识、校验规则以及嵌套分组/栅格结构，避免切列丢字段。
 */
export function resizeGridColumns(existingCols: FormGridCol[], spans: number[]): FormGridCol[] {
  const safeCols = Array.isArray(existingCols) ? existingCols : []
  const nextCols: FormGridCol[] = spans.map((span, idx) => ({
    id: safeCols[idx]?.id || nextFormUid('col'),
    span,
    children: safeCols[idx]?.children ? [...safeCols[idx].children] : []
  }))
  if (safeCols.length > spans.length && nextCols.length > 0) {
    const lastCol = nextCols[nextCols.length - 1]
    for (let i = spans.length; i < safeCols.length; i += 1) {
      const overflowChildren = safeCols[i]?.children || []
      if (overflowChildren.length > 0) {
        lastCol.children.push(...overflowChildren)
      }
    }
  }
  return nextCols
}

/**
 * 移除栅格中的指定列（至少保留 1 列）：将被移除列内的子控件按原顺序迁入相邻留存列。
 */
export function removeGridColumn(existingCols: FormGridCol[], index: number): FormGridCol[] {
  const safeCols = Array.isArray(existingCols) ? existingCols : []
  if (safeCols.length <= 1 || index < 0 || index >= safeCols.length) {
    return safeCols
  }
  const nextCols = safeCols.map((col) => ({
    ...col,
    children: [...(col.children || [])]
  }))
  const [removed] = nextCols.splice(index, 1)
  const overflowChildren = removed?.children || []
  if (overflowChildren.length > 0 && nextCols.length > 0) {
    const targetIdx = Math.min(index, nextCols.length - 1)
    nextCols[targetIdx].children.push(...overflowChildren)
  }
  return nextCols
}

/** 条件分支节点支持的标准运算符及历史符号别名集合（与后端 ConditionOperator 保持一致） */
export const SUPPORTED_CONDITION_OPERATORS = new Set([
  'EQ',
  'NE',
  'GT',
  'GTE',
  'LT',
  'LTE',
  'CONTAINS',
  'EMPTY',
  'NOT_EMPTY',
  '==',
  '!=',
  '>',
  '>=',
  '<',
  '<='
])

/**
 * 判断条件分支运算符是否为受支持的运算符或历史别名（未填写/空白默认视为 EQ）。
 */
export function isSupportedConditionOperator(rawOperator?: string | null): boolean {
  const trimmed = (rawOperator ?? '').trim()
  if (!trimmed) return true
  return SUPPORTED_CONDITION_OPERATORS.has(trimmed.toUpperCase())
}

/** 条件分支对表单字段的引用描述 */
export interface ConditionFieldReference {
  nodeId: string
  nodeName: string
  branchId: string
  branchLabel: string
  expression: string
  fieldKey: string
  firstSegment: string
  namespace: 'start' | 'form'
}

/** start 命名空间由引擎写入的系统元数据键名（条件表达式引用时放行） */
const SYSTEM_START_VARIABLE_KEYS = new Set(['starterId', 'starterName', 'title'])

/** 与运行时按点逐段查找的语义对齐，仅允许整条路径及模板括号内侧留白。 */
export function hasInvalidFormPath(expression: string): boolean {
  let path = expression.trim()
  if (path.startsWith('{{') && path.endsWith('}}')) path = path.slice(2, -2).trim()
  const segments = path.split('.')
  if (!['start', 'form'].includes(segments[0]!.trim())) return false
  return segments.some((segment) => !segment || segment !== segment.trim())
}

/**
 * 从条件表达式中解析明确指向表单命名空间（start.* / form.*）的字段引用；
 * 保留系统元数据字段、动态节点输出路径（如 ai_1.riskLevel）及非命名空间根变量。
 */
export function extractConditionReferencedFormField(
  rawExpression?: string | null
): { namespace: 'start' | 'form'; fieldKey: string; firstSegment: string } | null {
  let cleanPath = (rawExpression ?? '').trim()
  if (!cleanPath) return null
  if (cleanPath.startsWith('{{') && cleanPath.endsWith('}}')) {
    cleanPath = cleanPath.slice(2, -2).trim()
  }
  const dotIdx = cleanPath.indexOf('.')
  if (dotIdx <= 0) return null
  const namespace = cleanPath.slice(0, dotIdx)
  if (namespace !== 'start' && namespace !== 'form') {
    return null
  }
  const remainder = cleanPath.slice(dotIdx + 1).trim()
  if (!remainder) {
    return { namespace, fieldKey: cleanPath, firstSegment: cleanPath }
  }
  const nextDot = remainder.indexOf('.')
  const firstSegment = nextDot >= 0 ? remainder.slice(0, nextDot) : remainder
  if (namespace === 'start' && SYSTEM_START_VARIABLE_KEYS.has(firstSegment)) {
    return null
  }
  return { namespace, fieldKey: remainder, firstSegment }
}

export interface ConditionNodeLike {
  id: string
  data?: {
    nodeType?: string
    label?: string
    config?: Record<string, any>
  }
}

/**
 * 收集流程画布中所有条件节点非默认分支对表单字段的明确引用清单。
 */
export function collectConditionFieldReferences(nodes: ConditionNodeLike[]): ConditionFieldReference[] {
  const refs: ConditionFieldReference[] = []
  for (const node of nodes || []) {
    if (node?.data?.nodeType !== 'CONDITION') continue
    const branches = Array.isArray(node.data?.config?.branches) ? node.data.config.branches : []
    const nodeName = (node.data.label || '').trim() || node.id
    for (const branch of branches) {
      if (!branch || branch.isDefault) continue
      const expr = typeof branch.expression === 'string' ? branch.expression.trim() : ''
      if (!expr) continue
      const parsed = extractConditionReferencedFormField(expr)
      if (!parsed) continue
      const branchId = typeof branch.id === 'string' ? branch.id.trim() : ''
      const branchLabel =
        typeof branch.label === 'string' && branch.label.trim() ? branch.label.trim() : branchId
      refs.push({
        nodeId: node.id,
        nodeName,
        branchId,
        branchLabel,
        expression: expr,
        fieldKey: parsed.fieldKey,
        firstSegment: parsed.firstSegment,
        namespace: parsed.namespace
      })
    }
  }
  return refs
}

/**
 * 按指定字段标识集合筛选受影响的条件分支引用列表。
 */
export function findConditionReferencesForFields(
  references: ConditionFieldReference[],
  fieldKeys: Iterable<string>
): ConditionFieldReference[] {
  const targetKeys = new Set(Array.from(fieldKeys).filter((k) => Boolean(k)))
  if (targetKeys.size === 0 || !references || references.length === 0) {
    return []
  }
  return references.filter(
    (ref) => targetKeys.has(ref.fieldKey) || targetKeys.has(ref.firstSegment)
  )
}

/**
 * 发布前联查条件分支引用的表单字段是否在当前表单 Schema 中存在；
 * 全部合法返回 null，否则返回首个失效引用。
 */
export function validateConditionFormFieldReferences(
  nodes: ConditionNodeLike[],
  schema: FormSchemaV2
): ConditionFieldReference | null {
  const definedKeys = new Set(
    flattenFormFields(schema)
      .map((f) => f.field)
      .filter((k): k is string => Boolean(k))
  )
  const references = collectConditionFieldReferences(nodes)
  for (const ref of references) {
    if (!definedKeys.has(ref.fieldKey) && !definedKeys.has(ref.firstSegment)) {
      return ref
    }
  }
  return null
}

/** 两端都超出精度且落在相邻两个可输入值之间时，闭区间内没有可用值。 */
function hasPrecisionConflict(min: number, max: number, precision: unknown): boolean {
  if (precision == null || String(precision).trim() === '') return false
  const scale = Number(precision)
  if (!Number.isInteger(scale) || scale < 0) return false
  const lower = normalizeExactDecimal(String(min))
  const upper = normalizeExactDecimal(String(max))
  if (lower === null || upper === null) return false
  const [lo, loFrac = ''] = lower.split('.')
  const [hi, hiFrac = ''] = upper.split('.')
  // 规范化已移除小数尾零。任一端点可直接输入，或跨过一个精度刻度，都存在合法值。
  return loFrac.length > scale && hiFrac.length > scale &&
    lo === hi && loFrac.slice(0, scale) === hiFrac.slice(0, scale)
}

/**
 * 发布前校验整张表单所有字段的原始标识合法性、全局唯一性及静态选项值合法性。
 * 全部合法返回 null，否则返回首个错误字段及错误提示。
 */
export function validateFormSchemaFields(
  schema: FormSchemaV2
): { field: FormFieldItem; message: string } | null {
  const fields = flattenFormFields(schema)
  const seen = new Set<string>()
  for (const item of fields) {
    const err = validateFormFieldKey(item.field, seen)
    if (err) {
      return { field: item, message: err }
    }
    seen.add(item.field)
    const rules = item.rules
    const text = item.widget === 'INPUT' || item.widget === 'TEXTAREA'
    if (rules && (text || item.widget === 'NUMBER')) {
      const field = item.label || item.field
      const min = text ? rules.minLength : rules.min
      const max = text ? rules.maxLength : rules.max
      if (min != null && max != null && compareDecimalValues(min, max) === 1) {
        // 表单字段的下限不能超过上限
        return { field: item, message: i18n.global.t('workflow.definitions.invalidRange', { field }) }
      }
      if (!text && min != null && max != null && hasPrecisionConflict(min, max, item.props?.precision)) {
        // 表单字段的取值范围内没有符合小数精度的数值
        return { field: item, message: i18n.global.t('workflow.definitions.rangePrecisionConflict', { field }) }
      }
      if (text && rules.pattern?.trim()) {
        try {
          compileFieldPattern(rules.pattern)
        } catch (error) {
          logWarn('WorkflowForm', '发布前检查字段正则表达式失败', error)
          // 表单字段的正则表达式语法错误
          return { field: item, message: i18n.global.t('workflow.definitions.invalidPattern', { field }) }
        }
      }
    }
    if (STATIC_OPTION_WIDGETS.has(item.widget)) {
      const optErr = validateStaticOptionValues(item.options, item.label || item.field)
      if (optErr) {
        return { field: item, message: optErr }
      }
    }
  }
  return null
}

/** 对整个输入值匹配，包括带有多个候选分支的表达式，与服务端 matches 保持一致。 */
function compileFieldPattern(pattern: string): RegExp {
  return new RegExp(`^(?:${pattern.trim()})$`)
}

/**
 * 将 Schema 校验配置 + 节点字段权限编译为 Element Plus FormRules。
 * HIDDEN / READONLY 字段自动跳过校验，REQUIRED 权限动态强制叠加必填规则；
 * preservedRawValues 用于在审批场景保留未编辑的存量高精度原值，避免小数精度规则阻断审批。
 */
export function compileFormRules(
  schema: FormSchemaV2,
  permissions?: Record<string, FieldPermission>,
  defaultPerm: FieldPermission = 'EDIT',
  readonlyAll = false,
  preservedRawValues?: Record<string, unknown>
): FormRules {
  const rulesMap: FormRules = {}
  const fields = flattenFormFields(schema)

  for (const f of fields) {
    const perm = getEffectivePermission(f.field, permissions, defaultPerm, readonlyAll)
    if (perm === 'HIDDEN' || perm === 'READONLY') {
      continue
    }
    const itemRules: FormItemRule[] = []
    const cfg = f.rules || {}
    const isRequired = perm === 'REQUIRED' || Boolean(cfg.required)
    const trigger =
      f.widget === 'SELECT' ||
      f.widget === 'RADIO' ||
      f.widget === 'CHECKBOX' ||
      f.widget === 'DATE' ||
      f.widget === 'DATERANGE' ||
      f.widget === 'DICT_SELECT' ||
      f.widget === 'USER_SELECT'
        ? 'change'
        : 'blur'

    if (isRequired) {
      itemRules.push({
        required: true,
        message: cfg.requiredMessage?.trim() || `请填写「${f.label}」`,
        trigger
      })
    }

    if (f.widget === 'NUMBER') {
      itemRules.push({
        validator: (_rule, value, callback) => {
          if (value === undefined || value === null || String(value).trim() === '') return callback()
          const trimmed = String(value).trim()
          const normalized = normalizeExactDecimal(trimmed)
          if (normalized === null || !Number.isFinite(Number(trimmed))) {
            return callback(new Error(`「${f.label}」必须为有效数字`))
          }
          const rawPrecision = f.props?.precision
          if (rawPrecision !== undefined && rawPrecision !== null && String(rawPrecision).trim() !== '') {
            const maxScale = Number(rawPrecision)
            if (Number.isInteger(maxScale) && maxScale >= 0) {
              const preservedVal =
                preservedRawValues && Object.prototype.hasOwnProperty.call(preservedRawValues, f.field)
                  ? preservedRawValues[f.field]
                  : undefined
              const isUneditedPreserved =
                preservedVal !== undefined && isFormFieldValueEqual(value, preservedVal, 'NUMBER')
              if (!isUneditedPreserved) {
                const fracLen = normalized.includes('.') ? normalized.split('.')[1].length : 0
                if (fracLen > maxScale) {
                  if (maxScale === 0) {
                    return callback(new Error(`「${f.label}」必须为整数`))
                  }
                  return callback(new Error(`「${f.label}」最多允许 ${maxScale} 位小数`))
                }
              }
            }
          }
          callback()
        },
        trigger: 'blur'
      })
      if (cfg.min !== undefined && cfg.min !== null && String(cfg.min) !== '') {
        const minRaw = String(cfg.min).trim()
        itemRules.push({
          validator: (_rule, value, callback) => {
            if (value === undefined || value === null || String(value).trim() === '') return callback()
            const cmp = compareDecimalValues(String(value).trim(), minRaw)
            if (cmp !== null && cmp < 0) {
              return callback(new Error(`「${f.label}」不能小于 ${minRaw}`))
            }
            callback()
          },
          trigger: 'blur'
        })
      }
      if (cfg.max !== undefined && cfg.max !== null && String(cfg.max) !== '') {
        const maxRaw = String(cfg.max).trim()
        itemRules.push({
          validator: (_rule, value, callback) => {
            if (value === undefined || value === null || String(value).trim() === '') return callback()
            const cmp = compareDecimalValues(String(value).trim(), maxRaw)
            if (cmp !== null && cmp > 0) {
              return callback(new Error(`「${f.label}」不能大于 ${maxRaw}`))
            }
            callback()
          },
          trigger: 'blur'
        })
      }
    } else if (f.widget === 'SELECT' || f.widget === 'RADIO' || f.widget === 'CHECKBOX') {
      const allowed = getStaticOptionValues(f)
      if (allowed) {
        itemRules.push({
          validator: (_rule, value, callback) => {
            if (value === undefined || value === null || value === '') return callback()
            if (Array.isArray(value)) {
              if (value.length === 0) return callback()
              const allValid = value.every((item) => item !== null && item !== undefined && allowed.has(String(item)))
              if (!allValid) {
                return callback(new Error(`「${f.label}」包含无效选项，请重新选择`))
              }
              return callback()
            }
            if (!allowed.has(String(value))) {
              return callback(new Error(`「${f.label}」包含无效选项，请重新选择`))
            }
            callback()
          },
          trigger: 'change'
        })
      }
    } else if (f.widget === 'INPUT' || f.widget === 'TEXTAREA') {
      if (cfg.minLength && cfg.minLength > 0) {
        itemRules.push({
          min: cfg.minLength,
          message: `「${f.label}」长度不能少于 ${cfg.minLength} 个字符`,
          trigger: 'blur'
        })
      }
      if (cfg.maxLength && cfg.maxLength > 0) {
        itemRules.push({
          max: cfg.maxLength,
          message: `「${f.label}」长度不能超过 ${cfg.maxLength} 个字符`,
          trigger: 'blur'
        })
      }
      if (cfg.pattern && cfg.pattern.trim()) {
        const rawPattern = cfg.pattern.trim()
        itemRules.push({
          validator: (_rule, value, callback) => {
            if (value === undefined || value === null || String(value).trim() === '') {
              return callback()
            }
            try {
              const regex = compileFieldPattern(rawPattern)
              if (!regex.test(String(value).trim())) {
                return callback(new Error(cfg.patternMessage?.trim() || `「${f.label}」格式不正确`))
              }
            } catch (err: unknown) {
              logWarn('WorkflowForm', `表单字段「${f.label}」正则配置无效: ${rawPattern}`, err)
            }
            callback()
          },
          trigger: 'blur'
        })
      }
    }

    if (itemRules.length > 0) {
      rulesMap[f.field] = itemRules
    }
  }
  return rulesMap
}
