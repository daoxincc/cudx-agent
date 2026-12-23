<script setup lang="ts">
import { computed } from 'vue'
import type { Node } from '@xyflow/vue'
import { Delete } from '@element-plus/icons-vue'
import type { ModelDefinition } from '../../../api/model'
import type { PromptTemplateItem } from '../../../api/prompt'
import type { AgentAppItem } from '../../../api/agentApp'
import type { FormFieldItem } from '../../../utils/workflowForm'
import NodeListenerConfig from '../../../components/workflow/NodeListenerConfig.vue'
import BizParticipantSelector, {
  type FormUserFieldOption,
  type ParticipantType
} from '../../../components/BizParticipantSelector.vue'
import NodeApprovalConfig, { type RejectCandidateNode } from './NodeApprovalConfig.vue'
import NodeAiConfig from './NodeAiConfig.vue'
import NodeConditionConfig from './NodeConditionConfig.vue'
import NodeFieldPermTab from './NodeFieldPermTab.vue'

const props = defineProps<{
  selectedNode: Node | null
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

const WORKFLOW_PARTICIPANT_TYPES: ParticipantType[] = ['USER', 'ROLE', 'ORG', 'STARTER', 'FORM_USER']

const isAiNode = computed(() => {
  const t = props.selectedNode?.data?.nodeType
  return t === 'AI_LLM' || t === 'AI_AGENT' || t === 'AI_RAG' || t === 'AI_SKILL'
})
</script>

<template>
  <aside class="designer-inspector">
    <el-tabs v-model="activeTab" class="inspector-tabs">
      <el-tab-pane label="节点属性" name="node">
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
              删除节点
            </el-button>
          </div>
          <el-form label-position="top" size="small">
            <el-form-item label="节点名称">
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
              <el-form-item label="抄送对象（人员 / 角色 / 组织 / 发起人 / 表单人员可并列）">
                <BizParticipantSelector
                  v-model="selectedNode.data.config.ccTargets"
                  :allowed-types="WORKFLOW_PARTICIPANT_TYPES"
                  :form-user-fields="formUserFields"
                  title="选择抄送对象（人员 / 角色 / 组织 / 发起人 / 表单人员）"
                  placeholder="点击选择抄送人、角色、组织、发起人相关或表单人员"
                />
              </el-form-item>
            </template>

            <template v-else-if="selectedNode.data.nodeType === 'PARALLEL'">
              <el-form-item label="网关模式">
                <el-radio-group v-model="selectedNode.data.config.mode">
                  <el-radio value="FORK">并行分叉（Fork）</el-radio>
                  <el-radio value="JOIN">并行汇聚（Join）</el-radio>
                </el-radio-group>
              </el-form-item>
              <el-form-item v-if="selectedNode.data.config.mode === 'JOIN'" label="汇聚等待策略">
                <el-radio-group v-model="selectedNode.data.config.joinStrategy">
                  <el-radio value="ALL">全部上游分支到达后继续</el-radio>
                  <el-radio value="ANY">任一上游分支到达即继续</el-radio>
                </el-radio-group>
              </el-form-item>
            </template>

            <template v-else-if="selectedNode.data.nodeType === 'HTTP'">
              <el-form-item label="请求方法">
                <el-select v-model="selectedNode.data.config.method" style="width: 100%">
                  <el-option label="POST" value="POST" />
                  <el-option label="GET" value="GET" />
                  <el-option label="PUT" value="PUT" />
                  <el-option label="DELETE" value="DELETE" />
                </el-select>
              </el-form-item>
              <el-form-item label="请求 URL（支持变量模板）">
                <el-input v-model="selectedNode.data.config.url" placeholder="https://example.com/webhook" />
              </el-form-item>
              <el-form-item label="超时时间（秒）">
                <el-input-number v-model="selectedNode.data.config.timeoutSeconds" :min="1" :max="120" />
              </el-form-item>
              <el-form-item label="请求头 JSON（选填）">
                <el-input
                  v-model="selectedNode.data.config.headers"
                  type="textarea"
                  :rows="2"
                  placeholder='{"X-Token":"xxx"}'
                />
              </el-form-item>
              <el-form-item v-if="selectedNode.data.config.method !== 'GET'" label="请求体 JSON 模板">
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
        <el-empty v-else description="点击画布中的节点以配置属性" :image-size="68" />
      </el-tab-pane>

      <el-tab-pane label="表单权限" name="perm">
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
  border-left: 1px solid #e2e8f0;
  background: #ffffff;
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
