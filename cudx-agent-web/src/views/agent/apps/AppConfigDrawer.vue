<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Check, Promotion } from '@element-plus/icons-vue'
import { agentAppApi, type AgentAppDetail } from '../../../api/agentApp'
import { modelApi, type ModelDefinition } from '../../../api/model'
import { kbApi, type KnowledgeBase } from '../../../api/kb'
import { promptApi, type PromptTemplateItem } from '../../../api/prompt'
import { integrationApi, type IntegrationEndpointSummary } from '../../../api/integration'
import { systemApi } from '../../../api/system'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import CudxDrawer from '../../../components/CudxDrawer.vue'

const emit = defineEmits<{
  (e: 'updated'): void
}>()

const visible = ref(false)
const loading = ref(false)
const saving = ref(false)
const publishing = ref(false)
const detail = ref<AgentAppDetail | null>(null)

const chatModels = ref<ModelDefinition[]>([])
const knowledgeBases = ref<KnowledgeBase[]>([])
const promptTemplates = ref<PromptTemplateItem[]>([])
const integrationEndpoints = ref<IntegrationEndpointSummary[]>([])
const allRoles = ref<Array<{ roleCode: string; roleName: string }>>([])

const draftForm = reactive({
  modelDefinitionId: '',
  promptVersionId: '',
  systemPromptOverride: '',
  kbIds: [] as string[],
  skillNamesText: '',
  toolCodes: [] as string[],
  memoryEnabled: true,
  webSearchEnabled: false,
  openingStatement: '',
  suggestedQuestionsText: '',
  grantedRoles: [] as string[]
})

async function open(appId: string) {
  visible.value = true
  loading.value = true
  try {
    const [appDetail, mList, kbList, pList, endpointList, roleList] = await Promise.all([
      agentAppApi.getDetail(appId),
      modelApi.listModels().catch(() => [] as ModelDefinition[]),
      kbApi.listKbs().catch(() => [] as KnowledgeBase[]),
      promptApi.listTemplates().catch(() => [] as PromptTemplateItem[]),
      integrationApi.listEnabledEndpoints().catch(() => [] as IntegrationEndpointSummary[]),
      systemApi.listRoles().catch(() => [] as any[])
    ])
    detail.value = appDetail
    chatModels.value = mList.filter((m) => m.model_type === 'CHAT' && m.enabled)
    knowledgeBases.value = kbList
    promptTemplates.value = pList.filter((p) => Boolean(p.publishedVersionId))
    integrationEndpoints.value = endpointList
    allRoles.value = (roleList || []).map((r: any) => ({
      roleCode: r.roleCode || r.role_code,
      roleName: r.roleName || r.role_name
    }))

    const d = appDetail.draft
    draftForm.modelDefinitionId = d.modelDefinitionId || ''
    draftForm.promptVersionId = d.promptVersionId || ''
    draftForm.systemPromptOverride = d.systemPromptOverride || ''
    draftForm.kbIds = d.kbIds || []
    draftForm.skillNamesText = (d.skillNames || []).join(', ')
    draftForm.toolCodes = d.toolCodes || []
    draftForm.memoryEnabled = d.memoryEnabled !== false
    draftForm.webSearchEnabled = Boolean(d.webSearchEnabled)
    draftForm.openingStatement = d.openingStatement || ''
    draftForm.suggestedQuestionsText = (d.suggestedQuestions || []).join('\n')
    draftForm.grantedRoles = appDetail.grantedRoles || []
  } catch (err: any) {
    showApiError(err, '加载 Agent 应用配置失败')
  } finally {
    loading.value = false
  }
}

async function handleSaveDraft() {
  if (!detail.value) return
  saving.value = true
  try {
    const skillNames = draftForm.skillNamesText
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean)
    const suggestedQuestions = draftForm.suggestedQuestionsText
      .split('\n')
      .map((s) => s.trim())
      .filter(Boolean)
    await agentAppApi.saveDraft(detail.value.id, {
      modelDefinitionId: draftForm.modelDefinitionId || null,
      promptVersionId: draftForm.promptVersionId || null,
      systemPromptOverride: draftForm.systemPromptOverride,
      kbIds: draftForm.kbIds,
      skillNames,
      toolCodes: draftForm.toolCodes,
      memoryEnabled: draftForm.memoryEnabled,
      webSearchEnabled: draftForm.webSearchEnabled,
      openingStatement: draftForm.openingStatement,
      suggestedQuestions
    })
    await agentAppApi.updateAssetGrants('AGENT', detail.value.id, draftForm.grantedRoles)
    ElMessage.success('草稿配置与角色授权已保存')
    emit('updated')
  } catch (err: any) {
    showApiError(err, '保存草稿失败')
  } finally {
    saving.value = false
  }
}

async function handlePublish() {
  if (!detail.value) return
  publishing.value = true
  try {
    await handleSaveDraft()
    const res = await agentAppApi.publishApp(detail.value.id)
    ElMessage.success(`已发布正式版本 v${res.versionNo}，工作台立即可用`)
    detail.value = await agentAppApi.getDetail(detail.value.id)
    emit('updated')
  } catch (err: any) {
    showApiError(err, '发布应用失败')
  } finally {
    publishing.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" :title="`配置 Agent：${detail?.name || ''}`" size="680px">
    <div v-loading="loading" class="drawer-body">
      <el-form :model="draftForm" label-width="115px">
        <el-divider content-position="left">模型与提示词</el-divider>
        <el-form-item label="绑定对话模型">
          <el-select v-model="draftForm.modelDefinitionId" clearable placeholder="留空自动使用租户默认模型" style="width: 100%">
            <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name} (${m.provider_name})`" :value="m.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="引用 Prompt 模板">
          <el-select v-model="draftForm.promptVersionId" clearable placeholder="可选，绑定 Prompt 工坊已发布版本" style="width: 100%">
            <el-option
              v-for="p in promptTemplates"
              :key="p.id"
              :label="`${p.name} (v${p.publishedVersionNo})`"
              :value="p.publishedVersionId || ''"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="系统提示词覆盖">
          <el-input
            v-model="draftForm.systemPromptOverride"
            type="textarea"
            :rows="5"
            placeholder="补充或覆盖该 Agent 的人设、回答规范与业务约束"
          />
        </el-form-item>

        <el-divider content-position="left">知识库、技能与记忆</el-divider>
        <el-form-item label="绑定知识库">
          <el-select v-model="draftForm.kbIds" multiple clearable placeholder="选择该 Agent 默认检索的知识库" style="width: 100%">
            <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用技能名称">
          <el-input v-model="draftForm.skillNamesText" placeholder="多个技能名用英文逗号分隔，留空则按角色授权自动加载" />
        </el-form-item>
        <el-form-item label="绑定业务接口工具">
          <el-select
            v-model="draftForm.toolCodes"
            multiple
            filterable
            clearable
            placeholder="选择允许该 Agent 调用的外部系统接口（来自外部接口集成中心）"
            style="width: 100%"
          >
            <el-option
              v-for="ep in integrationEndpoints"
              :key="ep.endpointCode"
              :label="`${ep.systemName} · ${ep.endpointName} (${ep.endpointCode})`"
              :value="ep.endpointCode"
            >
              <div style="display: flex; justify-content: space-between; align-items: center; gap: 8px">
                <span>{{ ep.systemName }} · {{ ep.endpointName }}</span>
                <el-tag size="small" type="info">{{ ep.httpMethod || ep.protocol }}</el-tag>
              </div>
            </el-option>
          </el-select>
        </el-form-item>
        <el-form-item label="增强能力">
          <el-checkbox v-model="draftForm.memoryEnabled">启用三级记忆（长期语义记忆 + 滚动摘要）</el-checkbox>
          <el-checkbox v-model="draftForm.webSearchEnabled">默认开启联网搜索</el-checkbox>
        </el-form-item>

        <el-divider content-position="left">工作台引导与访问授权</el-divider>
        <el-form-item label="开场白">
          <el-input v-model="draftForm.openingStatement" type="textarea" :rows="2" placeholder="用户切换到该 Agent 时的欢迎语" />
        </el-form-item>
        <el-form-item label="推荐问题">
          <el-input
            v-model="draftForm.suggestedQuestionsText"
            type="textarea"
            :rows="3"
            placeholder="每行一条推荐开场问题，用户点击即可发送"
          />
        </el-form-item>
        <el-form-item label="角色访问白名单">
          <el-select v-model="draftForm.grantedRoles" multiple clearable placeholder="留空按应用可见范围生效；配置后仅指定角色可见" style="width: 100%">
            <el-option v-for="r in allRoles" :key="r.roleCode" :label="`${r.roleName} (${r.roleCode})`" :value="r.roleCode" />
          </el-select>
        </el-form-item>
      </el-form>

      <el-divider content-position="left">已发布版本历史</el-divider>
      <el-table :data="detail?.versions || []" size="small" border>
        <el-table-column label="版本" width="90">
          <template #default="{ row }">
            <el-tag :type="row.id === detail?.publishedVersionId ? 'success' : 'info'" size="small">
              v{{ row.versionNo }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="知识库数" width="85">
          <template #default="{ row }">{{ (row.kbIds || []).length }}</template>
        </el-table-column>
        <el-table-column label="业务工具" width="85">
          <template #default="{ row }">{{ (row.toolCodes || []).length }}</template>
        </el-table-column>
        <el-table-column label="记忆" width="75">
          <template #default="{ row }">{{ row.memoryEnabled ? '开启' : '关闭' }}</template>
        </el-table-column>
        <el-table-column label="发布时间">
          <template #default="{ row }">{{ formatDateTime(row.publishedAt) }}</template>
        </el-table-column>
      </el-table>
    </div>

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button :icon="Check" :loading="saving" @click="handleSaveDraft">保存草稿</el-button>
      <el-button type="primary" :icon="Promotion" :loading="publishing" @click="handlePublish">保存并发布新版本</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.drawer-body {
  padding: 0 4px;
}
</style>
