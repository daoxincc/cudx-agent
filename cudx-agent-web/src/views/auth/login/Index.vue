<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { authApi } from '../../../api/auth'
import { setAccessToken, setRefreshToken } from '../../../utils/http'
import { useAuthStore } from '../../../stores/auth'
import { registerDynamicRoutes } from '../../../router'

const router = useRouter()
const authStore = useAuthStore()

const form = reactive({
  username: '',
  password: ''
})
const loading = ref(false)
const errorMsg = ref('')

async function handleLogin() {
  errorMsg.value = ''
  if (!form.username.trim() || !form.password) {
    errorMsg.value = '请输入用户名和密码'
    return
  }
  loading.value = true
  try {
    const result = await authApi.login(form.username.trim(), form.password)
    setAccessToken(result.accessToken)
    setRefreshToken(result.refreshToken || null)
    authStore.setUserSession(result.user)
    const firstPath = registerDynamicRoutes(result.user.menus || [])
    authStore.markRoutesLoaded(true)
    ElMessage.success(`欢迎回来，${result.user.nickname}`)
    await router.replace(firstPath)
  } catch (err: any) {
    errorMsg.value = err?.message || '登录失败，请检查账号或密码'
  } finally {
    loading.value = false
  }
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
      <div class="login-header">
        <div class="login-logo">CUDX</div>
        <h1 class="login-title">自主 Agent 工作台</h1>
        <p class="login-subtitle">请使用系统账号登录，系统将按角色权限自动隔离技能与功能范围</p>
      </div>

      <el-alert v-if="errorMsg" :title="errorMsg" type="error" show-icon :closable="false" style="margin-bottom: 16px" />

      <el-form :model="form" label-position="top" @submit.prevent="handleLogin">
        <el-form-item label="用户名">
          <el-input
            v-model="form.username"
            placeholder="请输入用户名（如 admin / dev / guest）"
            size="large"
            autocomplete="username"
            @keyup.enter="handleLogin"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="请输入密码"
            size="large"
            autocomplete="current-password"
            @keyup.enter="handleLogin"
          />
        </el-form-item>
        <el-button type="primary" size="large" :loading="loading" style="width: 100%; margin-top: 8px" @click="handleLogin">
          登录
        </el-button>
      </el-form>

      <div class="demo-box">
        <div class="demo-title">初始演示账号（点击快速填充）</div>
        <div class="demo-accounts">
          <button type="button" class="demo-pill" @click="fillDemo('admin', 'admin123')">
            <strong>admin</strong> / admin123 · 管理员
          </button>
          <button type="button" class="demo-pill" @click="fillDemo('dev', 'dev123')">
            <strong>dev</strong> / dev123 · 研发
          </button>
          <button type="button" class="demo-pill" @click="fillDemo('guest', 'guest123')">
            <strong>guest</strong> / guest123 · 访客
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  flex: 1;
  width: 100%;
  height: 100%;
  max-height: 100%;
  overflow-y: auto;
  display: flex;
  align-items: center;
  justify-content: center;
  background: radial-gradient(circle at top right, #e0f2fe 0%, #f8fafc 45%, #eef2ff 100%);
  padding: 24px;
}

.login-card {
  width: 100%;
  max-width: 420px;
  background: #ffffff;
  border-radius: 16px;
  padding: 36px 32px 28px;
  box-shadow: 0 20px 50px rgba(15, 23, 42, 0.08);
  border: 1px solid #e2e8f0;
}

.login-header {
  text-align: center;
  margin-bottom: 24px;
}

.login-logo {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 56px;
  height: 56px;
  border-radius: 14px;
  background: linear-gradient(135deg, #2563eb, #4f46e5);
  color: #ffffff;
  font-weight: 800;
  font-size: 16px;
  letter-spacing: 0.06em;
  margin-bottom: 12px;
}

.login-title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  color: #0f172a;
}

.login-subtitle {
  margin: 8px 0 0;
  font-size: 13px;
  color: #64748b;
  line-height: 1.5;
}

.demo-box {
  margin-top: 22px;
  padding-top: 16px;
  border-top: 1px dashed #e2e8f0;
}

.demo-title {
  font-size: 12px;
  color: #64748b;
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
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  color: #334155;
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.demo-pill:hover {
  border-color: #93c5fd;
  background: #eff6ff;
  color: #1d4ed8;
}
</style>
