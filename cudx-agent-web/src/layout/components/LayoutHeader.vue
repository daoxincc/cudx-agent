<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowDown, Check, Expand, Fold, OfficeBuilding } from '@element-plus/icons-vue'
import { authApi, type OrgIdentitySummary } from '@/api/auth'
import { getRefreshToken, setAccessToken, setRefreshToken, showApiError } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'
import { useAuthStore } from '@/stores/auth'
import { useChatDrawerStore } from '@/stores/chatDrawer'
import { registerDynamicRoutes, resetDynamicRoutes } from '@/router'
import { useI18n } from 'vue-i18n'
import CudxDialog from '@/components/CudxDialog.vue'
import BizNotifyBell from '@/components/BizNotifyBell.vue'
import BizLocaleSwitcher from '@/components/BizLocaleSwitcher.vue'
import BizThemeSwitcher from '@/components/BizThemeSwitcher.vue'

defineProps<{
  collapsed: boolean
}>()

const emit = defineEmits<{
  (e: 'toggle-collapse'): void
}>()

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const { t } = useI18n()

const switchingOrg = ref(false)
const currentUser = computed(() => authStore.currentUser)
const availableOrgs = computed<OrgIdentitySummary[]>(() => authStore.availableOrgs)

const currentBreadcrumbs = computed<string[]>(() => {
  const list = route.meta?.breadcrumbs
  // 工作台
  return Array.isArray(list) && list.length > 0 ? (list as string[]) : [t('layout.workspace')]
})

const pwdDialogVisible = ref(false)
const pwdForm = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })
const pwdSubmitting = ref(false)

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
    // 请填写原密码与新密码
    return ElMessage.warning(t('layout.passwordRequired'))
  }
  if (pwdForm.newPassword.length < 6) {
    // 新密码长度不能少于 6 位
    return ElMessage.warning(t('layout.passwordMinLength'))
  }
  if (pwdForm.newPassword !== pwdForm.confirmPassword) {
    // 两次输入的新密码不一致
    return ElMessage.warning(t('layout.passwordMismatch'))
  }
  pwdSubmitting.value = true
  try {
    await authApi.changePassword(pwdForm.oldPassword, pwdForm.newPassword)
    pwdDialogVisible.value = false
    // 密码修改成功
    ElMessage.success(t('layout.passwordChanged'))
  } catch (err: any) {
    // 修改密码失败
    showApiError(err, t('layout.passwordChangeFailed'))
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
    // 已切换至「{org}」
    ElMessage.success(t('layout.switchedOrg', { org: res.user.activeOrgName }))
  } catch (err: any) {
    // 切换组织身份失败
    showApiError(err, t('layout.switchOrgFailed'))
  } finally {
    switchingOrg.value = false
  }
}

async function handleLogout() {
  try {
    await authApi.logout(getRefreshToken())
  } catch (err: unknown) {
    logWarn('LayoutHeader', '调用后端登出接口失败，仍将继续清理本地会话', err)
  }
  useChatDrawerStore().reset()
  authStore.clearSession()
  await router.replace('/login')
  resetDynamicRoutes()
  // 已退出登录
  ElMessage.info(t('layout.loggedOut'))
}
</script>

<template>
  <header v-if="currentUser" class="navbar">
    <div class="navbar-left">
      <!-- 展开侧边栏 / 收起侧边栏 -->
      <button
        type="button"
        class="hamburger-container"
        :title="collapsed ? t('layout.expandSidebar') : t('layout.collapseSidebar')"
        @click="emit('toggle-collapse')"
      >
        <el-icon :size="18">
          <Expand v-if="collapsed" />
          <Fold v-else />
        </el-icon>
      </button>
      <el-breadcrumb separator="/" class="app-breadcrumb">
        <!-- 首页 -->
        <el-breadcrumb-item>{{ t('layout.home') }}</el-breadcrumb-item>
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
            <!-- 切换激活组织 / 任职身份 -->
            <el-dropdown-item disabled class="org-switcher-header">{{ t('layout.switchOrgHeader') }}</el-dropdown-item>
            <el-dropdown-item
              v-for="org in availableOrgs"
              :key="org.orgId"
              :command="org.orgId"
              :divided="org === availableOrgs[0]"
            >
              <div class="org-option-row">
                <div class="org-option-main">
                  <span class="org-option-name">{{ org.orgName }}</span>
                  <el-tag v-if="org.primary" size="small" type="success" effect="plain">
                    <!-- 主 -->
                    {{ t('layout.primaryOrgBadge') }}
                  </el-tag>
                  <span v-if="org.positionTitle" class="org-option-title">{{ org.positionTitle }}</span>
                </div>
                <div class="org-option-meta">
                  <span class="org-option-roles">{{ org.roles.join(' / ') }}</span>
                  <el-icon v-if="org.orgId === currentUser.activeOrgId" color="var(--el-color-primary)"><Check /></el-icon>
                </div>
              </div>
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>

      <!-- 未分配组织 -->
      <el-tag v-else type="warning" effect="plain" size="small">{{ t('layout.unassignedOrg') }}</el-tag>

      <div v-if="currentUser.roles && currentUser.roles.length > 0" class="navbar-roles">
        <el-tag v-for="rc in currentUser.roles" :key="rc" size="small" effect="plain">{{ rc }}</el-tag>
      </div>

      <BizThemeSwitcher />

      <BizLocaleSwitcher />

      <!-- GitHub 仓库 -->
      <el-tooltip :content="t('layout.githubRepo')" placement="bottom">
        <!-- GitHub 仓库 -->
        <a
          class="navbar-icon-link"
          href="https://github.com/daoxincc/cudx-agent"
          target="_blank"
          rel="noopener noreferrer"
          :aria-label="t('layout.githubRepo')"
        >
          <svg viewBox="0 0 24 24" width="18" height="18" fill="currentColor" aria-hidden="true">
            <path
              d="M12 2C6.477 2 2 6.484 2 12.017c0 4.425 2.865 8.18 6.839 9.504.5.092.682-.217.682-.483 0-.237-.008-.868-.013-1.703-2.782.605-3.369-1.343-3.369-1.343-.454-1.158-1.11-1.466-1.11-1.466-.908-.62.069-.608.069-.608 1.003.07 1.53 1.032 1.53 1.032.892 1.53 2.341 1.088 2.91.832.092-.647.35-1.088.636-1.338-2.22-.253-4.555-1.113-4.555-4.951 0-1.093.39-1.988 1.029-2.688-.103-.253-.446-1.272.098-2.65 0 0 .84-.27 2.75 1.026A9.564 9.564 0 0 1 12 6.844a9.59 9.59 0 0 1 2.504.337c1.909-1.296 2.747-1.027 2.747-1.027.546 1.379.202 2.398.1 2.651.64.7 1.028 1.595 1.028 2.688 0 3.848-2.339 4.695-4.566 4.943.359.309.678.92.678 1.855 0 1.338-.012 2.419-.012 2.747 0 .268.18.58.688.482A10.02 10.02 0 0 0 22 12.017C22 6.484 17.522 2 12 2Z"
            />
          </svg>
        </a>
      </el-tooltip>

      <BizNotifyBell />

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
            <!-- 账号：{username} -->
            <el-dropdown-item disabled>{{ t('layout.accountPrefix', { username: currentUser.username }) }}</el-dropdown-item>
            <!-- 修改密码 -->
            <el-dropdown-item command="password" divided>{{ t('layout.changePassword') }}</el-dropdown-item>
            <!-- 退出登录 -->
            <el-dropdown-item command="logout" divided style="color: #ef4444">{{ t('layout.logout') }}</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>

    <!-- 修改密码 -->
    <CudxDialog v-model="pwdDialogVisible" :title="t('layout.changePassword')" width="420px">
      <el-form :model="pwdForm" label-width="115px">
        <!-- 原密码 -->
        <el-form-item :label="t('layout.oldPassword')">
          <!-- 请输入原密码 -->
          <el-input v-model="pwdForm.oldPassword" type="password" show-password :placeholder="t('layout.oldPasswordPlaceholder')" />
        </el-form-item>
        <!-- 新密码 -->
        <el-form-item :label="t('layout.newPassword')">
          <!-- 至少 6 位 -->
          <el-input v-model="pwdForm.newPassword" type="password" show-password :placeholder="t('layout.newPasswordPlaceholder')" />
        </el-form-item>
        <!-- 确认密码 -->
        <el-form-item :label="t('layout.confirmPassword')">
          <!-- 请再次输入新密码 -->
          <el-input v-model="pwdForm.confirmPassword" type="password" show-password :placeholder="t('layout.confirmPasswordPlaceholder')" />
        </el-form-item>
      </el-form>
      <template #footer>
        <!-- 取消 -->
        <el-button @click="pwdDialogVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="pwdSubmitting" @click="handleChangePassword">
          <!-- 确认修改 -->
          {{ t('layout.confirmChangePassword') }}
        </el-button>
      </template>
    </CudxDialog>
  </header>
</template>

<style scoped>
.navbar {
  height: 50px;
  flex-shrink: 0;
  background: var(--cudx-bg-surface);
  box-shadow: var(--cudx-shadow-navbar);
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 18px 0 0;
  z-index: 10;
  transition: background-color 0.2s ease;
}

.navbar-left {
  display: flex;
  align-items: center;
  height: 100%;
}

.hamburger-container {
  width: 50px;
  height: 50px;
  border: none;
  background: transparent;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--cudx-text-secondary);
  transition: background 0.2s, color 0.2s;
}

.hamburger-container:hover {
  background: var(--cudx-bg-hover);
  color: var(--cudx-text-primary);
}

.app-breadcrumb {
  margin-left: 8px;
  font-size: 14px;
}

.navbar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.org-switcher {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 6px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  color: var(--cudx-text-regular);
  font-size: 13px;
  transition: all 0.2s;
}

.org-switcher.is-clickable {
  cursor: pointer;
}

.org-switcher.is-clickable:hover {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
  background: var(--cudx-accent-bg-hover);
}

.org-switcher-icon {
  color: var(--el-color-primary);
}

.org-switcher-name {
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
}

.org-option-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  min-width: 240px;
}

.org-option-main {
  display: flex;
  align-items: center;
  gap: 6px;
}

.org-option-name {
  font-weight: 500;
  color: var(--cudx-text-primary);
}

.org-option-title {
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.org-option-meta {
  display: flex;
  align-items: center;
  gap: 8px;
}

.org-option-roles {
  font-size: 11.5px;
  color: var(--cudx-text-placeholder);
}

.navbar-roles {
  display: flex;
  align-items: center;
  gap: 6px;
}

.navbar-icon-link {
  width: 34px;
  height: 34px;
  border-radius: 6px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  line-height: 1;
  color: var(--cudx-text-secondary);
  transition: background-color 0.2s, color 0.2s;
}

.navbar-icon-link svg {
  display: block;
}

.navbar-icon-link:hover {
  background: var(--cudx-bg-muted);
  color: var(--el-color-primary);
}

.avatar-wrapper {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  padding: 4px 8px;
  border-radius: 6px;
  transition: background 0.2s;
}

.avatar-wrapper:hover {
  background: var(--cudx-bg-hover);
}

.user-avatar {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: var(--el-color-primary);
  color: #ffffff;
  font-weight: 700;
  font-size: 13px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.user-nickname {
  font-size: 13.5px;
  font-weight: 500;
  color: var(--cudx-text-primary);
}
</style>
