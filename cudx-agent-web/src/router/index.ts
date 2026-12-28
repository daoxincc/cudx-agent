import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import type { MenuTreeNode } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'
import { logError } from '@/utils/errorLog'
import { resolveViewComponent } from './viewComponentMap'

const AdminLayout = () => import('@/layout/AdminLayout.vue')
const LoginPage = () => import('@/views/auth/login/Index.vue')
const OAuth2CallbackPage = () => import('@/views/auth/callback/Index.vue')
const NoOrgPage = () => import('@/views/auth/no-org/Index.vue')

const staticRoutes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: LoginPage,
    meta: { title: '登录', public: true }
  },
  {
    path: '/oauth2/callback',
    name: 'OAuth2Callback',
    component: OAuth2CallbackPage,
    meta: { title: 'OAuth2 回调', public: true }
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

  let firstMenuPath = '/ai/kb'
  let foundFirst = false
  const childRoutes: RouteRecordRaw[] = []
  const seenPaths = new Set<string>()
  const seenNames = new Set<string>()

  function walk(nodes: MenuTreeNode[], parentBreadcrumbs: string[]) {
    for (const node of nodes) {
      const currentCrumbs = [...parentBreadcrumbs, node.permName]
      if (node.permType === 'MENU') {
        const linkType = node.linkType || 'INTERNAL'
        // 新窗口外链菜单直接通过侧边栏打开外部页面，不注册前端路由
        if (linkType !== 'EXTERNAL') {
          const rawPath =
            node.routePath || (linkType === 'IFRAME' ? `/ext/${node.permCode.replace(/[^a-zA-Z0-9_-]/g, '-')}` : '')
          if (rawPath) {
            const normalizedPath = rawPath.startsWith('/') ? rawPath : `/${rawPath}`
            if (!foundFirst) {
              firstMenuPath = normalizedPath
              foundFirst = true
            }
            const routeName = `dyn_${node.permCode.replace(/[^a-zA-Z0-9_]/g, '_')}`
            if (seenPaths.has(normalizedPath) || seenNames.has(routeName)) {
              continue
            }
            seenPaths.add(normalizedPath)
            seenNames.add(routeName)
            const componentKey = linkType === 'IFRAME' ? 'IframeView' : node.component || 'CustomDynamicView'
            childRoutes.push({
              path: normalizedPath,
              name: routeName,
              component: resolveViewComponent(componentKey),
              meta: {
                title: node.permName,
                icon: node.icon,
                permCode: node.permCode,
                componentKey,
                linkType,
                linkUrl: node.linkUrl || '',
                breadcrumbs: currentCrumbs,
                buttons: node.buttons || []
              }
            })
            registeredDynamicRouteNames.add(routeName)
          }
        }
      }
      if (node.children && node.children.length > 0) {
        walk(node.children, currentCrumbs)
      }
    }
  }

  walk(menus || [], [])

  // 当用户尚未分配有效组织机构或无任何可见菜单时，注册空态提示页，避免无限重定向或报错
  if (childRoutes.length === 0) {
    firstMenuPath = '/no-org'
    childRoutes.push({
      path: '/no-org',
      name: 'dyn_no_org',
      component: NoOrgPage,
      meta: {
        title: '未分配组织机构',
        breadcrumbs: ['组织提示']
      }
    })
    registeredDynamicRouteNames.add('dyn_no_org')
  }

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
    } catch (err: unknown) {
      logError('Router', '初始化用户信息与动态菜单失败，已重置会话并跳转登录页', err)
      resetDynamicRoutes()
      authStore.clearSession()
      return '/login'
    }
  }

  return true
})
