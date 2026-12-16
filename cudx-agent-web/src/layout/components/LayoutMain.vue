<script setup lang="ts">
import { computed } from 'vue'
import { useAuthStore } from '../../stores/auth'

const authStore = useAuthStore()
const viewKey = computed(() => authStore.currentUser?.activeOrgId || 'default')
</script>

<template>
  <main class="app-main">
    <router-view :key="viewKey" />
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
</style>
