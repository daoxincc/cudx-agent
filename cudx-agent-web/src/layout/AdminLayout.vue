<script setup lang="ts">
import { computed, ref } from 'vue'
import { useAuthStore } from '@/stores/auth'
import LayoutSidebar from './components/LayoutSidebar.vue'
import LayoutHeader from './components/LayoutHeader.vue'
import LayoutTabsBar from './components/LayoutTabsBar.vue'
import LayoutMain from './components/LayoutMain.vue'
import BizChatFloat from '@/components/BizChatFloat.vue'

const authStore = useAuthStore()
const currentUser = computed(() => authStore.currentUser)
const sidebarCollapsed = ref(false)
</script>

<template>
  <div v-if="currentUser" class="app-wrapper">
    <LayoutSidebar :collapsed="sidebarCollapsed" />

    <div class="main-container">
      <LayoutHeader :collapsed="sidebarCollapsed" @toggle-collapse="sidebarCollapsed = !sidebarCollapsed" />
      <LayoutTabsBar />
      <LayoutMain />
    </div>

    <BizChatFloat />
  </div>
</template>

<style scoped>
.app-wrapper {
  flex: 1;
  display: flex;
  width: 100%;
  height: 100%;
  max-height: 100%;
  min-height: 0;
  overflow: hidden;
  font-family: system-ui, -apple-system, sans-serif;
}

.main-container {
  flex: 1;
  min-width: 0;
  min-height: 0;
  height: 100%;
  max-height: 100%;
  display: flex;
  flex-direction: column;
  background-color: var(--cudx-bg-canvas);
  overflow: hidden;
  transition: background-color 0.2s ease;
}
</style>
