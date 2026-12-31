import type { FormItemRule, FormRules } from 'element-plus'
import type { FieldPermission, WorkflowFormField } from '@/api/workflow'
import { logWarn } from './errorLog'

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
    baseField.props = { precision: 2, min: 0 }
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

/**
 * 将十进制数字字面量规范化为去除多余尾零与前导零的纯十进制字符串（仅用于无损性对比）。
 */
function normalizeDecimalLiteral(raw: string): string | null {
  const trimmed = raw.trim()
  if (!/^-?\d+(?:\.\d+)?$/.test(trimmed)) {
    return null
  }
  const negative = trimmed.startsWith('-')
  const body = negative ? trimmed.slice(1) : trimmed
  const [rawInt, rawFrac = ''] = body.split('.')
  const intPart = rawInt.replace(/^0+(?=\d)/, '')
  const fracPart = rawFrac.replace(/0+$/, '')
  if (intPart === '0' && fracPart === '') {
    return '0'
  }
  return `${negative ? '-' : ''}${intPart}${fracPart ? `.${fracPart}` : ''}`
}

/**
 * 判断 JSON 数字字面量转成 JavaScript Number 后是否会发生精度丢失。
 */
function wouldLoseJsNumberPrecision(rawLiteral: string): boolean {
  const num = Number(rawLiteral)
  if (!Number.isFinite(num)) {
    return true
  }
  const normalizedRaw = normalizeDecimalLiteral(rawLiteral)
  if (normalizedRaw !== null) {
    if (!normalizedRaw.includes('.') && !Number.isSafeInteger(num)) {
      return true
    }
    const normalizedJs = normalizeDecimalLiteral(String(num))
    return normalizedJs === null || normalizedRaw !== normalizedJs
  }
  return false
}

/**
 * 解析表单 JSON 对象字符串：对超出 JS Number 精确表示的高精度十进制数字自动保留为字符串，
 * 避免审批详情初始化时被原生 JSON.parse 静默舍入。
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
        out += `"${token}"`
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
 * 判断候选值是否与目标表单字段控件类型兼容。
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
      return trimmed === '' || (/^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?$/.test(trimmed) && Number.isFinite(Number(trimmed)))
    }
    return false
  }
  if (field.widget === 'SWITCH') {
    return typeof value === 'boolean'
  }
  if (field.widget === 'CHECKBOX' || field.widget === 'DATERANGE' || field.multiple) {
    return Array.isArray(value)
  }
  if (Array.isArray(value) || typeof value === 'object') {
    return false
  }
  return true
}

/**
 * 获取表单字段的默认初始值。
 */
function getFieldDefaultValue(field: FormFieldItem): unknown {
  if (field.defaultValue !== undefined) {
    return cloneFormValue(field.defaultValue)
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

/**
 * 流程版本刷新/表单迁移专用初始化：仅保留新版 Schema 中存在、当前节点可写且类型兼容的字段，
 * 丢弃已删除、不可写或类型不兼容的旧字段；若新版为空表单则返回空对象。
 */
export function migrateFormDataForSchema(
  schema: FormSchemaV2,
  existing?: Record<string, unknown>,
  permissions?: Record<string, FieldPermission>,
  defaultPerm: FieldPermission = 'EDIT'
): Record<string, unknown> {
  const fields = flattenFormFields(schema)
  if (fields.length === 0) {
    return {}
  }
  const result: Record<string, unknown> = {}
  for (const f of fields) {
    const perm = getEffectivePermission(f.field, permissions, defaultPerm, false)
    const writable = perm === 'EDIT' || perm === 'REQUIRED'
    if (
      writable &&
      existing &&
      Object.prototype.hasOwnProperty.call(existing, f.field) &&
      existing[f.field] !== undefined &&
      isValueCompatibleWithField(f, existing[f.field])
    ) {
      result[f.field] = cloneFormValue(existing[f.field])
    } else {
      result[f.field] = getFieldDefaultValue(f)
    }
  }
  return result
}

/**
 * 语义对比两个表单字段值是否相等（区分主动清空，兼容数组与嵌套对象）。
 */
export function isFormFieldValueEqual(a: unknown, b: unknown): boolean {
  if (Object.is(a, b)) {
    return true
  }
  if ((a === undefined || a === null || a === '') && (b === undefined || b === null || b === '')) {
    return true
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
 * 计算审批节点实际发生改动的表单增量（仅包含可写且值相对初始快照变化的字段）及对应基线原值。
 * 未编辑的字段不回传，防止会签并发覆盖他人修改或回传被舍入的高精度数字。
 */
export function computeApprovalFormDiff(
  schema: FormSchemaV2,
  permissions: Record<string, FieldPermission> | undefined,
  initialData: Record<string, unknown>,
  currentData: Record<string, unknown>,
  defaultPerm: FieldPermission = 'READONLY'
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
    const initialVal = initialData[f.field]
    const currentVal = currentData[f.field]
    if (!isFormFieldValueEqual(initialVal, currentVal)) {
      changed = true
      // 保留主动清空语义（例如将数字清空为 null 或文本清空为 ''）
      formData[f.field] = currentVal === undefined ? null : cloneFormValue(currentVal)
      baseFormData[f.field] = initialVal === undefined ? null : cloneFormValue(initialVal)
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

/**
 * 将 Schema 校验配置 + 节点字段权限编译为 Element Plus FormRules。
 * HIDDEN / READONLY 字段自动跳过校验，REQUIRED 权限动态强制叠加必填规则。
 */
export function compileFormRules(
  schema: FormSchemaV2,
  permissions?: Record<string, FieldPermission>,
  defaultPerm: FieldPermission = 'EDIT',
  readonlyAll = false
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
      if (cfg.min !== undefined && cfg.min !== null && String(cfg.min) !== '') {
        const minVal = Number(cfg.min)
        itemRules.push({
          validator: (_rule, value, callback) => {
            if (value === undefined || value === null || value === '') return callback()
            if (Number(value) < minVal) {
              return callback(new Error(`「${f.label}」不能小于 ${minVal}`))
            }
            callback()
          },
          trigger: 'blur'
        })
      }
      if (cfg.max !== undefined && cfg.max !== null && String(cfg.max) !== '') {
        const maxVal = Number(cfg.max)
        itemRules.push({
          validator: (_rule, value, callback) => {
            if (value === undefined || value === null || value === '') return callback()
            if (Number(value) > maxVal) {
              return callback(new Error(`「${f.label}」不能大于 ${maxVal}`))
            }
            callback()
          },
          trigger: 'blur'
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
              const regex = new RegExp(rawPattern)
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
