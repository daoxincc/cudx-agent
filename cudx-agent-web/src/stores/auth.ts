import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { api, getAccessToken, setAccessToken, type MenuTreeNode, type UserProfile } from '@/api/client'
import { setRefreshToken } from '@/utils/http'
import { useTabsStore } from './tabs'
import { useDictStore } from './dict'
import { clearAllWorkflowStartRecords } from '@/utils/workflowStartTracker'

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(getAccessToken())
  const currentUser = ref<UserProfile | null>(null)
  const dynamicRoutesLoaded = ref(false)

  const menus = computed<MenuTreeNode[]>(() => currentUser.value?.menus || [])
  const isAdmin = computed<boolean>(() => Boolean(currentUser.value?.isAdmin))
  const activeOrgId = computed<string>(() => currentUser.value?.activeOrgId || '')
  const activeOrgName = computed<string>(() => currentUser.value?.activeOrgName || '')
  const availableOrgs = computed(() => currentUser.value?.availableOrgs || [])
  const hasActiveOrg = computed<boolean>(() => Boolean(activeOrgId.value) && availableOrgs.value.length > 0)
  const dataScope = computed<string>(() => currentUser.value?.dataScope || 'SELF')
  const permissionSet = computed<Set<string>>(() => new Set(currentUser.value?.permissions || []))
  // 已持有本地 Token 但用户信息与动态路由尚未恢复完成时，处于会话恢复态（避免刷新时闪现登录页）
  const isRestoringSession = computed<boolean>(() => Boolean(token.value) && (!currentUser.value || !dynamicRoutesLoaded.value))

  /**
   * 按钮与菜单权限判断（供自定义 <AuthPermission> 组件及业务代码统一调用）。
   * 所有角色（包括 ADMIN）均严格以角色已分配的权限集合为准，不再硬编码跳过。
   */
  function hasPermission(perm: string | string[], mode: 'any' | 'all' = 'any'): boolean {
    if (!currentUser.value) return false
    const list = Array.isArray(perm) ? perm : [perm]
    if (list.length === 0) return true
    if (mode === 'all') {
      return list.every((code) => permissionSet.value.has(code))
    }
    return list.some((code) => permissionSet.value.has(code))
  }

  function setUserSession(user: UserProfile) {
    token.value = getAccessToken()
    currentUser.value = user
  }

  async function fetchCurrentUser(): Promise<UserProfile> {
    token.value = getAccessToken()
    const profile = await api.getCurrentUser()
    token.value = getAccessToken()
    currentUser.value = profile
    return profile
  }

  function markRoutesLoaded(loaded: boolean) {
    dynamicRoutesLoaded.value = loaded
  }

  function clearSession() {
    setAccessToken(null)
    setRefreshToken(null)
    token.value = null
    currentUser.value = null
    dynamicRoutesLoaded.value = false
    clearAllWorkflowStartRecords()
    useTabsStore().reset()
    useDictStore().invalidate()
  }

  function hasToken(): boolean {
    const current = getAccessToken()
    if (token.value !== current) {
      token.value = current
    }
    return Boolean(current)
  }

  return {
    token,
    currentUser,
    menus,
    isAdmin,
    activeOrgId,
    activeOrgName,
    availableOrgs,
    hasActiveOrg,
    dataScope,
    permissionSet,
    dynamicRoutesLoaded,
    isRestoringSession,
    hasPermission,
    setUserSession,
    fetchCurrentUser,
    markRoutesLoaded,
    clearSession,
    hasToken
  }
})
