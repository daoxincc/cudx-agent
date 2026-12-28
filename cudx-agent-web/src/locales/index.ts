import { createI18n } from 'vue-i18n'
import zhCN from './zh-CN'
import {
  DEFAULT_LOCALE,
  LOCALE_STORAGE_KEY,
  getLocaleMeta,
  normalizeLocaleCode,
  type AppLocaleCode
} from './registry'
import type { AppMessageSchema } from './schema'
import { logWarn } from '@/utils/errorLog'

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

export type { AppMessageSchema } from './schema'

function detectInitialLocale(): AppLocaleCode {
  try {
    const saved = localStorage.getItem(LOCALE_STORAGE_KEY)
    if (saved) {
      return normalizeLocaleCode(saved)
    }
    if (typeof navigator !== 'undefined' && navigator.language) {
      return normalizeLocaleCode(navigator.language)
    }
  } catch (err: unknown) {
    logWarn('Locale', '读取初始语言偏好失败，已回退默认语种', err)
  }
  return DEFAULT_LOCALE
}

const initialLocale = detectInitialLocale()

/** 已加载到 vue-i18n 实例中的语种集合（默认主语种同步内置） */
const loadedLocales = new Set<AppLocaleCode>([DEFAULT_LOCALE])
const pendingLoaders = new Map<AppLocaleCode, Promise<AppLocaleCode>>()

const initialMessages: Record<string, AppMessageSchema> = {
  [DEFAULT_LOCALE]: zhCN
}

export const i18n = createI18n({
  legacy: false,
  locale: DEFAULT_LOCALE,
  fallbackLocale: DEFAULT_LOCALE,
  messages: initialMessages
})

/**
 * 按需加载并注册目标语种语言包（默认语种直接命中缓存；并发调用自动单飞去重）。
 */
export async function ensureLocaleLoaded(code: AppLocaleCode): Promise<AppLocaleCode> {
  const normalized = normalizeLocaleCode(code)
  if (loadedLocales.has(normalized)) {
    return normalized
  }
  const existingTask = pendingLoaders.get(normalized)
  if (existingTask) {
    return existingTask
  }

  const meta = getLocaleMeta(normalized)
  if (!meta.loadMessages) {
    loadedLocales.add(normalized)
    return normalized
  }

  const task = meta
    .loadMessages()
    .then((mod) => {
      i18n.global.setLocaleMessage(normalized, mod.default)
      loadedLocales.add(normalized)
      return normalized
    })
    .finally(() => {
      pendingLoaders.delete(normalized)
    })

  pendingLoaders.set(normalized, task)
  return task
}

/**
 * 应用启动前预加载当前检测到的首选语种，避免非默认语种首屏闪烁。
 */
export async function initAppLocale(): Promise<AppLocaleCode> {
  const target = await ensureLocaleLoaded(initialLocale)
  i18n.global.locale.value = target
  if (typeof document !== 'undefined') {
    document.documentElement.lang = target
  }
  return target
}

/**
 * 获取当前生效的标准化语言代码（供非组件工具如 http.ts / date.ts 直接读取）。
 */
export function getCurrentLocale(): AppLocaleCode {
  return normalizeLocaleCode(String(i18n.global.locale.value || DEFAULT_LOCALE))
}
