import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import type { UserProfile } from '../../api/client'
import { setAccessToken } from '../../api/client'
import { useAuthStore } from '../auth'

function createMockUser(overrides: Partial<UserProfile> = {}): UserProfile {
  return {
    id: 'u-1',
    username: 'tester',
    nickname: '测试账号',
    roles: ['DEV'],
    isAdmin: false,
    permissions: ['sys:user:view', 'sys:user:create'],
    menus: [],
    dataScope: 'ORG',
    activeOrgId: 'org-1',
    activeOrgName: '研发中心',
    availableOrgs: [{ orgId: 'org-1', orgName: '研发中心', primaryOrg: true }],
    ...overrides
  } as UserProfile
}

describe('useAuthStore', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
    vi.restoreAllMocks()
  })

  it('denies all permissions when user is not logged in', () => {
    const store = useAuthStore()
    expect(store.hasPermission('sys:user:view')).toBe(false)
    expect(store.hasPermission(['sys:user:view'], 'any')).toBe(false)
    expect(store.hasPermission(['sys:user:view'], 'all')).toBe(false)
  })

  it('evaluates single and multi permissions with any/all modes strictly', () => {
    const store = useAuthStore()
    store.setUserSession(createMockUser({ isAdmin: true, permissions: ['sys:user:view', 'sys:user:create'] }))

    // 即使 isAdmin=true，也严格以 permissions 集合为准
    expect(store.hasPermission('sys:user:view')).toBe(true)
    expect(store.hasPermission('sys:user:delete')).toBe(false)
    expect(store.hasPermission([])).toBe(true)
    expect(store.hasPermission(['sys:user:view', 'sys:user:delete'], 'any')).toBe(true)
    expect(store.hasPermission(['sys:user:view', 'sys:user:delete'], 'all')).toBe(false)
    expect(store.hasPermission(['sys:user:view', 'sys:user:create'], 'all')).toBe(true)
  })

  it('tracks session restoration and clears session cleanly', () => {
    setAccessToken('mock-token')
    const store = useAuthStore()
    expect(store.hasToken()).toBe(true)
    expect(store.isRestoringSession).toBe(true)

    store.setUserSession(createMockUser())
    store.markRoutesLoaded(true)
    expect(store.isRestoringSession).toBe(false)
    expect(store.hasActiveOrg).toBe(true)

    store.clearSession()
    expect(store.token).toBeNull()
    expect(store.currentUser).toBeNull()
    expect(store.dynamicRoutesLoaded).toBe(false)
    expect(store.hasToken()).toBe(false)
  })
})
