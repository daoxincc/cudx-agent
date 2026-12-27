<script setup lang="ts">
import { computed } from 'vue'
import { useAuthStore } from '@/stores/auth'
import { useTabsStore } from '@/stores/tabs'

const authStore = useAuthStore()
const tabsStore = useTabsStore()
const viewKey = computed(() => authStore.currentUser?.activeOrgId || 'default')
</script>

<template>
  <main class="app-main">
    <router-view v-slot="{ Component, route }">
      <transition name="fade-transform" mode="out-in">
        <keep-alive :include="tabsStore.cachedViews" :max="15">
          <component
            :is="Component"
            v-if="Component && !tabsStore.isRefreshing(route.path)"
            :key="`${viewKey}-${route.path}-${tabsStore.getRefreshSeed(route.path)}`"
          />
        </keep-alive>
      </transition>
    </router-view>
  </main>
</template>

<style scoped>
.app-main {
  flex: 1;
  min-height: 0;
  max-height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.app-main > :deep(*) {
  flex: 1;
  min-height: 0;
  height: 100%;
  max-height: 100%;
}

.fade-transform-enter-active {
  transition: opacity 0.18s ease, transform 0.18s ease;
}

.fade-transform-leave-active {
  transition: opacity 0.12s ease, transform 0.12s ease;
}

.fade-transform-enter-from {
  opacity: 0;
  transform: translateX(-10px);
}

.fade-transform-leave-to {
  opacity: 0;
  transform: translateX(10px);
}
</style>
