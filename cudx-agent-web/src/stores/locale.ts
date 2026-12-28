import { computed } from 'vue'
import { defineStore } from 'pinia'
import { useStorage } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import {
  DEFAULT_LOCALE,
  LOCALE_STORAGE_KEY,
  SUPPORTED_LOCALES,
  ensureLocaleLoaded,
  getLocaleMeta,
  i18n,
  normalizeLocaleCode,
  type AppLocaleCode
} from '@/locales'
import { useAuthStore } from '@/stores/auth'
import { useDictStore } from '@/stores/dict'
import { registerDynamicRoutes } from '@/router'
import { logWarn } from '@/utils/errorLog'

/**
 * 平台全局语言状态管理仓库。
 * <p>
 * 切换语言时同步更新：vue-i18n、Element Plus ConfigProvider、HTML lang 属性、
 * 并自动刷新动态菜单树与已缓存的数据字典。
 */
export const useLocaleStore = defineStore('locale', () => {
  const storedLocale = useStorage<string>(LOCALE_STORAGE_KEY, String(i18n.global.locale.value || DEFAULT_LOCALE))

  const locale = computed<AppLocaleCode>(() => normalizeLocaleCode(storedLocale.value))
  const localeMeta = computed(() => getLocaleMeta(locale.value))
  const elementLocale = computed(() => localeMeta.value.elementLocale)
  const supportedLocales = SUPPORTED_LOCALES

  function syncDomLang(code: AppLocaleCode) {
    if (typeof document !== 'undefined') {
      document.documentElement.lang = code
    }
  }

  // 初始化同步一次 DOM lang 与 i18n 实例（非默认语种按需加载后生效）
  void ensureLocaleLoaded(locale.value).then((loaded) => {
    i18n.global.locale.value = loaded
    syncDomLang(loaded)
  })

  async function setLocale(nextCode: AppLocaleCode, options?: { silent?: boolean }) {
    const normalized = normalizeLocaleCode(nextCode)
    if (normalized === locale.value) {
      return
    }
    await ensureLocaleLoaded(normalized)
    storedLocale.value = normalized
    i18n.global.locale.value = normalized
    syncDomLang(normalized)

    // 刷新已缓存的数据字典与动态菜单（后端将按新 Accept-Language 返回对应译文）
    const dictStore = useDictStore()
    const cachedDictCodes = Object.keys(dictStore.dictMap)
    dictStore.invalidate()
    const refreshTasks: Promise<unknown>[] = []
    if (cachedDictCodes.length > 0) {
      refreshTasks.push(
        dictStore.ensureDicts(cachedDictCodes, true).catch((err: unknown) => {
          logWarn('LocaleStore', '切换语言后刷新数据字典缓存失败', err)
        })
      )
    }

    const authStore = useAuthStore()
    if (authStore.hasToken() && authStore.currentUser) {
      refreshTasks.push(
        authStore
          .fetchCurrentUser()
          .then((profile) => {
            if (profile?.menus) {
              registerDynamicRoutes(profile.menus)
            }
          })
          .catch((err: unknown) => {
            logWarn('LocaleStore', '切换语言后刷新用户菜单失败', err)
          })
      )
    }

    await Promise.all(refreshTasks)

    if (!options?.silent) {
      const meta = getLocaleMeta(normalized)
      // 界面语言已切换为 {lang}
      ElMessage.success(i18n.global.t('common.switchLanguageSuccess', { lang: meta.label }))
    }
  }

  return {
    locale,
    localeMeta,
    elementLocale,
    supportedLocales,
    setLocale
  }
})
