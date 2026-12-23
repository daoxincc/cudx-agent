<script setup lang="ts">
import { computed } from 'vue'
import type { WorkflowNodeType } from '../../../api/workflow'
import type { ModelDefinition } from '../../../api/model'
import type { PromptTemplateItem } from '../../../api/prompt'
import type { AgentAppItem } from '../../../api/agentApp'

const props = defineProps<{
  nodeType: WorkflowNodeType
  config: Record<string, any>
  chatModels: ModelDefinition[]
  promptTemplates: PromptTemplateItem[]
  publishedAgentApps: AgentAppItem[]
}>()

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
    <el-form-item label="检索查询模板（支持 {{start.字段}}）">
      <el-input v-model="config.queryTemplate" type="textarea" :rows="3" />
    </el-form-item>
    <el-form-item label="召回条数（Top-K）">
      <el-input-number v-model="config.topK" :min="1" :max="20" />
    </el-form-item>
    <el-form-item label="启用精排（Rerank）">
      <el-switch v-model="config.enableRerank" />
    </el-form-item>
  </template>

  <!-- AI 技能执行 -->
  <template v-else-if="nodeType === 'AI_SKILL'">
    <el-form-item label="技能名称（技能中心已上线技能编码）">
      <el-input v-model="config.skillName" placeholder="如 contract-audit" />
    </el-form-item>
    <el-form-item label="对话模型（留空使用默认模型）">
      <el-select v-model="config.modelDefinitionId" clearable placeholder="平台默认对话模型" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <el-form-item label="输入参数模板（支持 {{start.字段}}）">
      <el-input v-model="config.inputTemplate" type="textarea" :rows="4" />
    </el-form-item>
  </template>

  <!-- AI 智能体应用 -->
  <template v-else-if="nodeType === 'AI_AGENT'">
    <el-form-item label="已发布 Agent 应用">
      <el-select
        v-model="config.agentAppId"
        filterable
        clearable
        placeholder="选择已发布的业务 Agent 应用"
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
    <el-form-item label="对话模型覆盖（留空继承应用默认模型）">
      <el-select v-model="config.modelDefinitionId" clearable placeholder="继承 Agent 应用绑定模型" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <el-form-item label="任务输入模板（支持 {{start.字段}}）">
      <el-input v-model="config.inputTemplate" type="textarea" :rows="4" />
    </el-form-item>
    <el-form-item label="启用应用绑定的知识库与业务接口工具">
      <el-switch v-model="config.enableTools" />
    </el-form-item>
    <el-form-item label="结构化 JSON 输出（自动解析字段供下游分支判断）">
      <el-switch v-model="config.outputJson" />
    </el-form-item>
  </template>

  <!-- AI 大模型 -->
  <template v-else-if="nodeType === 'AI_LLM'">
    <el-form-item label="对话模型（留空使用平台默认模型）">
      <el-select v-model="config.modelDefinitionId" clearable placeholder="平台默认对话模型" style="width: 100%">
        <el-option v-for="m in chatModels" :key="m.id" :label="`${m.display_name}`" :value="m.id" />
      </el-select>
    </el-form-item>
    <el-form-item label="提示词来源">
      <el-radio-group v-model="selectedLlmPromptSource">
        <el-radio-button value="TEMPLATE">引用 Prompt 工坊</el-radio-button>
        <el-radio-button value="CUSTOM">自定义手写</el-radio-button>
      </el-radio-group>
    </el-form-item>
    <template v-if="selectedLlmPromptSource === 'TEMPLATE'">
      <el-form-item label="Prompt 模板（跟随线上发布版本）">
        <el-select
          v-model="config.promptCode"
          filterable
          clearable
          placeholder="选择 Prompt 工坊已发布模板"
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
          :label="`模板变量 {{${v}}}（支持 {{start.字段}}）`"
        >
          <el-input v-model="config.promptVariables[v]" placeholder="如 {{start.itemName}}" />
        </el-form-item>
      </template>
      <el-form-item label="补充用户输入（可选，支持 {{start.字段}}）">
        <el-input
          v-model="config.userPrompt"
          type="textarea"
          :rows="2"
          placeholder="若模板未定义用户提示词模板，将使用此处内容"
        />
      </el-form-item>
    </template>
    <template v-else>
      <el-form-item label="System Prompt（角色设定）">
        <el-input v-model="config.systemPrompt" type="textarea" :rows="4" />
      </el-form-item>
      <el-form-item label="User Prompt（支持 {{start.字段}} 引用）">
        <el-input v-model="config.userPrompt" type="textarea" :rows="4" />
      </el-form-item>
    </template>
    <el-form-item label="结构化 JSON 输出（自动解析字段供下游分支判断）">
      <el-switch v-model="config.outputJson" />
    </el-form-item>
  </template>
</template>
