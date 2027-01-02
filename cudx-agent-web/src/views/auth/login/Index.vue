<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { authApi, type LoginCaptchaMode } from '@/api/auth'
import { setAccessToken, setRefreshToken } from '@/utils/http'
import { useAuthStore } from '@/stores/auth'
import { registerDynamicRoutes } from '@/router'
import BizLocaleSwitcher from '@/components/BizLocaleSwitcher.vue'
import BizLoginCaptchaDialog from '@/components/BizLoginCaptchaDialog.vue'
import BizThemeSwitcher from '@/components/BizThemeSwitcher.vue'
import brandLogoUrl from '@/assets/brand/cudx-logo.png'

const router = useRouter()
const authStore = useAuthStore()
const { t } = useI18n()

const form = reactive({
  username: '',
  password: ''
})
const loading = ref(false)
const errorMsg = ref('')
const captchaDialogVisible = ref(false)
const captchaMode = ref<LoginCaptchaMode>('ALWAYS')
const captchaRequired = ref(true)

async function refreshCaptchaPolicy(username?: string) {
  try {
    const policy = await authApi.getCaptchaPolicy(username)
    captchaMode.value = policy.mode
    captchaRequired.value = policy.required
  } catch {
    // 策略接口异常时按安全默认要求人机验证
    captchaMode.value = 'ALWAYS'
    captchaRequired.value = true
  }
}

onMounted(() => {
  void refreshCaptchaPolicy()
})

async function submitLogin(captchaToken?: string) {
  loading.value = true
  try {
    const result = await authApi.login(form.username.trim(), form.password, captchaToken)
    setAccessToken(result.accessToken)
    setRefreshToken(result.refreshToken || null)
    authStore.setUserSession(result.user)
    const firstPath = registerDynamicRoutes(result.user.menus || [])
    authStore.markRoutesLoaded(true)
    // 欢迎回来，{name}
    ElMessage.success(t('auth.welcomeBack', { name: result.user.nickname }))
    await router.replace(firstPath)
  } catch (err: any) {
    if (err?.messageCode === 'auth.captcha.required') {
      captchaRequired.value = true
      captchaDialogVisible.value = true
      return
    }
    // 登录失败，请检查账号或密码
    errorMsg.value = err?.message || t('auth.loginFailed')
    void refreshCaptchaPolicy(form.username.trim())
  } finally {
    loading.value = false
  }
}

async function handleLogin() {
  errorMsg.value = ''
  if (!form.username.trim() || !form.password) {
    // 请输入用户名和密码
    errorMsg.value = t('auth.credentialsRequired')
    return
  }
  await refreshCaptchaPolicy(form.username.trim())
  if (captchaRequired.value) {
    captchaDialogVisible.value = true
    return
  }
  await submitLogin()
}

async function handleCaptchaVerified(captchaToken: string) {
  await submitLogin(captchaToken)
}

function fillDemo(username: string, password: string) {
  form.username = username
  form.password = password
  errorMsg.value = ''
}
</script>

<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-lang-bar">
        <BizThemeSwitcher :compact="true" />
        <BizLocaleSwitcher :compact="false" />
      </div>
      <div class="login-header">
        <div class="login-logo-wrap">
          <img :src="brandLogoUrl" alt="CUDX" class="login-logo-img" />
        </div>
        <!-- 自主 Agent 工作台 -->
        <h1 class="login-title">{{ t('auth.title') }}</h1>
        <!-- 请使用系统账号登录，系统将按角色权限自动隔离技能与功能范围 -->
        <p class="login-subtitle">{{ t('auth.subtitle') }}</p>
      </div>

      <el-alert v-if="errorMsg" :title="errorMsg" type="error" show-icon :closable="false" style="margin-bottom: 16px" />

      <el-form :model="form" label-position="top" @submit.prevent="handleLogin">
        <!-- 用户名 -->
        <el-form-item :label="t('auth.username')">
          <!-- 请输入用户名（如 admin / dev / guest） -->
          <el-input
            v-model="form.username"
            :placeholder="t('auth.usernamePlaceholder')"
            size="large"
            autocomplete="username"
            @keyup.enter="handleLogin"
          />
        </el-form-item>
        <!-- 密码 -->
        <el-form-item :label="t('auth.password')">
          <!-- 请输入密码 -->
          <el-input
            v-model="form.password"
            type="password"
            show-password
            :placeholder="t('auth.passwordPlaceholder')"
            size="large"
            autocomplete="current-password"
            @keyup.enter="handleLogin"
          />
        </el-form-item>
        <el-button
          type="primary"
          size="large"
          :loading="loading"
          class="login-submit-btn"
          @click="handleLogin"
        >
          <!-- 登录 -->
          {{ t('auth.loginBtn') }}
        </el-button>
      </el-form>

      <div class="demo-box">
        <!-- 初始演示账号（点击快速填充） -->
        <div class="demo-title">{{ t('auth.demoTitle') }}</div>
        <div class="demo-accounts">
          <button type="button" class="demo-pill" @click="fillDemo('admin', 'admin123')">
            <!-- 管理员 -->
            <strong>admin</strong> / admin123 · {{ t('auth.roleAdmin') }}
          </button>
          <button type="button" class="demo-pill" @click="fillDemo('dev', 'dev123')">
            <!-- 研发 -->
            <strong>dev</strong> / dev123 · {{ t('auth.roleDev') }}
          </button>
          <button type="button" class="demo-pill" @click="fillDemo('guest', 'guest123')">
            <!-- 访客 -->
            <strong>guest</strong> / guest123 · {{ t('auth.roleGuest') }}
          </button>
        </div>
      </div>
    </div>

    <BizLoginCaptchaDialog v-model="captchaDialogVisible" @verified="handleCaptchaVerified" />
  </div>
</template>

<style scoped>
.login-lang-bar {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
  margin-bottom: 4px;
}

.login-page {
  flex: 1;
  width: 100%;
  height: 100%;
  max-height: 100%;
  overflow-y: auto;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--cudx-login-bg);
  padding: 24px;
  transition: background 0.25s ease;
}

.login-card {
  width: 100%;
  max-width: 420px;
  background: var(--cudx-bg-surface);
  border-radius: var(--cudx-radius-dialog, 12px);
  padding: 32px 32px 28px;
  box-shadow: var(--cudx-shadow-card);
  border: 1px solid var(--cudx-border-color);
  transition: background-color var(--cudx-transition-fast, 150ms) ease, border-color var(--cudx-transition-fast, 150ms) ease;
}

.login-header {
  text-align: center;
  margin-bottom: 24px;
}

.login-logo-wrap {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 12px;
  margin-bottom: 8px;
}

.login-logo-img {
  height: 44px;
  width: auto;
  display: block;
  object-fit: contain;
}

.login-submit-btn {
  width: 100%;
  margin-top: 8px;
  border: none;
  border-radius: var(--cudx-radius-control, 6px);
  background: var(--cudx-interactive-primary);
  color: #ffffff;
  font-weight: 500;
  transition: background-color var(--cudx-transition-fast, 150ms) ease;
}

.login-submit-btn:hover,
.login-submit-btn:focus {
  background: var(--cudx-interactive-hover);
  color: #ffffff;
}

.login-title {
  margin: 0;
  font-size: 32px;
  line-height: 40px;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.login-subtitle {
  margin: 8px 0 0;
  font-size: 14px;
  color: var(--cudx-text-secondary);
  line-height: 22px;
}

.demo-box {
  margin-top: 22px;
  padding-top: 16px;
  border-top: 1px dashed var(--cudx-border-color);
}

.demo-title {
  font-size: 12px;
  color: var(--cudx-text-muted);
  margin-bottom: 8px;
}

.demo-accounts {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.demo-pill {
  text-align: left;
  padding: 7px 10px;
  border-radius: 8px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  color: var(--cudx-text-regular);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.demo-pill:hover {
  border-color: var(--cudx-accent-border);
  background: var(--cudx-accent-bg);
  color: var(--cudx-accent-text);
}
</style>
