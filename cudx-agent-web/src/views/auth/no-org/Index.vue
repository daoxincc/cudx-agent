<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { OfficeBuilding, Refresh, SwitchButton } from '@element-plus/icons-vue'
import { authApi } from '@/api/auth'
import { getRefreshToken, showApiError } from '@/utils/http'
import { logWarn } from '@/utils/errorLog'
import { useAuthStore } from '@/stores/auth'
import { registerDynamicRoutes, resetDynamicRoutes } from '@/router'

defineOptions({ name: 'NoOrgView' })

const { t } = useI18n()
const router = useRouter()
const authStore = useAuthStore()
const checking = ref(false)

const hasOrg = computed(() => authStore.hasActiveOrg)

async function handleRecheck() {
  checking.value = true
  try {
    const profile = await authStore.fetchCurrentUser()
    if (profile.activeOrgId && (profile.availableOrgs?.length || 0) > 0) {
      const firstPath = registerDynamicRoutes(profile.menus || [])
      authStore.markRoutesLoaded(true)
      // 已为您激活组织「{name}」
      ElMessage.success(t('ops.authExtra.noOrg.activatedOrg', { name: profile.activeOrgName }))
      await router.replace(firstPath)
    } else {
      // 暂未检测到可用组织机构，请先联系管理员给你分配组织机构
      ElMessage.warning(t('ops.authExtra.noOrg.noAvailableOrg'))
    }
  } catch (err: any) {
    // 刷新组织状态失败
    showApiError(err, t('ops.authExtra.noOrg.refreshFailed'))
  } finally {
    checking.value = false
  }
}

async function handleLogout() {
  try {
    await authApi.logout(getRefreshToken())
  } catch (err: unknown) {
    logWarn('NoOrgView', '调用后端登出接口失败，仍将继续清理本地会话', err)
  }
  authStore.clearSession()
  await router.replace('/login')
  resetDynamicRoutes()
  // 已退出登录
  ElMessage.info(t('ops.authExtra.noOrg.loggedOut'))
}
</script>

<template>
  <div class="no-org-page">
    <div class="no-org-card">
      <div class="no-org-icon-wrap">
        <el-icon :size="40" color="#f59e0b"><OfficeBuilding /></el-icon>
      </div>
      <!-- 暂无可访问菜单 / 请先联系管理员给你分配组织机构 -->
      <h2 class="no-org-title">{{ hasOrg ? t('ops.authExtra.noOrg.titleNoMenus') : t('ops.authExtra.noOrg.titleNoOrg') }}</h2>
      <p class="no-org-desc">
        <template v-if="hasOrg">
          <!-- 当前激活组织「{orgName}」下暂未配置可见功能菜单，请联系系统管理员为您分配角色权限。 -->
          {{ t('ops.authExtra.noOrg.descNoMenus', { orgName: authStore.activeOrgName }) }}
        </template>
        <template v-else>
          <!-- 当前账号尚未关联任何有效的组织机构任职（或所属组织已被管理员撤除/停用），分配完成后可点击下方按钮重新进入工作台。 -->
          {{ t('ops.authExtra.noOrg.descNoOrg') }}
        </template>
      </p>
      <div class="no-org-actions">
        <el-button type="primary" :icon="Refresh" :loading="checking" @click="handleRecheck">
          <!-- 重新检查 -->
          {{ t('ops.authExtra.noOrg.recheck') }}
        </el-button>
        <el-button :icon="SwitchButton" @click="handleLogout">
          <!-- 退出登录 -->
          {{ t('ops.authExtra.noOrg.logout') }}
        </el-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.no-org-page {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  box-sizing: border-box;
}

.no-org-card {
  width: 100%;
  max-width: 480px;
  background: var(--cudx-bg-surface);
  border-radius: 12px;
  border: 1px solid var(--cudx-border-color);
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.05);
  padding: 40px 32px;
  text-align: center;
}

.no-org-icon-wrap {
  width: 72px;
  height: 72px;
  border-radius: 50%;
  background: var(--cudx-warning-bg);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 20px;
}

.no-org-title {
  margin: 0 0 12px;
  font-size: 19px;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.no-org-desc {
  margin: 0 0 28px;
  font-size: 14px;
  line-height: 1.65;
  color: var(--cudx-text-muted);
}

.no-org-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
}
</style>
