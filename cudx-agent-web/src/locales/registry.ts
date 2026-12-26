import type { Language } from 'element-plus/es/locale'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import en from 'element-plus/es/locale/lang/en'
import type { AppMessageSchema } from './schema'

export type AppLocaleCode = 'zh-CN' | 'en-US' | (string & {})

export interface SupportedLocaleMeta {
  /** 标准 BCP-47 语言标识（同步用于 Accept-Language 与 i18n_labels JSONB 键） */
  code: AppLocaleCode
  /** 语种原生展示名称 */
  label: string
  /** 顶栏紧凑简称 */
  shortLabel: string
  /** 是否为默认主语种（数据库中 perm_name / item_label 的默认语言，同步打包防首屏闪烁） */
  isDefault?: boolean
  /** 对应的 Element Plus 国际化语言包 */
  elementLocale: Language
  /** 扩展语种按需懒加载器（默认主语种无需配置） */
  loadMessages?: () => Promise<{ default: AppMessageSchema }>
}

/**
 * 平台支持语种注册中心（单一数据源）。
 * <p>
 * 后续扩展新语种（如 zh-TW、ja-JP）时，只需：
 * 1. 新建 `src/locales/<code>/` 目录并导出 `satisfies AppMessageSchema`；
 * 2. 在本数组中追加一条配置（含 `loadMessages: () => import('./<code>')`）。
 * 顶栏切换器、菜单/字典多语言表单、首屏初始化与按需分包均会自动生效。
 */
export const SUPPORTED_LOCALES: SupportedLocaleMeta[] = [
  {
    code: 'zh-CN',
    label: '简体中文',
    shortLabel: '中文',
    isDefault: true,
    elementLocale: zhCn
  },
  {
    code: 'en-US',
    label: 'English',
    shortLabel: 'EN',
    isDefault: false,
    elementLocale: en,
    loadMessages: () => import('./en-US')
  }
]

/** 除默认主语种外的扩展译文语种列表（供菜单/字典多语言表单动态渲染） */
export const EXTRA_I18N_LOCALES: SupportedLocaleMeta[] = SUPPORTED_LOCALES.filter((l) => !l.isDefault)

export const DEFAULT_LOCALE: AppLocaleCode = 'zh-CN'
export const LOCALE_STORAGE_KEY = 'cudx_locale'

/**
 * 将任意浏览器或缓存中的语言标识规范化为平台已注册的语种代码。
 */
export function normalizeLocaleCode(raw?: string | null): AppLocaleCode {
  if (!raw) return DEFAULT_LOCALE
  const normalized = raw.trim().replace('_', '-')
  const exact = SUPPORTED_LOCALES.find((l) => l.code.toLowerCase() === normalized.toLowerCase())
  if (exact) return exact.code
  const prefix = normalized.split('-')[0].toLowerCase()
  const byPrefix = SUPPORTED_LOCALES.find(
    (l) => l.code.toLowerCase().startsWith(`${prefix}-`) || l.code.toLowerCase() === prefix
  )
  return byPrefix ? byPrefix.code : DEFAULT_LOCALE
}

export function getLocaleMeta(code: string): SupportedLocaleMeta {
  const normalized = normalizeLocaleCode(code)
  return SUPPORTED_LOCALES.find((l) => l.code === normalized) ?? SUPPORTED_LOCALES[0]
}
