<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { Delete } from '@element-plus/icons-vue'
import type { WorkflowFlowNode } from './flowTypes'
import type { ModelDefinition } from '@/api/model'
import type { PromptTemplateItem } from '@/api/prompt'
import type { AgentAppItem } from '@/api/agentApp'
import type { FormFieldItem } from '@/utils/workflowForm'
import NodeListenerConfig from '@/components/workflow/NodeListenerConfig.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizParticipantSelector, {
  type FormUserFieldOption,
  type ParticipantType
} from '@/components/BizParticipantSelector.vue'
import NodeApprovalConfig, { type RejectCandidateNode } from './NodeApprovalConfig.vue'
import NodeAiConfig from './NodeAiConfig.vue'
import NodeConditionConfig from './NodeConditionConfig.vue'
import NodeFieldPermTab from './NodeFieldPermTab.vue'

const props = defineProps<{
  selectedNode: WorkflowFlowNode | null
  allFormFields: FormFieldItem[]
  formUserFields: FormUserFieldOption[]
  rejectCandidateNodes: RejectCandidateNode[]
  chatModels: ModelDefinition[]
  promptTemplates: PromptTemplateItem[]
  publishedAgentApps: AgentAppItem[]
}>()

const activeTab = defineModel<'node' | 'perm'>('activeTab', { required: true })

const emit = defineEmits<{
  'delete-node': []
  'add-branch': []
  'remove-branch': [index: number]
  'go-form-design': []
}>()

const { t } = useI18n()

const WORKFLOW_PARTICIPANT_TYPES: ParticipantType[] = ['USER', 'ROLE', 'ORG', 'STARTER', 'FORM_USER']

const isAiNode = computed(() => {
  const t = props.selectedNode?.data?.nodeType
  return t === 'AI_LLM' || t === 'AI_AGENT' || t === 'AI_RAG' || t === 'AI_SKILL'
})
</script>

<template>
  <aside class="designer-inspector">
    <el-tabs v-model="activeTab" class="inspector-tabs">
      <el-tab-pane :label="t('workflow.definitions.inspector.nodeTab')" name="node">
        <div v-if="selectedNode" class="inspector-body">
          <div class="inspector-node-bar">
            <el-tag size="small">{{ selectedNode.data.nodeType }}</el-tag>
            <el-button
              v-if="selectedNode.data.nodeType !== 'START'"
              type="danger"
              link
              size="small"
              :icon="Delete"
              @click="emit('delete-node')"
            >
              {{ t('workflow.definitions.inspector.deleteNode') }}
            </el-button>
          </div>
          <el-form label-position="top" size="small">
            <el-form-item :label="t('workflow.definitions.inspector.nodeName')">
              <el-input v-model="selectedNode.data.label" />
            </el-form-item>

            <NodeApprovalConfig
              v-if="selectedNode.data.nodeType === 'APPROVAL'"
              :config="selectedNode.data.config"
              :allowed-participant-types="WORKFLOW_PARTICIPANT_TYPES"
              :form-user-fields="formUserFields"
              :reject-candidate-nodes="rejectCandidateNodes"
            />

            <template v-else-if="selectedNode.data.nodeType === 'CC'">
              <el-form-item :label="t('workflow.nodeConfig.cc.targetsLabel')">
                <BizParticipantSelector
                  v-model="selectedNode.data.config.ccTargets"
                  :allowed-types="WORKFLOW_PARTICIPANT_TYPES"
                  :form-user-fields="formUserFields"
                  :title="t('workflow.nodeConfig.cc.selectorTitle')"
                  :placeholder="t('workflow.nodeConfig.cc.selectorPlaceholder')"
                />
              </el-form-item>
            </template>

            <template v-else-if="selectedNode.data.nodeType === 'PARALLEL'">
              <el-form-item :label="t('workflow.nodeConfig.parallel.modeLabel')">
                <el-radio-group v-model="selectedNode.data.config.mode">
                  <el-radio value="FORK">{{ t('workflow.nodeConfig.parallel.fork') }}</el-radio>
                  <el-radio value="JOIN">{{ t('workflow.nodeConfig.parallel.join') }}</el-radio>
                </el-radio-group>
              </el-form-item>
              <el-form-item v-if="selectedNode.data.config.mode === 'JOIN'" :label="t('workflow.nodeConfig.parallel.joinStrategyLabel')">
                <el-radio-group v-model="selectedNode.data.config.joinStrategy">
                  <el-radio value="ALL">{{ t('workflow.nodeConfig.parallel.joinAll') }}</el-radio>
                  <el-radio value="ANY">{{ t('workflow.nodeConfig.parallel.joinAny') }}</el-radio>
                </el-radio-group>
              </el-form-item>
            </template>

            <template v-else-if="selectedNode.data.nodeType === 'HTTP'">
              <el-form-item :label="t('workflow.nodeConfig.http.methodLabel')">
                <BizDictSelect
                  v-model="selectedNode.data.config.method"
                  code="integration_http_method"
                  :clearable="false"
                />
              </el-form-item>
              <el-form-item :label="t('workflow.nodeConfig.http.urlLabel')">
                <el-input v-model="selectedNode.data.config.url" placeholder="https://example.com/webhook" />
              </el-form-item>
              <el-form-item :label="t('workflow.nodeConfig.http.timeoutLabel')">
                <el-input-number v-model="selectedNode.data.config.timeoutSeconds" :min="1" :max="120" />
              </el-form-item>
              <el-form-item :label="t('workflow.nodeConfig.http.headersLabel')">
                <el-input
                  v-model="selectedNode.data.config.headers"
                  type="textarea"
                  :rows="2"
                  placeholder='{"X-Token":"xxx"}'
                />
              </el-form-item>
              <el-form-item v-if="selectedNode.data.config.method !== 'GET'" :label="t('workflow.nodeConfig.http.bodyLabel')">
                <el-input v-model="selectedNode.data.config.bodyTemplate" type="textarea" :rows="4" />
              </el-form-item>
            </template>

            <NodeAiConfig
              v-else-if="isAiNode"
              :node-type="selectedNode.data.nodeType"
              :config="selectedNode.data.config"
              :chat-models="chatModels"
              :prompt-templates="promptTemplates"
              :published-agent-apps="publishedAgentApps"
            />

            <NodeConditionConfig
              v-else-if="selectedNode.data.nodeType === 'CONDITION'"
              :branches="selectedNode.data.config.branches || []"
              @add="emit('add-branch')"
              @remove="(idx) => emit('remove-branch', idx)"
            />
          </el-form>

          <NodeListenerConfig
            v-model="selectedNode.data.config.listeners"
            :node-type="selectedNode.data.nodeType"
          />
        </div>
        <el-empty v-else :description="t('workflow.definitions.inspector.emptyTip')" :image-size="68" />
      </el-tab-pane>

      <el-tab-pane :label="t('workflow.definitions.inspector.permTab')" name="perm">
        <NodeFieldPermTab
          :selected-node="selectedNode"
          :all-form-fields="allFormFields"
          @go-form-design="emit('go-form-design')"
        />
      </el-tab-pane>
    </el-tabs>
  </aside>
</template>

<style scoped>
.designer-inspector {
  width: 340px;
  flex-shrink: 0;
  border-left: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-surface);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.inspector-tabs {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.inspector-tabs :deep(.el-tabs__header) {
  margin: 0;
  padding: 0 14px;
}

.inspector-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.inspector-body {
  padding: 14px;
}

.inspector-node-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
</style>
