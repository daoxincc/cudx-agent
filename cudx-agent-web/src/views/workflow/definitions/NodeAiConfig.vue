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
    <el-form-item :label="t('workflow.nodeConfig.ai.queryTemplateLabel', { expr: fieldExprExample })">
      <el-input v-model="config.queryTemplate" type="textarea" :rows="3" />
    </el-form-item>
    <el-form-item :label="t('workflow.nodeConfig.ai.topKLabel')">
      <el-input-number v-model="config.topK" :min="1" :max="20" />
    </el-form-item>
    <el-form-item :label="t('workflow.nodeConfig.ai.enableRerankLabel')">
      <el-switch v-model="config.enableRerank" />
    </el-form-item>
  </template>

  <!-- AI 技能执行 -->
  <template v-else-if="nodeType === 'AI_SKILL'">
    <el-form-item :label="t('workflow.nodeConfig.ai.skillNameLabel')">
      <el-input v-model="config.skillName" :placeholder="t('workflow.nodeConfig.ai.skillNamePlaceholder')" />
    </el-form-item>
    <el-form-item :label="t('workflow.nodeConfig.ai.chatModelOptionalLabel')">
      <el-select v-model="config.modelDefinitionId" clearable :placeholder="t('workflow.nodeConfig.ai.chatModelPlatformPlaceholder')" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <el-form-item :label="t('workflow.nodeConfig.ai.inputTemplateLabel', { expr: fieldExprExample })">
      <el-input v-model="config.inputTemplate" type="textarea" :rows="4" />
    </el-form-item>
  </template>

  <!-- AI 智能体应用 -->
  <template v-else-if="nodeType === 'AI_AGENT'">
    <el-form-item :label="t('workflow.nodeConfig.ai.publishedAgentAppLabel')">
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
    <el-form-item :label="t('workflow.nodeConfig.ai.chatModelOverrideLabel')">
      <el-select v-model="config.modelDefinitionId" clearable :placeholder="t('workflow.nodeConfig.ai.chatModelInheritPlaceholder')" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <el-form-item :label="t('workflow.nodeConfig.ai.taskInputTemplateLabel', { expr: fieldExprExample })">
      <el-input v-model="config.inputTemplate" type="textarea" :rows="4" />
    </el-form-item>
    <el-form-item :label="t('workflow.nodeConfig.ai.enableToolsLabel')">
      <el-switch v-model="config.enableTools" />
    </el-form-item>
    <el-form-item :label="t('workflow.nodeConfig.ai.outputJsonLabel')">
      <el-switch v-model="config.outputJson" />
    </el-form-item>
  </template>

  <!-- AI 大模型 -->
  <template v-else-if="nodeType === 'AI_LLM'">
    <el-form-item :label="t('workflow.nodeConfig.ai.chatModelPlatformDefaultLabel')">
      <el-select v-model="config.modelDefinitionId" clearable :placeholder="t('workflow.nodeConfig.ai.chatModelPlatformPlaceholder')" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <el-form-item :label="t('workflow.nodeConfig.ai.promptSourceLabel')">
      <el-radio-group v-model="selectedLlmPromptSource">
        <el-radio-button value="TEMPLATE">{{ t('workflow.nodeConfig.ai.promptSourceTemplate') }}</el-radio-button>
        <el-radio-button value="CUSTOM">{{ t('workflow.nodeConfig.ai.promptSourceCustom') }}</el-radio-button>
      </el-radio-group>
    </el-form-item>
    <template v-if="selectedLlmPromptSource === 'TEMPLATE'">
      <el-form-item :label="t('workflow.nodeConfig.ai.promptTemplateLabel')">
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
        <el-form-item
          v-for="v in activeLlmPromptTemplate.publishedVariables"
          :key="v"
          :label="t('workflow.nodeConfig.ai.promptVarLabel', { varExpr: `{{${v}}}`, expr: fieldExprExample })"
        >
          <el-input v-model="config.promptVariables[v]" :placeholder="t('workflow.nodeConfig.ai.promptVarPlaceholder', { expr: '{{start.itemName}}' })" />
        </el-form-item>
      </template>
      <el-form-item :label="t('workflow.nodeConfig.ai.extraUserPromptLabel', { expr: fieldExprExample })">
        <el-input
          v-model="config.userPrompt"
          type="textarea"
          :rows="2"
          :placeholder="t('workflow.nodeConfig.ai.extraUserPromptPlaceholder')"
        />
      </el-form-item>
    </template>
    <template v-else>
      <el-form-item :label="t('workflow.nodeConfig.ai.systemPromptLabel')">
        <el-input v-model="config.systemPrompt" type="textarea" :rows="4" />
      </el-form-item>
      <el-form-item :label="t('workflow.nodeConfig.ai.userPromptLabel', { expr: fieldExprExample })">
        <el-input v-model="config.userPrompt" type="textarea" :rows="4" />
      </el-form-item>
    </template>
    <el-form-item :label="t('workflow.nodeConfig.ai.outputJsonLabel')">
      <el-switch v-model="config.outputJson" />
    </el-form-item>
  </template>
</template>
