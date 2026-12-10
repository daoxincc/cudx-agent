<script setup lang="ts">
import { useAuthStore } from '../../stores/auth'
import { registerDynamicRoutes } from '../../router'
import MenuManagementPanel from '../../components/MenuManagementPanel.vue'

const authStore = useAuthStore()

async function handleMenusChanged() {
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
  <MenuManagementPanel @menus-changed="handleMenusChanged" />
</template>
