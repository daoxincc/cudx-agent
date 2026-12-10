<script setup lang="ts">
import { onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { setUnauthorizedHandler } from './api/http'
import { useAuthStore } from './stores/auth'
import { resetDynamicRoutes } from './router'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()

onMounted(() => {
  setUnauthorizedHandler(() => {
    resetDynamicRoutes()
    authStore.clearSession()
    if (route.path !== '/login') {
      router.replace('/login')
    }
  })
})
</script>

<template>
  <div
    v-if="authStore.isRestoringSession && route.path !== '/login'"
    class="auth-restoring-mask"
    v-loading="true"
    element-loading-text="正在加载工作台..."
    element-loading-background="#f0f2f5"
  />
  <router-view v-else />
</template>

<style scoped>
.auth-restoring-mask {
  flex: 1;
  width: 100%;
  height: 100%;
  max-height: 100vh;
  overflow: hidden;
  background: #f0f2f5;
}
</style>
