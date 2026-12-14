<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { skillsApi, type SkillDetail, type SkillSummary } from '../../../api/skills'
import { showApiError } from '../../../api/http'
import { useAuthStore } from '../../../stores/auth'

const router = useRouter()
const authStore = useAuthStore()

const currentUser = computed(() => authStore.currentUser)
const isCurrentUserAdmin = computed(() => authStore.isAdmin)

const authorizedSkills = ref<SkillSummary[]>([])
const availablePrompts = ref<any[]>([])
const mcpServers = ref<any[]>([])

const skillDrawerVisible = ref(false)
const skillDrawerLoading = ref(false)
const activeSkillDetail = ref<SkillDetail | null>(null)

async function refreshAuthorizedAssets() {
  const [skills, prompts, mcps] = await Promise.all([
    skillsApi.listAuthorizedSkills().catch(() => []),
    skillsApi.listPrompts().catch(() => []),
    isCurrentUserAdmin.value ? skillsApi.listMcpServers().catch(() => []) : Promise.resolve([])
  ])
  authorizedSkills.value = skills
  availablePrompts.value = prompts
  mcpServers.value = mcps
}

async function handleViewSkillDetail(name: string) {
  skillDrawerVisible.value = true
  skillDrawerLoading.value = true
  activeSkillDetail.value = null
  try {
    activeSkillDetail.value = await skillsApi.getSkillDetail(name)
  } catch (err: any) {
    showApiError(err, '读取技能详情失败')
  } finally {
    skillDrawerLoading.value = false
  }
}

function handleUseSkillInChat(name: string) {
  router.push({ path: '/chat', query: { skill: name } })
}

onMounted(refreshAuthorizedAssets)
</script>

<template>
  <main class="models-main">
    <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px">
      <div>
        <h2 style="margin: 0">技能中心</h2>
        <div v-if="currentUser" style="font-size: 13px; color: #64748b; margin-top: 4px">
          当前账号（{{ currentUser.nickname }} · {{ currentUser.roles.join(', ') }}）仅可见并使用已获授权的技能；未授权技能在对话与工具调用中均严格隔离。
        </div>
      </div>
      <div style="display: flex; align-items: center; gap: 8px">
        <AuthPermission :perm="['menu:system:roles', 'sys:skill:grant']">
          <el-button type="primary" plain @click="router.push('/system/roles')">
            前往角色授权
          </el-button>
        </AuthPermission>
        <el-button @click="refreshAuthorizedAssets">刷新</el-button>
      </div>
    </div>

    <h3>当前账号已授权技能（{{ authorizedSkills.length }}）</h3>
    <el-table :data="authorizedSkills" border style="margin-bottom: 24px" empty-text="当前账号所属角色暂未获授权任何技能，请联系管理员在系统管理中赋权">
      <el-table-column prop="name" label="技能名称" width="220" />
      <el-table-column prop="description" label="能力描述" />
      <el-table-column label="操作" width="200">
        <template #default="{ row }">
          <el-button size="small" type="primary" link @click="handleViewSkillDetail(row.name)">查看规范</el-button>
          <el-button size="small" type="success" link @click="handleUseSkillInChat(row.name)">对话中使用</el-button>
        </template>
      </el-table-column>
    </el-table>

    <template v-if="availablePrompts.length > 0">
      <h3>Prompt 模板（{{ availablePrompts.length }}）</h3>
      <el-table :data="availablePrompts" border style="margin-bottom: 24px">
        <el-table-column prop="promptKey" label="Prompt Key" width="220" />
        <el-table-column prop="description" label="描述" />
        <el-table-column prop="latestVersion" label="最新版本" width="120" />
      </el-table>
    </template>

    <template v-if="isCurrentUserAdmin && mcpServers.length > 0">
      <h3>扩展工具服务（{{ mcpServers.length }}）</h3>
      <el-table :data="mcpServers" border>
        <el-table-column prop="name" label="名称" width="220" />
        <el-table-column prop="protocol" label="协议" width="140" />
        <el-table-column prop="description" label="描述" />
        <el-table-column prop="version" label="版本" width="110" />
      </el-table>
    </template>

    <el-drawer v-model="skillDrawerVisible" :title="activeSkillDetail ? `技能详情: ${activeSkillDetail.name}` : '技能详情'" size="50%">
      <div v-if="skillDrawerLoading" style="color: #64748b">正在加载技能规范...</div>
      <template v-else-if="activeSkillDetail">
        <div v-if="activeSkillDetail.resourceFiles.length > 0" style="margin-bottom: 12px">
          <strong>附带资源文件：</strong>
          <span v-for="f in activeSkillDetail.resourceFiles" :key="f" class="score-pill" style="margin-right: 6px">{{ f }}</span>
        </div>
        <pre class="skill-md-preview">{{ activeSkillDetail.skillMdContent }}</pre>
      </template>
    </el-drawer>
  </main>
</template>

<style scoped>
.models-main { flex: 1; min-height: 0; max-height: calc(100% - 32px); margin: 16px; padding: 20px 24px; background: #ffffff; border-radius: 4px; box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06); display: flex; flex-direction: column; overflow-y: auto; overflow-x: hidden; }
.score-pill { padding: 2px 7px; border-radius: 999px; font-size: 11.5px; background: #f1f5f9; color: #475569; }
.skill-md-preview { margin: 0; padding: 14px; border-radius: 8px; background: #f8fafc; border: 1px solid #e2e8f0; white-space: pre-wrap; word-break: break-word; font-size: 13px; line-height: 1.65; color: #1e293b; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
</style>
