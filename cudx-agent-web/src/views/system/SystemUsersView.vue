<script setup lang="ts">
import { useAuthStore } from '../../stores/auth'
import { registerDynamicRoutes } from '../../router'
import SystemAdminPanel from '../../components/SystemAdminPanel.vue'

const authStore = useAuthStore()

async function handleRbacChanged() {
  try {
    const profile = await authStore.fetchCurrentUser()
    registerDynamicRoutes(profile.menus || [])
    authStore.markRoutesLoaded(true)
  } catch {
    // ignore
  }
}
</script>

<template>
  <SystemAdminPanel section="users" @rbac-changed="handleRbacChanged" />
</template>
