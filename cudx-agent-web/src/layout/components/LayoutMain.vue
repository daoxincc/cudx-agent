<script setup lang="ts">
import { computed } from 'vue'
import { useAuthStore } from '../../stores/auth'

const authStore = useAuthStore()
const viewKey = computed(() => authStore.currentUser?.activeOrgId || 'default')
</script>

<template>
  <main class="app-main">
    <router-view v-slot="{ Component, route }">
      <transition name="fade-transform" mode="out-in">
        <div v-if="Component" :key="`${viewKey}-${route.path}`" class="app-main-view">
          <component :is="Component" />
        </div>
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

.app-main-view {
  flex: 1;
  min-height: 0;
  height: 100%;
  max-height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  will-change: opacity, transform;
}

.fade-transform-enter-active {
  transition: opacity 0.22s ease, transform 0.22s ease;
}

.fade-transform-leave-active {
  transition: opacity 0.16s ease, transform 0.16s ease;
}

.fade-transform-enter-from {
  opacity: 0;
  transform: translateX(-16px);
}

.fade-transform-leave-to {
  opacity: 0;
  transform: translateX(16px);
}
</style>
