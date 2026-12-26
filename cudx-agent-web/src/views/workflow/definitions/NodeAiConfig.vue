<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { WorkflowNodeType } from '@/api/workflow'
import type { ModelDefinition } from '@/api/model'
import type { PromptTemplateItem } from '@/api/prompt'
import type { AgentAppItem } from '@/api/agentApp'

const props = defineProps<{
  nodeType: WorkflowNodeType
  config: Record<string, any>
  chatModels: ModelDefinition[]
  promptTemplates: PromptTemplateItem[]
  publishedAgentApps: AgentAppItem[]
}>()

const { t } = useI18n()

// {{start.字段}}
const fieldExprExample = computed(() => t('workflow.nodeConfig.ai.fieldExprExample'))

const activeLlmPromptTemplate = computed(() => {
  const code = props.config?.promptCode
  if (!code) return null
  return props.promptTemplates.find((p) => p.code === code) || null
})

const selectedLlmPromptSource = computed<'TEMPLATE' | 'CUSTOM'>({
  get() {
    const cfg = props.config
    if (!cfg) return 'CUSTOM'
    return cfg.promptSource === 'TEMPLATE' || (!cfg.promptSource && Boolean(cfg.promptCode))
      ? 'TEMPLATE'
      : 'CUSTOM'
  },
  set(val) {
    props.config.promptSource = val
    if (!props.config.promptVariables || typeof props.config.promptVariables !== 'object') {
      props.config.promptVariables = {}
    }
  }
})

function handleLlmPromptTemplateChange(code: string) {
  props.config.promptSource = 'TEMPLATE'
  props.config.promptCode = code || ''
  if (!props.config.promptVariables || typeof props.config.promptVariables !== 'object') {
    props.config.promptVariables = {}
  }
  const tpl = props.promptTemplates.find((p) => p.code === code)
  if (tpl?.publishedVariables) {
    for (const v of tpl.publishedVariables) {
      if (!(v in props.config.promptVariables)) {
        props.config.promptVariables[v] = ''
      }
    }
  }
}

function handleAgentAppSelect(appId: string) {
  const app = props.publishedAgentApps.find((a) => a.id === appId)
  props.config.agentAppId = appId || ''
  props.config.agentAppCode = app?.appCode || ''
  props.config.agentAppName = app?.name || ''
}
</script>

<template>
  <!-- AI 知识检索 -->
  <template v-if="nodeType === 'AI_RAG'">
    <!-- 检索查询模板（支持 {expr}） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.queryTemplateLabel', { expr: fieldExprExample })">
      <el-input v-model="config.queryTemplate" type="textarea" :rows="3" />
    </el-form-item>
    <!-- 召回条数（Top-K） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.topKLabel')">
      <el-input-number v-model="config.topK" :min="1" :max="20" />
    </el-form-item>
    <!-- 启用精排（Rerank） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.enableRerankLabel')">
      <el-switch v-model="config.enableRerank" />
    </el-form-item>
  </template>

  <!-- AI 技能执行 -->
  <template v-else-if="nodeType === 'AI_SKILL'">
    <!-- 技能名称（技能中心已上线技能编码） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.skillNameLabel')">
      <!-- 如 contract-audit -->
      <el-input v-model="config.skillName" :placeholder="t('workflow.nodeConfig.ai.skillNamePlaceholder')" />
    </el-form-item>
    <!-- 对话模型（留空使用默认模型） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.chatModelOptionalLabel')">
      <!-- 平台默认对话模型 -->
      <el-select v-model="config.modelDefinitionId" clearable :placeholder="t('workflow.nodeConfig.ai.chatModelPlatformPlaceholder')" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <!-- 输入参数模板（支持 {expr}） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.inputTemplateLabel', { expr: fieldExprExample })">
      <el-input v-model="config.inputTemplate" type="textarea" :rows="4" />
    </el-form-item>
  </template>

  <!-- AI 智能体应用 -->
  <template v-else-if="nodeType === 'AI_AGENT'">
    <!-- 已发布 Agent 应用 -->
    <el-form-item :label="t('workflow.nodeConfig.ai.publishedAgentAppLabel')">
      <!-- 选择已发布的业务 Agent 应用 -->
      <el-select
        v-model="config.agentAppId"
        filterable
        clearable
        :placeholder="t('workflow.nodeConfig.ai.publishedAgentAppPlaceholder')"
        style="width: 100%"
        @change="handleAgentAppSelect"
      >
        <el-option
          v-for="app in publishedAgentApps"
          :key="app.id"
          :label="`${app.name} (${app.appCode} · v${app.publishedVersionNo})`"
          :value="app.id"
        />
      </el-select>
    </el-form-item>
    <!-- 对话模型覆盖（留空继承应用默认模型） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.chatModelOverrideLabel')">
      <!-- 继承 Agent 应用绑定模型 -->
      <el-select v-model="config.modelDefinitionId" clearable :placeholder="t('workflow.nodeConfig.ai.chatModelInheritPlaceholder')" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <!-- 任务输入模板（支持 {expr}） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.taskInputTemplateLabel', { expr: fieldExprExample })">
      <el-input v-model="config.inputTemplate" type="textarea" :rows="4" />
    </el-form-item>
    <!-- 启用应用绑定的知识库与业务接口工具 -->
    <el-form-item :label="t('workflow.nodeConfig.ai.enableToolsLabel')">
      <el-switch v-model="config.enableTools" />
    </el-form-item>
    <!-- 结构化 JSON 输出（自动解析字段供下游分支判断） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.outputJsonLabel')">
      <el-switch v-model="config.outputJson" />
    </el-form-item>
  </template>

  <!-- AI 大模型 -->
  <template v-else-if="nodeType === 'AI_LLM'">
    <!-- 对话模型（留空使用平台默认模型） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.chatModelPlatformDefaultLabel')">
      <!-- 平台默认对话模型 -->
      <el-select v-model="config.modelDefinitionId" clearable :placeholder="t('workflow.nodeConfig.ai.chatModelPlatformPlaceholder')" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <!-- 提示词来源 -->
    <el-form-item :label="t('workflow.nodeConfig.ai.promptSourceLabel')">
      <el-radio-group v-model="selectedLlmPromptSource">
        <!-- 引用 Prompt 工坊 -->
        <el-radio-button value="TEMPLATE">{{ t('workflow.nodeConfig.ai.promptSourceTemplate') }}</el-radio-button>
        <!-- 自定义手写 -->
        <el-radio-button value="CUSTOM">{{ t('workflow.nodeConfig.ai.promptSourceCustom') }}</el-radio-button>
      </el-radio-group>
    </el-form-item>
    <template v-if="selectedLlmPromptSource === 'TEMPLATE'">
      <!-- Prompt 模板（跟随线上发布版本） -->
      <el-form-item :label="t('workflow.nodeConfig.ai.promptTemplateLabel')">
        <!-- 选择 Prompt 工坊已发布模板 -->
        <el-select
          v-model="config.promptCode"
          filterable
          clearable
          :placeholder="t('workflow.nodeConfig.ai.promptTemplatePlaceholder')"
          style="width: 100%"
          @change="handleLlmPromptTemplateChange"
        >
          <el-option
            v-for="p in promptTemplates"
            :key="p.id"
            :label="`${p.name} (${p.code} · v${p.publishedVersionNo})`"
            :value="p.code"
          />
        </el-select>
      </el-form-item>
      <template v-if="activeLlmPromptTemplate && (activeLlmPromptTemplate.publishedVariables || []).length > 0">
        <!-- 模板变量 {varExpr}（支持 {expr}） -->
        <el-form-item
          v-for="v in activeLlmPromptTemplate.publishedVariables"
          :key="v"
          :label="t('workflow.nodeConfig.ai.promptVarLabel', { varExpr: `{{${v}}}`, expr: fieldExprExample })"
        >
          <!-- 如 {expr} -->
          <el-input v-model="config.promptVariables[v]" :placeholder="t('workflow.nodeConfig.ai.promptVarPlaceholder', { expr: '{{start.itemName}}' })" />
        </el-form-item>
      </template>
      <!-- 补充用户输入（可选，支持 {expr}） -->
      <el-form-item :label="t('workflow.nodeConfig.ai.extraUserPromptLabel', { expr: fieldExprExample })">
        <!-- 若模板未定义用户提示词模板，将使用此处内容 -->
        <el-input
          v-model="config.userPrompt"
          type="textarea"
          :rows="2"
          :placeholder="t('workflow.nodeConfig.ai.extraUserPromptPlaceholder')"
        />
      </el-form-item>
    </template>
    <template v-else>
      <!-- System Prompt（角色设定） -->
      <el-form-item :label="t('workflow.nodeConfig.ai.systemPromptLabel')">
        <el-input v-model="config.systemPrompt" type="textarea" :rows="4" />
      </el-form-item>
      <!-- User Prompt（支持 {expr} 引用） -->
      <el-form-item :label="t('workflow.nodeConfig.ai.userPromptLabel', { expr: fieldExprExample })">
        <el-input v-model="config.userPrompt" type="textarea" :rows="4" />
      </el-form-item>
    </template>
    <!-- 结构化 JSON 输出（自动解析字段供下游分支判断） -->
    <el-form-item :label="t('workflow.nodeConfig.ai.outputJsonLabel')">
      <el-switch v-model="config.outputJson" />
    </el-form-item>
  </template>
</template>
