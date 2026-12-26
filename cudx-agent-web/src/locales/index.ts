import { createI18n } from 'vue-i18n'
import zhCN from './zh-CN'
import enUS from './en-US'
import {
  DEFAULT_LOCALE,
  LOCALE_STORAGE_KEY,
  normalizeLocaleCode,
  type AppLocaleCode
} from './registry'

export {
  DEFAULT_LOCALE,
  EXTRA_I18N_LOCALES,
  LOCALE_STORAGE_KEY,
  SUPPORTED_LOCALES,
  getLocaleMeta,
  normalizeLocaleCode,
  type AppLocaleCode,
  type SupportedLocaleMeta
} from './registry'

function detectInitialLocale(): AppLocaleCode {
  try {
    const saved = localStorage.getItem(LOCALE_STORAGE_KEY)
    if (saved) {
      return normalizeLocaleCode(saved)
    }
    if (typeof navigator !== 'undefined' && navigator.language) {
      return normalizeLocaleCode(navigator.language)
    }
  } catch {
    // 非浏览器或隐私模式回退默认语种
  }
  return DEFAULT_LOCALE
}

const initialLocale = detectInitialLocale()

export const i18n = createI18n({
  legacy: false,
  locale: initialLocale,
  fallbackLocale: DEFAULT_LOCALE,
  messages: {
    'zh-CN': zhCN,
    'en-US': enUS
  }
})

/**
 * 获取当前生效的标准化语言代码（供非组件工具如 http.ts / date.ts 直接读取）。
 */
export function getCurrentLocale(): AppLocaleCode {
  return normalizeLocaleCode(String(i18n.global.locale.value || DEFAULT_LOCALE))
}
