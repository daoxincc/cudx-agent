<script setup lang="ts">
import { onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { setUnauthorizedHandler } from './utils/http'
import { useAuthStore } from './stores/auth'
import { resetDynamicRoutes } from './router'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()

const elMessageConfig = {
  max: 3,
  grouping: true
}

const elButtonConfig = {
  autoInsertSpace: false
}

onMounted(() => {
  setUnauthorizedHandler(() => {
    authStore.clearSession()
    if (route.path !== '/login') {
      void router.replace('/login').finally(() => {
        resetDynamicRoutes()
      })
    } else {
      resetDynamicRoutes()
    }
  })
})
</script>

<template>
  <el-config-provider :locale="zhCn" size="default" :message="elMessageConfig" :button="elButtonConfig">
    <div
      v-if="authStore.isRestoringSession && route.path !== '/login'"
      class="auth-restoring-mask"
      v-loading="true"
      element-loading-text="正在加载工作台..."
      element-loading-background="#f0f2f5"
    />
    <router-view v-else />
  </el-config-provider>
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
