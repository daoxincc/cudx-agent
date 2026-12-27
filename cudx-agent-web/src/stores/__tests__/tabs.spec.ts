import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import type { RouteLocationNormalizedLoaded } from 'vue-router'
import { useTabsStore } from '../tabs'

function mockRoute(path: string, title: string, componentKey?: string, extraMeta: Record<string, unknown> = {}) {
  return {
    path,
    fullPath: path,
    meta: { title, componentKey, ...extraMeta }
  } as unknown as RouteLocationNormalizedLoaded
}

describe('useTabsStore', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    sessionStorage.clear()
  })

  it('adds visited menu routes and tracks cacheable component keys', () => {
    const store = useTabsStore()
    store.syncScope('u1:org1')
    store.visitRoute(mockRoute('/system/users', '用户管理', 'SystemUsersView'))
    store.visitRoute(mockRoute('/system/dicts', '字典管理', 'SystemDictsView'))
    store.visitRoute(mockRoute('/ext/docs', '外部文档', 'IframeView'))

    expect(store.tabs).toHaveLength(3)
    expect(store.cachedViews).toEqual(['SystemUsersView', 'SystemDictsView'])
  })

  it('ignores public and auth routes', () => {
    const store = useTabsStore()
    store.visitRoute(mockRoute('/login', '登录', 'Login', { public: true }))
    store.visitRoute(mockRoute('/no-org', '无组织', 'NoOrg'))
    expect(store.tabs).toHaveLength(0)
  })

  it('closes active tab and returns adjacent fallback path', () => {
    const store = useTabsStore()
    store.visitRoute(mockRoute('/a', 'A', 'ViewA'))
    store.visitRoute(mockRoute('/b', 'B', 'ViewB'))
    store.visitRoute(mockRoute('/c', 'C', 'ViewC'))

    const next = store.closeTab('/b', '/b')
    expect(next).toBe('/c')
    expect(store.tabs.map((t) => t.path)).toEqual(['/a', '/c'])
    expect(store.cachedViews).toEqual(['ViewA', 'ViewC'])
  })

  it('supports closeOthers, closeLeft, closeRight and closeAll', () => {
    const store = useTabsStore()
    store.visitRoute(mockRoute('/a', 'A', 'ViewA'))
    store.visitRoute(mockRoute('/b', 'B', 'ViewB'))
    store.visitRoute(mockRoute('/c', 'C', 'ViewC'))
    store.visitRoute(mockRoute('/d', 'D', 'ViewD'))

    store.closeLeft('/b')
    expect(store.tabs.map((t) => t.path)).toEqual(['/b', '/c', '/d'])

    store.closeRight('/c')
    expect(store.tabs.map((t) => t.path)).toEqual(['/b', '/c'])

    store.closeOthers('/c')
    expect(store.tabs.map((t) => t.path)).toEqual(['/c'])

    expect(store.closeAll()).toBeNull()
    expect(store.tabs).toHaveLength(0)
  })

  it('refreshes tab by temporarily dropping cache and incrementing seed', async () => {
    const store = useTabsStore()
    store.visitRoute(mockRoute('/system/users', '用户管理', 'SystemUsersView'))
    expect(store.getRefreshSeed('/system/users')).toBe(0)

    const refreshPromise = store.refreshTab('/system/users')
    expect(store.isRefreshing('/system/users')).toBe(true)
    expect(store.cachedViews).toEqual([])
    expect(store.getRefreshSeed('/system/users')).toBe(1)

    await refreshPromise
    expect(store.isRefreshing('/system/users')).toBe(false)
    expect(store.cachedViews).toEqual(['SystemUsersView'])
  })

  it('isolates persisted tabs per user/org scope and filters unauthorized routes on restore', () => {
    const store = useTabsStore()
    store.syncScope('u1:org1')
    store.visitRoute(mockRoute('/system/users', '用户管理', 'SystemUsersView'))
    store.visitRoute(mockRoute('/system/roles', '角色管理', 'SystemRolesView'))

    // 切换组织后旧页签清空
    store.syncScope('u1:org2')
    expect(store.tabs).toHaveLength(0)

    // 切回原组织且仅保留有权限路径
    store.syncScope('u1:org1', new Set(['/system/users']))
    expect(store.tabs.map((t) => t.path)).toEqual(['/system/users'])
  })
})
