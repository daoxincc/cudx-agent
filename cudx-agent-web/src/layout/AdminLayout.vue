<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowDown, Check, Expand, Fold, OfficeBuilding } from '@element-plus/icons-vue'
import { authApi, type OrgIdentitySummary } from '../api/auth'
import { getRefreshToken, setAccessToken, setRefreshToken, showApiError } from '../utils/http'
import { useAuthStore } from '../stores/auth'
import { registerDynamicRoutes, resetDynamicRoutes } from '../router'
import SidebarMenuItem from '../components/SidebarMenuItem.vue'
import CudxDialog from '../components/CudxDialog.vue'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()

const sidebarCollapsed = ref(false)
const switchingOrg = ref(false)
const currentUser = computed(() => authStore.currentUser)
const availableOrgs = computed<OrgIdentitySummary[]>(() => authStore.availableOrgs)

const currentBreadcrumbs = computed<string[]>(() => {
  const list = route.meta?.breadcrumbs
  return Array.isArray(list) && list.length > 0 ? (list as string[]) : ['工作台']
})

const pwdDialogVisible = ref(false)
const pwdForm = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })
const pwdSubmitting = ref(false)

function handleMenuSelect(path: string) {
  if (path && path !== route.path) {
    router.push(path)
  }
}

function handleUserDropdown(command: string) {
  if (command === 'password') {
    pwdForm.oldPassword = ''
    pwdForm.newPassword = ''
    pwdForm.confirmPassword = ''
    pwdDialogVisible.value = true
  } else if (command === 'logout') {
    handleLogout()
  }
}

async function handleChangePassword() {
  if (!pwdForm.oldPassword || !pwdForm.newPassword) {
    return ElMessage.warning('请填写原密码与新密码')
  }
  if (pwdForm.newPassword.length < 6) {
    return ElMessage.warning('新密码长度不能少于 6 位')
  }
  if (pwdForm.newPassword !== pwdForm.confirmPassword) {
    return ElMessage.warning('两次输入的新密码不一致')
  }
  pwdSubmitting.value = true
  try {
    await authApi.changePassword(pwdForm.oldPassword, pwdForm.newPassword)
    pwdDialogVisible.value = false
    ElMessage.success('密码修改成功')
  } catch (err: any) {
    showApiError(err, '修改密码失败')
  } finally {
    pwdSubmitting.value = false
  }
}

async function handleSwitchOrg(targetOrgId: string) {
  if (!targetOrgId || targetOrgId === currentUser.value?.activeOrgId || switchingOrg.value) {
    return
  }
  switchingOrg.value = true
  try {
    const res = await authApi.switchOrg(targetOrgId, getRefreshToken())
    setAccessToken(res.accessToken)
    if (res.refreshToken) {
      setRefreshToken(res.refreshToken)
    }
    authStore.setUserSession(res.user)
    const firstMenuPath = registerDynamicRoutes(res.user.menus || [])
    authStore.markRoutesLoaded(true)

    // 校验当前路径在新激活组织下是否仍有访问权限；无权则跳转至新组织首个有权限菜单
    const resolved = router.resolve(route.path)
    const stillPermitted = resolved.matched.some((r) => r.path === route.path)
    if (!stillPermitted) {
      await router.replace(firstMenuPath)
    }
    ElMessage.success(`已切换至「${res.user.activeOrgName}」`)
  } catch (err: any) {
    showApiError(err, '切换组织身份失败')
  } finally {
    switchingOrg.value = false
  }
}

async function handleLogout() {
  try {
    await authApi.logout(getRefreshToken())
  } catch {
    // 即使网络异常也继续清理本地会话
  }
  resetDynamicRoutes()
  authStore.clearSession()
  router.replace('/login')
  ElMessage.info('已退出登录')
}
</script>

<template>
  <div v-if="currentUser" class="app-wrapper" :class="{ 'is-collapsed': sidebarCollapsed }">
    <!-- 经典 vue-admin-template 左侧深色侧边栏（完全由动态菜单树驱动） -->
    <aside class="sidebar-container">
      <div class="sidebar-logo-container">
        <span class="sidebar-logo-badge">C</span>
        <span v-if="!sidebarCollapsed" class="sidebar-logo-title">CUDX Agent</span>
      </div>
      <el-menu
        class="sidebar-menu"
        :default-active="route.path"
        :collapse="sidebarCollapsed"
        :collapse-transition="false"
        background-color="#304156"
        text-color="#bfcbd9"
        active-text-color="#409EFF"
        @select="handleMenuSelect"
      >
        <SidebarMenuItem v-for="menu in authStore.menus" :key="menu.id" :item="menu" />
      </el-menu>
    </aside>

    <!-- 右侧主容器：顶部 Navbar + 路由内容区 AppMain -->
    <div class="main-container">
      <header class="navbar">
        <div class="navbar-left">
          <button
            type="button"
            class="hamburger-container"
            :title="sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'"
            @click="sidebarCollapsed = !sidebarCollapsed"
          >
            <el-icon :size="18">
              <Expand v-if="sidebarCollapsed" />
              <Fold v-else />
            </el-icon>
          </button>
          <el-breadcrumb separator="/" class="app-breadcrumb">
            <el-breadcrumb-item>首页</el-breadcrumb-item>
            <el-breadcrumb-item v-for="crumb in currentBreadcrumbs" :key="crumb">
              {{ crumb }}
            </el-breadcrumb-item>
          </el-breadcrumb>
        </div>

        <div class="navbar-right">
          <el-dropdown
            v-if="currentUser.activeOrgName"
            trigger="click"
            :disabled="switchingOrg || availableOrgs.length <= 1"
            @command="handleSwitchOrg"
          >
            <div class="org-switcher" :class="{ 'is-clickable': availableOrgs.length > 1 }">
              <el-icon :size="15" class="org-switcher-icon"><OfficeBuilding /></el-icon>
              <span class="org-switcher-name">{{ currentUser.activeOrgName }}</span>
              <el-icon v-if="availableOrgs.length > 1" :size="12" style="color: #64748b"><ArrowDown /></el-icon>
            </div>
            <template #dropdown>
              <el-dropdown-menu class="org-switcher-menu">
                <el-dropdown-item disabled class="org-switcher-header">切换激活组织 / 任职身份</el-dropdown-item>
                <el-dropdown-item
                  v-for="org in availableOrgs"
                  :key="org.orgId"
                  :command="org.orgId"
                  :divided="org === availableOrgs[0]"
                >
                  <div class="org-option-row">
                    <div class="org-option-main">
                      <span class="org-option-name">{{ org.orgName }}</span>
                      <el-tag v-if="org.primary" size="small" type="success" effect="plain">主</el-tag>
                      <span v-if="org.positionTitle" class="org-option-title">{{ org.positionTitle }}</span>
                    </div>
                    <div class="org-option-meta">
                      <span class="org-option-roles">{{ org.roles.join(' / ') }}</span>
                      <el-icon v-if="org.orgId === currentUser.activeOrgId" color="#409eff"><Check /></el-icon>
                    </div>
                  </div>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <div class="navbar-roles">
            <el-tag v-for="rc in currentUser.roles" :key="rc" size="small" effect="plain">{{ rc }}</el-tag>
          </div>
          <el-dropdown trigger="click" @command="handleUserDropdown">
            <div class="avatar-wrapper">
              <span class="user-avatar">
                {{ (currentUser.nickname || currentUser.username).slice(0, 1).toUpperCase() }}
              </span>
              <span class="user-nickname">{{ currentUser.nickname }}</span>
              <el-icon :size="12" style="color: #64748b"><ArrowDown /></el-icon>
            </div>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>账号：{{ currentUser.username }}</el-dropdown-item>
                <el-dropdown-item command="password" divided>修改密码</el-dropdown-item>
                <el-dropdown-item command="logout" divided style="color: #ef4444">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>

      <div class="app-main">
        <router-view :key="currentUser.activeOrgId || 'default'" />
      </div>
    </div>

    <CudxDialog v-model="pwdDialogVisible" title="修改密码" width="420px">
      <el-form :model="pwdForm" label-width="84px">
        <el-form-item label="原密码">
          <el-input v-model="pwdForm.oldPassword" type="password" show-password placeholder="请输入原密码" />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input v-model="pwdForm.newPassword" type="password" show-password placeholder="至少 6 位" />
        </el-form-item>
        <el-form-item label="确认密码">
          <el-input v-model="pwdForm.confirmPassword" type="password" show-password placeholder="请再次输入新密码" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="pwdDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="pwdSubmitting" @click="handleChangePassword">确认修改</el-button>
      </template>
    </CudxDialog>
  </div>
</template>

<style scoped>
.app-wrapper { flex: 1; display: flex; width: 100%; height: 100%; max-height: 100%; min-height: 0; overflow: hidden; font-family: system-ui, -apple-system, sans-serif; }
.sidebar-container { width: 210px; height: 100%; max-height: 100%; flex-shrink: 0; background-color: #304156; display: flex; flex-direction: column; transition: width 0.28s ease; overflow: hidden; user-select: none; }
.app-wrapper.is-collapsed .sidebar-container { width: 64px; }
.sidebar-logo-container { height: 50px; background: #2b2f3a; display: flex; align-items: center; justify-content: center; gap: 10px; padding: 0 12px; flex-shrink: 0; overflow: hidden; }
.sidebar-logo-badge { width: 28px; height: 28px; border-radius: 6px; background: linear-gradient(135deg, #409eff, #3b82f6); color: #ffffff; font-weight: 800; font-size: 15px; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; }
.sidebar-logo-title { color: #ffffff; font-weight: 600; font-size: 15px; letter-spacing: 0.02em; white-space: nowrap; }
.sidebar-menu { flex: 1; min-height: 0; border-right: none !important; overflow-y: auto; overflow-x: hidden; }
.sidebar-menu :deep(.el-sub-menu .el-menu-item) { background-color: #1f2d3d !important; min-width: 0; }
.sidebar-menu :deep(.el-sub-menu .el-menu-item:hover) { background-color: #001528 !important; }
.main-container { flex: 1; min-width: 0; min-height: 0; height: 100%; max-height: 100%; display: flex; flex-direction: column; background-color: #f0f2f5; overflow: hidden; }
.navbar { height: 50px; flex-shrink: 0; background: #ffffff; box-shadow: 0 1px 4px rgba(0, 21, 41, 0.08); display: flex; align-items: center; justify-content: space-between; padding: 0 18px 0 0; z-index: 10; }
.navbar-left { display: flex; align-items: center; height: 100%; }
.hamburger-container { width: 50px; height: 50px; border: none; background: transparent; cursor: pointer; display: inline-flex; align-items: center; justify-content: center; color: #5a5e66; transition: background 0.2s; }
.hamburger-container:hover { background: rgba(0, 0, 0, 0.03); }
.app-breadcrumb { margin-left: 8px; font-size: 14px; }
.navbar-right { display: flex; align-items: center; gap: 12px; }
.org-switcher { display: inline-flex; align-items: center; gap: 6px; padding: 4px 10px; border-radius: 6px; border: 1px solid #e2e8f0; background: #f8fafc; color: #334155; font-size: 13px; transition: all 0.2s; }
.org-switcher.is-clickable { cursor: pointer; }
.org-switcher.is-clickable:hover { border-color: #409eff; color: #409eff; background: #ecf5ff; }
.org-switcher-icon { color: #409eff; }
.org-switcher-name { max-width: 180px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-weight: 500; }
.org-option-row { display: flex; align-items: center; justify-content: space-between; gap: 16px; min-width: 240px; }
.org-option-main { display: flex; align-items: center; gap: 6px; }
.org-option-name { font-weight: 500; color: #1e293b; }
.org-option-title { font-size: 12px; color: #64748b; }
.org-option-meta { display: flex; align-items: center; gap: 8px; }
.org-option-roles { font-size: 11.5px; color: #94a3b8; }
.navbar-roles { display: flex; align-items: center; gap: 6px; }
.avatar-wrapper { display: inline-flex; align-items: center; gap: 8px; cursor: pointer; padding: 4px 8px; border-radius: 6px; transition: background 0.2s; }
.avatar-wrapper:hover { background: #f5f7fa; }
.user-avatar { width: 30px; height: 30px; border-radius: 50%; background: #409eff; color: #ffffff; font-weight: 700; font-size: 13px; display: inline-flex; align-items: center; justify-content: center; }
.user-nickname { font-size: 13.5px; font-weight: 500; color: #303133; }
.app-main { flex: 1; min-height: 0; max-height: 100%; display: flex; flex-direction: column; overflow: hidden; }
</style>
