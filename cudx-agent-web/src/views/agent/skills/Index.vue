<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ChatDotRound, Key, Refresh, View } from '@element-plus/icons-vue'
import { skillsApi, type SkillSummary } from '../../../api/skills'
import { showApiError } from '../../../api/errorHandler'
import { useAuthStore } from '../../../stores/auth'
import { useChatDrawerStore } from '../../../stores/chatDrawer'
import AuthPermission from '../../../components/AuthPermission.vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import DetailDrawer from './DetailDrawer.vue'

defineOptions({ name: 'AgentSkillsView' })

const router = useRouter()
const authStore = useAuthStore()
const chatDrawerStore = useChatDrawerStore()
const detailDrawerRef = ref<InstanceType<typeof DetailDrawer> | null>(null)

const currentUser = computed(() => authStore.currentUser)
const canManageSkillAssets = computed(() => authStore.hasPermission('sys:skill:grant'))

const loading = ref(false)
const authorizedSkills = ref<SkillSummary[]>([])
const availablePrompts = ref<any[]>([])
const mcpServers = ref<any[]>([])

async function refreshAuthorizedAssets() {
  loading.value = true
  try {
    const [skills, prompts, mcps] = await Promise.all([
      skillsApi.listAuthorizedSkills(),
      skillsApi.listPrompts(),
      canManageSkillAssets.value ? skillsApi.listMcpServers() : Promise.resolve([])
    ])
    authorizedSkills.value = skills
    availablePrompts.value = prompts
    mcpServers.value = mcps
  } catch (err) {
    showApiError(err, '加载技能与扩展资产失败')
  } finally {
    loading.value = false
  }
}

function handleUseSkillInChat(name: string) {
  chatDrawerStore.open({ skill: name })
}

onMounted(refreshAuthorizedAssets)
</script>

<template>
  <CudxPage scrollable title="技能中心">
    <template v-if="currentUser" #subtitle>
      当前账号（{{ currentUser.nickname }} · {{ currentUser.roles.join(', ') }}）仅可见并使用已获授权的技能；未授权技能在对话与工具调用中均严格隔离。
    </template>
    <template #actions>
      <AuthPermission :perm="['menu:system:roles', 'sys:skill:grant']">
        <el-button type="primary" plain :icon="Key" @click="router.push('/system/roles')">
          前往角色授权
        </el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="loading" @click="refreshAuthorizedAssets">刷新</el-button>
    </template>

    <section class="asset-section">
      <h3>当前账号已授权技能（{{ authorizedSkills.length }}）</h3>
      <CudxTable
        :data="authorizedSkills"
        :loading="loading"
        :pagination="false"
        :show-search-actions="false"
        height="auto"
        empty-text="当前账号所属角色暂未获授权任何技能，请联系管理员在系统管理中赋权"
      >
        <el-table-column prop="name" label="技能名称" width="220" />
        <el-table-column prop="description" label="能力描述" />
        <el-table-column label="操作" width="220">
          <template #default="{ row }">
            <el-button size="small" type="primary" link :icon="View" @click="detailDrawerRef?.open(row.name)">
              查看规范
            </el-button>
            <el-button size="small" type="success" link :icon="ChatDotRound" @click="handleUseSkillInChat(row.name)">
              对话中使用
            </el-button>
          </template>
        </el-table-column>
      </CudxTable>
    </section>

    <section v-if="availablePrompts.length > 0" class="asset-section">
      <h3>Prompt 模板（{{ availablePrompts.length }}）</h3>
      <CudxTable
        :data="availablePrompts"
        :loading="loading"
        :pagination="false"
        :show-search-actions="false"
        height="auto"
      >
        <el-table-column prop="promptKey" label="Prompt Key" width="220" />
        <el-table-column prop="description" label="描述" />
        <el-table-column prop="latestVersion" label="最新版本" width="120" />
      </CudxTable>
    </section>

    <AuthPermission perm="sys:skill:grant">
      <section v-if="mcpServers.length > 0" class="asset-section">
        <h3>扩展工具服务（{{ mcpServers.length }}）</h3>
        <CudxTable
          :data="mcpServers"
          :loading="loading"
          :pagination="false"
          :show-search-actions="false"
          height="auto"
        >
          <el-table-column prop="name" label="名称" width="220" />
          <el-table-column prop="protocol" label="协议" width="140" />
          <el-table-column prop="description" label="描述" />
          <el-table-column prop="version" label="版本" width="110" />
        </CudxTable>
      </section>
    </AuthPermission>

    <DetailDrawer ref="detailDrawerRef" />
  </CudxPage>
</template>

<style scoped>
.asset-section {
  flex-shrink: 0;
  margin-bottom: 16px;
}

.asset-section h3 {
  margin: 0 0 10px;
}
</style>
