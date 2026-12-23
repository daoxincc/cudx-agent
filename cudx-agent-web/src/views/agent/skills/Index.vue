<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import { Key, Refresh } from '@element-plus/icons-vue'
import { skillsApi, type SkillSummary } from '@/api/skills'
import { showApiError } from '@/utils/http'
import { useAuthStore } from '@/stores/auth'
import { useChatDrawerStore } from '@/stores/chatDrawer'
import AuthPermission from '@/components/AuthPermission.vue'
import CudxPage from '@/components/CudxPage.vue'
import DetailDrawer from './DetailDrawer.vue'
import SkillCatalogTab from './SkillCatalogTab.vue'

defineOptions({ name: 'AgentSkillsView' })

const router = useRouter()
const authStore = useAuthStore()
const chatDrawerStore = useChatDrawerStore()
const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)

const currentUser = computed(() => authStore.currentUser)

const loading = shallowRef(false)
const authorizedSkills = ref<SkillSummary[]>([])

async function refreshAuthorizedSkills() {
  loading.value = true
  try {
    authorizedSkills.value = await skillsApi.listAuthorizedSkills()
  } catch (err: unknown) {
    showApiError(err, '加载已授权技能失败')
  } finally {
    loading.value = false
  }
}

function handleUseSkillInChat(name: string) {
  chatDrawerStore.open({ skill: name })
}

function handleGoGrant() {
  void router.push('/system/roles')
}

onMounted(refreshAuthorizedSkills)
</script>

<template>
  <CudxPage title="技能中心">
    <template v-if="currentUser" #subtitle>
      当前账号（{{ currentUser.nickname }} · {{ currentUser.roles.join(', ') }}）仅可见并使用已获授权的技能；未授权技能在对话与工具调用中均严格隔离。
    </template>
    <template #actions>
      <AuthPermission :perm="['menu:system:roles', 'sys:skill:grant']">
        <el-button type="primary" plain :icon="Key" @click="handleGoGrant">
          前往角色授权
        </el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="loading" @click="refreshAuthorizedSkills">刷新</el-button>
    </template>

    <SkillCatalogTab
      :skills="authorizedSkills"
      :loading="loading"
      @view-detail="(name) => detailDrawerRef?.open(name)"
      @use-in-chat="handleUseSkillInChat"
      @go-grant="handleGoGrant"
    />

    <DetailDrawer ref="detailDrawerRef" @use-in-chat="handleUseSkillInChat" />
  </CudxPage>
</template>
