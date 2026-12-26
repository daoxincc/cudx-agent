<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { OfficeBuilding, Refresh, SwitchButton } from '@element-plus/icons-vue'
import { authApi } from '@/api/auth'
import { getRefreshToken, showApiError } from '@/utils/http'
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
      ElMessage.success(t('ops.authExtra.noOrg.activatedOrg', { name: profile.activeOrgName }))
      await router.replace(firstPath)
    } else {
      ElMessage.warning(t('ops.authExtra.noOrg.noAvailableOrg'))
    }
  } catch (err: any) {
    showApiError(err, t('ops.authExtra.noOrg.refreshFailed'))
  } finally {
    checking.value = false
  }
}

async function handleLogout() {
  try {
    await authApi.logout(getRefreshToken())
  } catch {
    // 忽略登出异常，直接清理本地态
  }
  authStore.clearSession()
  await router.replace('/login')
  resetDynamicRoutes()
  ElMessage.info(t('ops.authExtra.noOrg.loggedOut'))
}
</script>

<template>
  <div class="no-org-page">
    <div class="no-org-card">
      <div class="no-org-icon-wrap">
        <el-icon :size="40" color="#f59e0b"><OfficeBuilding /></el-icon>
      </div>
      <h2 class="no-org-title">{{ hasOrg ? t('ops.authExtra.noOrg.titleNoMenus') : t('ops.authExtra.noOrg.titleNoOrg') }}</h2>
      <p class="no-org-desc">
        <template v-if="hasOrg">
          {{ t('ops.authExtra.noOrg.descNoMenus', { orgName: authStore.activeOrgName }) }}
        </template>
        <template v-else>
          {{ t('ops.authExtra.noOrg.descNoOrg') }}
        </template>
      </p>
      <div class="no-org-actions">
        <el-button type="primary" :icon="Refresh" :loading="checking" @click="handleRecheck">
          {{ t('ops.authExtra.noOrg.recheck') }}
        </el-button>
        <el-button :icon="SwitchButton" @click="handleLogout">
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
  background: #fef3c7;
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
