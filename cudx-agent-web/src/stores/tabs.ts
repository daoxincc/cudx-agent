import { computed, nextTick, ref } from 'vue'
import { defineStore } from 'pinia'
import type { RouteLocationNormalizedLoaded } from 'vue-router'
import { logWarn } from '@/utils/errorLog'

export interface TabItem {
  /** 路由路径（唯一标识） */
  path: string
  /** 完整路径（含 query） */
  fullPath: string
  /** 页签展示标题 */
  title: string
  /** 菜单图标名 */
  icon?: string
  /** 对应 VIEW_COMPONENT_MAP 中的组件名（用于 <keep-alive :include>） */
  componentKey?: string
  /** 是否固定不可关闭 */
  affix?: boolean
}

const STORAGE_PREFIX = 'cudx_open_tabs:'
/** 不参与 <keep-alive> 缓存的特殊组件（如外链 iframe） */
const NON_CACHEABLE_COMPONENTS = new Set(['IframeView'])
/** 忽略不加入页签栏的路径 */
const IGNORED_PATHS = new Set(['/login', '/oauth2/callback', '/no-org'])

export const useTabsStore = defineStore('tabs', () => {
  const tabs = ref<TabItem[]>([])
  const refreshSeeds = ref<Record<string, number>>({})
  const refreshingPath = ref<string | null>(null)
  const scopeKey = ref<string>('')

  /** 当前需要被 <keep-alive> 缓存的组件名列表 */
  const cachedViews = computed<string[]>(() => {
    const names = new Set<string>()
    for (const tab of tabs.value) {
      if (!tab.componentKey) continue
      if (NON_CACHEABLE_COMPONENTS.has(tab.componentKey)) continue
      if (refreshingPath.value && tab.path === refreshingPath.value) continue
      names.add(tab.componentKey)
    }
    return Array.from(names)
  })

  function persist() {
    if (!scopeKey.value) return
    try {
      sessionStorage.setItem(`${STORAGE_PREFIX}${scopeKey.value}`, JSON.stringify(tabs.value))
    } catch (err: unknown) {
      logWarn('TabsStore', '写入页签缓存到 sessionStorage 失败，已降级仅内存保留', err)
    }
  }

  /**
   * 绑定当前用户+组织作用域，并从 sessionStorage 恢复仍具备权限的页签。
   */
  function syncScope(nextScopeKey: string, allowedPaths?: Set<string>) {
    if (!nextScopeKey) {
      reset()
      return
    }
    if (scopeKey.value === nextScopeKey) return
    scopeKey.value = nextScopeKey
    tabs.value = []
    refreshSeeds.value = {}
    refreshingPath.value = null

    try {
      const raw = sessionStorage.getItem(`${STORAGE_PREFIX}${nextScopeKey}`)
      if (!raw) return
      const parsed = JSON.parse(raw) as TabItem[]
      if (!Array.isArray(parsed)) return
      tabs.value = parsed.filter(
        (item) =>
          item &&
          typeof item.path === 'string' &&
          !IGNORED_PATHS.has(item.path) &&
          (!allowedPaths || allowedPaths.has(item.path))
      )
    } catch (err: unknown) {
      logWarn('TabsStore', '恢复页签缓存失败，已重置为空页签列表', err)
      tabs.value = []
    }
  }

  /**
   * 记录当前访问路由到页签栏（已存在则同步最新标题与 fullPath）。
   */
  function visitRoute(route: RouteLocationNormalizedLoaded) {
    if (!route.path || IGNORED_PATHS.has(route.path)) return
    if (route.meta?.public) return

    const title = typeof route.meta?.title === 'string' ? route.meta.title : route.path
    const icon = typeof route.meta?.icon === 'string' ? route.meta.icon : undefined
    const componentKey = typeof route.meta?.componentKey === 'string' ? route.meta.componentKey : undefined

    const existing = tabs.value.find((t) => t.path === route.path)
    if (existing) {
      existing.fullPath = route.fullPath
      existing.title = title
      existing.icon = icon
      existing.componentKey = componentKey
    } else {
      tabs.value.push({
        path: route.path,
        fullPath: route.fullPath,
        title,
        icon,
        componentKey
      })
    }
    persist()
  }

  /**
   * 关闭指定页签；若关闭的是当前激活页，返回建议跳转的相邻页签 fullPath。
   */
  function closeTab(targetPath: string, activePath: string): string | null {
    const idx = tabs.value.findIndex((t) => t.path === targetPath)
    if (idx === -1) return null
    if (tabs.value[idx].affix) return null

    tabs.value.splice(idx, 1)
    delete refreshSeeds.value[targetPath]
    persist()

    if (targetPath !== activePath) return null
    if (tabs.value.length === 0) return null
    const nextTab = tabs.value[idx] || tabs.value[idx - 1]
    return nextTab ? nextTab.fullPath : null
  }

  /** 关闭除目标页签与固定页签外的全部页签 */
  function closeOthers(targetPath: string) {
    tabs.value = tabs.value.filter((t) => t.path === targetPath || t.affix)
    persist()
  }

  /** 关闭目标页签左侧的所有非固定页签 */
  function closeLeft(targetPath: string) {
    const idx = tabs.value.findIndex((t) => t.path === targetPath)
    if (idx <= 0) return
    tabs.value = tabs.value.filter((t, i) => i >= idx || t.affix)
    persist()
  }

  /** 关闭目标页签右侧的所有非固定页签 */
  function closeRight(targetPath: string) {
    const idx = tabs.value.findIndex((t) => t.path === targetPath)
    if (idx === -1 || idx >= tabs.value.length - 1) return
    tabs.value = tabs.value.filter((t, i) => i <= idx || t.affix)
    persist()
  }

  /** 关闭所有非固定页签，返回剩余首个页签 fullPath（无则返回 null） */
  function closeAll(): string | null {
    tabs.value = tabs.value.filter((t) => t.affix)
    refreshSeeds.value = {}
    persist()
    return tabs.value[0]?.fullPath || null
  }

  /** 刷新指定页签：临时移出 keep-alive 缓存并递增 key 强制重建实例 */
  async function refreshTab(targetPath: string) {
    refreshingPath.value = targetPath
    refreshSeeds.value[targetPath] = (refreshSeeds.value[targetPath] || 0) + 1
    await nextTick()
    refreshingPath.value = null
  }

  function isRefreshing(path: string): boolean {
    return refreshingPath.value === path
  }

  function getRefreshSeed(path: string): number {
    return refreshSeeds.value[path] || 0
  }

  /** 退出登录或切换组织时彻底清空页签与缓存 */
  function reset() {
    if (scopeKey.value) {
      try {
        sessionStorage.removeItem(`${STORAGE_PREFIX}${scopeKey.value}`)
      } catch (err: unknown) {
        logWarn('TabsStore', '清理 sessionStorage 页签缓存失败', err)
      }
    }
    tabs.value = []
    refreshSeeds.value = {}
    refreshingPath.value = null
    scopeKey.value = ''
  }

  return {
    tabs,
    cachedViews,
    syncScope,
    visitRoute,
    closeTab,
    closeOthers,
    closeLeft,
    closeRight,
    closeAll,
    refreshTab,
    isRefreshing,
    getRefreshSeed,
    reset
  }
})
