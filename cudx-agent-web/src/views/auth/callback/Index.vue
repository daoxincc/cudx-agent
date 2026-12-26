<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { authApi } from '@/api/auth'
import { setAccessToken, setRefreshToken } from '@/utils/http'
import { useAuthStore } from '@/stores/auth'
import { registerDynamicRoutes } from '@/router'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const errorText = ref('')

onMounted(async () => {
  const code = typeof route.query.code === 'string' ? route.query.code : ''
  if (!code) {
    // 缺少 OAuth2 授权码（code），请重新发起登录
    errorText.value = t('ops.authExtra.callback.missingCode')
    return
  }
  try {
    const verifier = sessionStorage.getItem('cudx_pkce_verifier') || ''
    const redirectUri = `${window.location.origin}/oauth2/callback`
    const tokenRes = await authApi.exchangeAuthorizationCode(code, verifier, redirectUri)
    sessionStorage.removeItem('cudx_pkce_verifier')
    setAccessToken(tokenRes.access_token)
    setRefreshToken(tokenRes.refresh_token || null)
    const profile = await authStore.fetchCurrentUser()
    const firstPath = registerDynamicRoutes(profile.menus || [])
    authStore.markRoutesLoaded(true)
    // 欢迎回来，{name}
    ElMessage.success(t('auth.welcomeBack', { name: profile.nickname }))
    await router.replace(firstPath)
  } catch (err: any) {
    // OAuth2 回调认证失败，请重新登录
    errorText.value = err?.message || t('ops.authExtra.callback.authFailedDefault')
  }
})
</script>

<template>
  <div class="callback-page">
    <div class="callback-card">
      <template v-if="errorText">
        <!-- OAuth2 认证失败 -->
        <el-result icon="error" :title="t('ops.authExtra.callback.resultTitle')" :sub-title="errorText">
          <template #extra>
            <!-- 返回登录页 -->
            <el-button type="primary" @click="router.replace('/login')">{{ t('ops.authExtra.callback.backToLogin') }}</el-button>
          </template>
        </el-result>
      </template>
      <template v-else>
        <el-skeleton :rows="3" animated />
        <!-- 正在完成 OAuth2 令牌交换与权限初始化... -->
        <p class="callback-hint">{{ t('ops.authExtra.callback.loadingHint') }}</p>
      </template>
    </div>
  </div>
</template>

<style scoped>
.callback-page {
  height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--cudx-bg-muted);
}
.callback-card {
  width: 420px;
  padding: 28px;
  border-radius: 12px;
  background: var(--cudx-bg-surface);
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.08);
  text-align: center;
}
.callback-hint {
  margin-top: 16px;
  color: var(--cudx-text-muted);
  font-size: 13px;
}
</style>
