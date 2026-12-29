<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { Check, Promotion } from '@element-plus/icons-vue'
import { agentAppApi, type AgentAppDetail } from '@/api/agentApp'
import { modelApi, type ModelDefinition } from '@/api/model'
import { kbApi, type KnowledgeBase } from '@/api/kb'
import { promptApi, type PromptTemplateItem } from '@/api/prompt'
import { integrationApi, type IntegrationEndpointSummary } from '@/api/integration'
import { systemApi } from '@/api/system'
import { showApiError } from '@/utils/http'
import { withFallback } from '@/utils/errorLog'
import { formatDateTime } from '@/utils/date'
import CudxDrawer from '@/components/CudxDrawer.vue'

const emit = defineEmits<{
  (e: 'updated'): void
}>()

const { t } = useI18n()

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
  temperature: undefined as number | undefined,
  topP: undefined as number | undefined,
  contextMaxMessages: undefined as number | undefined,
  contextMaxChars: undefined as number | undefined,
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
      withFallback(modelApi.listModels(), [] as ModelDefinition[], 'AppConfigDrawer.listModels'),
      withFallback(kbApi.listKbs(), [] as KnowledgeBase[], 'AppConfigDrawer.listKbs'),
      withFallback(promptApi.listTemplates(), [] as PromptTemplateItem[], 'AppConfigDrawer.listTemplates'),
      withFallback(
        integrationApi.listEnabledEndpoints(),
        [] as IntegrationEndpointSummary[],
        'AppConfigDrawer.listEnabledEndpoints'
      ),
      withFallback(systemApi.listRoles(), [] as any[], 'AppConfigDrawer.listRoles')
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
    draftForm.temperature = d.temperature !== null && d.temperature !== undefined ? Number(d.temperature) : undefined
    draftForm.topP = d.topP !== null && d.topP !== undefined ? Number(d.topP) : undefined
    draftForm.contextMaxMessages =
      d.contextMaxMessages !== null && d.contextMaxMessages !== undefined ? Number(d.contextMaxMessages) : undefined
    draftForm.contextMaxChars =
      d.contextMaxChars !== null && d.contextMaxChars !== undefined ? Number(d.contextMaxChars) : undefined
    draftForm.openingStatement = d.openingStatement || ''
    draftForm.suggestedQuestionsText = (d.suggestedQuestions || []).join('\n')
    draftForm.grantedRoles = appDetail.grantedRoles || []
  } catch (err: any) {
    // 加载 Agent 应用配置失败
    showApiError(err, t('agent.apps.loadConfigFailed'))
  } finally {
    loading.value = false
  }
}

async function handleSaveDraft(): Promise<boolean> {
  if (!detail.value) return false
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
      temperature: draftForm.temperature ?? null,
      topP: draftForm.topP ?? null,
      contextMaxMessages: draftForm.contextMaxMessages ?? null,
      contextMaxChars: draftForm.contextMaxChars ?? null,
      openingStatement: draftForm.openingStatement,
      suggestedQuestions
    })
    await agentAppApi.updateAssetGrants('AGENT', detail.value.id, draftForm.grantedRoles)
    // 草稿配置与角色授权已保存
    ElMessage.success(t('agent.apps.draftSavedSuccess'))
    emit('updated')
    return true
  } catch (err: any) {
    // 保存草稿失败
    showApiError(err, t('agent.apps.saveDraftFailed'))
    return false
  } finally {
    saving.value = false
  }
}

async function handlePublish() {
  if (!detail.value) return
  publishing.value = true
  try {
    const saved = await handleSaveDraft()
    if (!saved) {
      return
    }
    const res = await agentAppApi.publishApp(detail.value.id)
    // 已发布正式版本 v{version}，工作台立即可用
    ElMessage.success(t('agent.apps.publishedSuccess', { version: res.versionNo }))
    detail.value = await agentAppApi.getDetail(detail.value.id)
    emit('updated')
  } catch (err: any) {
    // 发布应用失败
    showApiError(err, t('agent.apps.publishFailed'))
  } finally {
    publishing.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 配置 Agent：{name} -->
  <CudxDrawer v-model="visible" :title="t('agent.apps.drawerTitle', { name: detail?.name || '' })" size="760px">
    <div v-loading="loading" class="drawer-body">
      <el-form :model="draftForm" label-width="156px">
        <!-- 模型与提示词 -->
        <el-divider content-position="left">{{ t('agent.apps.sectionModelPrompt') }}</el-divider>
        <!-- 绑定对话模型 -->
        <el-form-item :label="t('agent.apps.bindChatModel')">
          <!-- 留空自动使用租户默认模型 -->
          <el-select v-model="draftForm.modelDefinitionId" clearable :placeholder="t('agent.apps.bindChatModelPlaceholder')" style="width: 100%">
            <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name} (${m.provider_name})`" :value="m.id" />
          </el-select>
        </el-form-item>
        <!-- 引用 Prompt 模板 -->
        <el-form-item :label="t('agent.apps.refPromptTemplate')">
          <!-- 可选，绑定 Prompt 工坊已发布版本 -->
          <el-select v-model="draftForm.promptVersionId" clearable :placeholder="t('agent.apps.refPromptTemplatePlaceholder')" style="width: 100%">
            <el-option
              v-for="p in promptTemplates"
              :key="p.id"
              :label="`${p.name} (v${p.publishedVersionNo})`"
              :value="p.publishedVersionId || ''"
            />
          </el-select>
        </el-form-item>
        <!-- 系统提示词覆盖 -->
        <el-form-item :label="t('agent.apps.systemPromptOverride')">
          <!-- 补充或覆盖该 Agent 的人设、回答规范与业务约束 -->
          <el-input
            v-model="draftForm.systemPromptOverride"
            type="textarea"
            :rows="5"
            :placeholder="t('agent.apps.systemPromptOverridePlaceholder')"
          />
        </el-form-item>

        <!-- 推理与上下文参数 -->
        <el-divider content-position="left">{{ t('agent.apps.sectionInferenceContext') }}</el-divider>
        <el-row :gutter="16">
          <el-col :span="12">
            <!-- 采样温度 (Temperature) / 留空跟随默认（0~2） -->
            <el-form-item :label="t('agent.apps.temperatureLabel')">
              <el-input-number
                v-model="draftForm.temperature"
                :min="0"
                :max="2"
                :step="0.1"
                :precision="2"
                :value-on-clear="null"
                :placeholder="t('agent.apps.temperaturePlaceholder')"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <!-- 核采样 (Top-P) / 留空跟随默认（0~1） -->
            <el-form-item :label="t('agent.apps.topPLabel')">
              <el-input-number
                v-model="draftForm.topP"
                :min="0.05"
                :max="1"
                :step="0.05"
                :precision="2"
                :value-on-clear="null"
                :placeholder="t('agent.apps.topPPlaceholder')"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="16">
          <el-col :span="12">
            <!-- 历史保留消息数 / 留空默认 20 条 -->
            <el-form-item :label="t('agent.apps.contextMaxMessagesLabel')">
              <el-input-number
                v-model="draftForm.contextMaxMessages"
                :min="0"
                :max="200"
                :step="2"
                :value-on-clear="null"
                :placeholder="t('agent.apps.contextMaxMessagesPlaceholder')"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <!-- 历史上下文字符上限 / 留空默认 24000 字符 -->
            <el-form-item :label="t('agent.apps.contextMaxCharsLabel')">
              <el-input-number
                v-model="draftForm.contextMaxChars"
                :min="1000"
                :max="200000"
                :step="2000"
                :value-on-clear="null"
                :placeholder="t('agent.apps.contextMaxCharsPlaceholder')"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <!-- 知识库、技能与记忆 -->
        <el-divider content-position="left">{{ t('agent.apps.sectionKbSkillMemory') }}</el-divider>
        <!-- 绑定知识库 -->
        <el-form-item :label="t('agent.apps.bindKb')">
          <!-- 选择该 Agent 默认检索的知识库 -->
          <el-select v-model="draftForm.kbIds" multiple clearable :placeholder="t('agent.apps.bindKbPlaceholder')" style="width: 100%">
            <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
          </el-select>
        </el-form-item>
        <!-- 启用技能名称 -->
        <el-form-item :label="t('agent.apps.enabledSkillNames')">
          <!-- 多个技能名用英文逗号分隔，留空则按角色授权自动加载 -->
          <el-input v-model="draftForm.skillNamesText" :placeholder="t('agent.apps.enabledSkillNamesPlaceholder')" />
        </el-form-item>
        <!-- 绑定业务接口工具 -->
        <el-form-item :label="t('agent.apps.bindBizTools')">
          <!-- 选择允许该 Agent 调用的外部系统接口（来自外部接口集成中心） -->
          <el-select
            v-model="draftForm.toolCodes"
            multiple
            filterable
            clearable
            :placeholder="t('agent.apps.bindBizToolsPlaceholder')"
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
        <!-- 增强能力 -->
        <el-form-item :label="t('agent.apps.enhancedCapabilities')">
          <!-- 启用三级记忆（长期语义记忆 + 滚动摘要） -->
          <el-checkbox v-model="draftForm.memoryEnabled">{{ t('agent.apps.enableMemoryLabel') }}</el-checkbox>
          <!-- 默认开启联网搜索 -->
          <el-checkbox v-model="draftForm.webSearchEnabled">{{ t('agent.apps.enableWebSearchLabel') }}</el-checkbox>
        </el-form-item>

        <!-- 工作台引导与访问授权 -->
        <el-divider content-position="left">{{ t('agent.apps.sectionGuideAuth') }}</el-divider>
        <!-- 开场白 -->
        <el-form-item :label="t('agent.apps.openingStatement')">
          <!-- 用户切换到该 Agent 时的欢迎语 -->
          <el-input v-model="draftForm.openingStatement" type="textarea" :rows="2" :placeholder="t('agent.apps.openingStatementPlaceholder')" />
        </el-form-item>
        <!-- 推荐问题 -->
        <el-form-item :label="t('agent.apps.suggestedQuestions')">
          <!-- 每行一条推荐开场问题，用户点击即可发送 -->
          <el-input
            v-model="draftForm.suggestedQuestionsText"
            type="textarea"
            :rows="3"
            :placeholder="t('agent.apps.suggestedQuestionsPlaceholder')"
          />
        </el-form-item>
        <!-- 角色访问白名单 -->
        <el-form-item :label="t('agent.apps.roleWhitelist')">
          <!-- 留空按应用可见范围生效；配置后仅指定角色可见 -->
          <el-select v-model="draftForm.grantedRoles" multiple clearable :placeholder="t('agent.apps.roleWhitelistPlaceholder')" style="width: 100%">
            <el-option v-for="r in allRoles" :key="r.roleCode" :label="`${r.roleName} (${r.roleCode})`" :value="r.roleCode" />
          </el-select>
        </el-form-item>
      </el-form>

      <!-- 已发布版本历史 -->
      <el-divider content-position="left">{{ t('agent.apps.sectionVersionHistory') }}</el-divider>
      <el-table :data="detail?.versions || []" size="small" border>
        <!-- 版本 -->
        <el-table-column :label="t('agent.apps.colVersion')" width="90">
          <template #default="{ row }">
            <el-tag :type="row.id === detail?.publishedVersionId ? 'success' : 'info'" size="small">
              v{{ row.versionNo }}
            </el-tag>
          </template>
        </el-table-column>
        <!-- 知识库数 -->
        <el-table-column :label="t('agent.apps.colKbCount')" width="85">
          <template #default="{ row }">{{ (row.kbIds || []).length }}</template>
        </el-table-column>
        <!-- 业务工具 -->
        <el-table-column :label="t('agent.apps.colBizTools')" width="85">
          <template #default="{ row }">{{ (row.toolCodes || []).length }}</template>
        </el-table-column>
        <!-- 记忆 -->
        <el-table-column :label="t('agent.apps.colMemory')" width="75">
          <!-- 开启 / 关闭 -->
          <template #default="{ row }">{{ row.memoryEnabled ? t('agent.apps.memoryOn') : t('agent.apps.memoryOff') }}</template>
        </el-table-column>
        <!-- 发布时间 -->
        <el-table-column :label="t('agent.apps.colPublishedAt')">
          <template #default="{ row }">{{ formatDateTime(row.publishedAt) }}</template>
        </el-table-column>
      </el-table>
    </div>

    <template #footer>
      <!-- 关闭 -->
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
      <!-- 保存草稿 -->
      <el-button :icon="Check" :loading="saving" @click="handleSaveDraft">{{ t('agent.apps.saveDraft') }}</el-button>
      <!-- 保存并发布新版本 -->
      <el-button type="primary" :icon="Promotion" :loading="publishing" @click="handlePublish">{{ t('agent.apps.saveAndPublish') }}</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.drawer-body {
  padding: 0 4px;
}
</style>
