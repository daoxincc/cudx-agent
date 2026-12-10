<script setup lang="ts">
import { useRouter } from 'vue-router'
import type { UserProfile } from '../../api/auth'
import { useAuthStore } from '../../stores/auth'
import { registerDynamicRoutes } from '../../router'
import LoginView from '../../components/LoginView.vue'

const router = useRouter()
const authStore = useAuthStore()

async function handleLoggedIn(user: UserProfile) {
  authStore.setUserSession(user)
  const firstPath = registerDynamicRoutes(user.menus || [])
  authStore.markRoutesLoaded(true)
  await router.replace(firstPath)
}
</script>

<template>
  <LoginView @logged-in="handleLoggedIn" />
</template>
