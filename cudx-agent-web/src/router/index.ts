import { createRouter, createWebHistory, type RouteComponent, type RouteRecordRaw } from 'vue-router'
import type { MenuTreeNode } from '../api/auth'
import { useAuthStore } from '../stores/auth'

const AdminLayout = () => import('../layout/AdminLayout.vue')
const LoginPage = () => import('../views/login/LoginPage.vue')

/**
 * 后端菜单 componentKey -> 前端异步懒加载页面组件映射表。
 * 未在映射表中的自定义动态菜单统一回退到 CustomDynamicView。
 */
const VIEW_COMPONENT_MAP: Record<string, () => Promise<RouteComponent>> = {
  ChatView: () => import('../views/chat/ChatView.vue'),
  KbView: () => import('../views/kb/KbView.vue'),
  SkillsView: () => import('../views/skills/SkillsView.vue'),
  ModelsView: () => import('../views/models/ModelsView.vue'),
  SystemUsersView: () => import('../views/system/SystemUsersView.vue'),
  SystemRolesView: () => import('../views/system/SystemRolesView.vue'),
  SystemMenusView: () => import('../views/system/SystemMenusView.vue'),
  CustomDynamicView: () => import('../views/common/CustomDynamicView.vue')
}

function resolveViewComponent(componentKey?: string): () => Promise<RouteComponent> {
  if (componentKey && VIEW_COMPONENT_MAP[componentKey]) {
    return VIEW_COMPONENT_MAP[componentKey]
  }
  return VIEW_COMPONENT_MAP.CustomDynamicView
}

const staticRoutes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: LoginPage,
    meta: { title: '登录', public: true }
  }
]

export const router = createRouter({
  history: createWebHistory(),
  routes: staticRoutes
})

const DYNAMIC_LAYOUT_ROUTE_NAME = 'AdminRootLayout'
const registeredDynamicRouteNames = new Set<string>()

/**
 * 清空已注册的动态路由（退出登录或权限变更重新注册前调用）。
 */
export function resetDynamicRoutes() {
  for (const name of registeredDynamicRouteNames) {
    if (router.hasRoute(name)) {
      router.removeRoute(name)
    }
  }
  registeredDynamicRouteNames.clear()
}

/**
 * 根据后端返回的当前用户有权限菜单树，动态生成并注册嵌套式懒加载 vue-router 路由表。
 */
export function registerDynamicRoutes(menus: MenuTreeNode[]): string {
  resetDynamicRoutes()

  let firstMenuPath = '/chat'
  let foundFirst = false
  const childRoutes: RouteRecordRaw[] = []

  function walk(nodes: MenuTreeNode[], parentBreadcrumbs: string[]) {
    for (const node of nodes) {
      const currentCrumbs = [...parentBreadcrumbs, node.permName]
      if (node.permType === 'MENU' && node.routePath) {
        const normalizedPath = node.routePath.startsWith('/') ? node.routePath : `/${node.routePath}`
        if (!foundFirst) {
          firstMenuPath = normalizedPath
          foundFirst = true
        }
        const routeName = `dyn_${node.permCode.replace(/[^a-zA-Z0-9_]/g, '_')}`
        const componentKey = node.component || 'CustomDynamicView'
        childRoutes.push({
          path: normalizedPath,
          name: routeName,
          component: resolveViewComponent(componentKey),
          meta: {
            title: node.permName,
            icon: node.icon,
            permCode: node.permCode,
            componentKey,
            breadcrumbs: currentCrumbs,
            buttons: node.buttons || []
          }
        })
      }
      if (node.children && node.children.length > 0) {
        walk(node.children, currentCrumbs)
      }
    }
  }

  walk(menus || [], [])

  router.addRoute({
    path: '/',
    name: DYNAMIC_LAYOUT_ROUTE_NAME,
    component: AdminLayout,
    redirect: firstMenuPath,
    children: childRoutes
  })
  registeredDynamicRouteNames.add(DYNAMIC_LAYOUT_ROUTE_NAME)

  const fallbackName = 'dyn_fallback_redirect'
  router.addRoute({
    path: '/:pathMatch(.*)*',
    name: fallbackName,
    redirect: firstMenuPath
  })
  registeredDynamicRouteNames.add(fallbackName)

  return firstMenuPath
}

/**
 * 全局前置路由守卫：校验登录态并按菜单数据动态注册懒加载路由。
 */
router.beforeEach(async (to) => {
  const authStore = useAuthStore()
  const hasToken = authStore.hasToken()

  if (to.path === '/login') {
    if (hasToken && authStore.dynamicRoutesLoaded) {
      return '/'
    }
    return true
  }

  if (!hasToken) {
    resetDynamicRoutes()
    authStore.clearSession()
    return '/login'
  }

  if (!authStore.dynamicRoutesLoaded) {
    try {
      const profile = await authStore.fetchCurrentUser()
      registerDynamicRoutes(profile.menus || [])
      authStore.markRoutesLoaded(true)
      return { path: to.fullPath, replace: true }
    } catch {
      resetDynamicRoutes()
      authStore.clearSession()
      return '/login'
    }
  }

  return true
})
