<script setup lang="ts">
import { onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { setUnauthorizedHandler } from './utils/http'
import { useAuthStore } from './stores/auth'
import { useLocaleStore } from './stores/locale'
import { useThemeStore } from './stores/theme'
import { resetDynamicRoutes } from './router'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const localeStore = useLocaleStore()
const themeStore = useThemeStore()
const { t } = useI18n()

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
  <el-config-provider
    :locale="localeStore.elementLocale"
    size="default"
    :message="elMessageConfig"
    :button="elButtonConfig"
  >
    <!-- 正在加载工作台... -->
    <div
      v-if="authStore.isRestoringSession && route.path !== '/login'"
      class="auth-restoring-mask"
      v-loading="true"
      :element-loading-text="t('common.loadingWorkspace')"
      :element-loading-background="themeStore.isDark ? '#0b1120' : '#f0f2f5'"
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
  background: var(--cudx-bg-canvas);
}
</style>
