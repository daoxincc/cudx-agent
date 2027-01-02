<script setup lang="ts">
import { computed, markRaw, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { Check, Upload } from '@element-plus/icons-vue'
import { Background, Controls, MiniMap, VueFlow } from '@xyflow/vue'
import '@xyflow/vue/dist/style.css'
import { workflowApi, type WorkflowDefinition } from '@/api/workflow'
import { modelApi, type ModelDefinition } from '@/api/model'
import { promptApi, type PromptTemplateItem } from '@/api/prompt'
import { agentAppApi, type AgentAppItem } from '@/api/agentApp'
import { showApiError } from '@/utils/http'
import { withFallback } from '@/utils/errorLog'
import {
  collectConditionFieldReferences,
  createEmptyFormSchema,
  flattenFormFields,
  parseFormSchema,
  type FormSchemaV2
} from '@/utils/workflowForm'
import CudxDrawer from '@/components/CudxDrawer.vue'
import type { FormUserFieldOption } from '@/components/BizParticipantSelector.vue'
import FlowNodeCard from './FlowNodeCard.vue'
import WorkflowFormDesigner from './WorkflowFormDesigner.vue'
import DesignerNodePalette from './DesignerNodePalette.vue'
import DesignerNodeInspector from './DesignerNodeInspector.vue'
import { useDesignerCanvas } from './useDesignerCanvas'
import { validateDesignerBeforePublish } from './designerPublishValidator'

const emit = defineEmits<{
  saved: []
}>()

const { t } = useI18n()

const nodeTypes = {
  workflowNode: markRaw(FlowNodeCard) as any
}

const visible = shallowRef(false)
const loading = shallowRef(false)
const saving = shallowRef(false)
const publishing = shallowRef(false)
const activeDef = ref<WorkflowDefinition | null>(null)
const loadedDefId = shallowRef<string | null>(null)
let sessionSeq = 0
const designMode = shallowRef<'flow' | 'form'>('flow')
const formSchema = ref<FormSchemaV2>(createEmptyFormSchema())
const rightTab = shallowRef<'node' | 'perm'>('node')
const chatModels = ref<ModelDefinition[]>([])
const promptTemplates = ref<PromptTemplateItem[]>([])
const publishedAgentApps = ref<AgentAppItem[]>([])

const {
  nodes,
  edges,
  selectedNodeId,
  selectedEdgeId,
  selectedNode,
  isDraggingOver,
  effectiveFlowNodes,
  rejectCandidateNodes,
  resetCanvas,
  loadGraph,
  serializeGraph,
  addNode,
  onCanvasDragOver,
  onCanvasDrop,
  handleConnect,
  handleDeleteSelectedNode,
  addConditionBranch,
  removeConditionBranch
} = useDesignerCanvas({
  t,
  isCanvasActive: () => visible.value && designMode.value === 'flow',
  onFocusNodeTab: () => {
    rightTab.value = 'node'
  }
})

const canPersist = computed(
  () => Boolean(activeDef.value && !loading.value && loadedDefId.value === activeDef.value.id)
)
const allFormFields = computed(() => flattenFormFields(formSchema.value))
const conditionFieldReferences = computed(() =>
  collectConditionFieldReferences(effectiveFlowNodes.value)
)
const formUserFields = computed<FormUserFieldOption[]>(() =>
  allFormFields.value
    .filter((f) => f.widget === 'USER_SELECT')
    .map((f) => ({ field: f.field, label: f.label || f.field }))
)

function resetDesignerState() {
  loadedDefId.value = null
  formSchema.value = createEmptyFormSchema()
  resetCanvas()
}

watch(visible, (openNow) => {
  if (!openNow) {
    sessionSeq += 1
    loading.value = false
    saving.value = false
    publishing.value = false
    resetDesignerState()
  }
})

async function open(def: WorkflowDefinition) {
  const currentSeq = ++sessionSeq
  loading.value = true
  saving.value = false
  publishing.value = false
  activeDef.value = def
  designMode.value = 'flow'
  rightTab.value = 'node'
  resetDesignerState()
  visible.value = true

  try {
    const [latest, models, prompts, apps] = await Promise.all([
      workflowApi.getDefinition(def.id),
      withFallback(modelApi.listModels(), [] as ModelDefinition[], 'WorkflowDesigner.listModels'),
      withFallback(promptApi.listTemplates(), [] as PromptTemplateItem[], 'WorkflowDesigner.listTemplates'),
      withFallback(agentAppApi.listApps(), [] as AgentAppItem[], 'WorkflowDesigner.listApps')
    ])
    if (currentSeq !== sessionSeq || !visible.value || activeDef.value?.id !== def.id) {
      return
    }
    activeDef.value = latest
    chatModels.value = models.filter((m) => m.enabled !== false && (!m.model_type || m.model_type === 'CHAT'))
    promptTemplates.value = prompts.filter((p) => Boolean(p.publishedVersionId))
    publishedAgentApps.value = apps.filter((a) => a.status === 'ACTIVE' && Boolean(a.publishedVersionId))
    loadGraph(latest.draftGraph)
    formSchema.value = parseFormSchema(latest.draftForm)
    loadedDefId.value = latest.id
  } catch (err: unknown) {
    if (currentSeq !== sessionSeq) return
    // 加载流程画布失败
    showApiError(err, t('workflow.definitions.loadCanvasFailed'))
  } finally {
    if (currentSeq === sessionSeq) {
      loading.value = false
    }
  }
}

async function saveDraftForSession(
  expectedSeq: number,
  targetDefId: string
): Promise<WorkflowDefinition | null> {
  if (
    !activeDef.value ||
    !canPersist.value ||
    expectedSeq !== sessionSeq ||
    activeDef.value.id !== targetDefId
  ) {
    // 当前流程画布尚未加载完成，请稍后再试
    ElMessage.warning(t('workflow.definitions.designerNotReady'))
    return null
  }
  const expectedUpdatedAt = activeDef.value.updatedAt ?? null
  saving.value = true
  try {
    const updated = await workflowApi.saveGraph(targetDefId, {
      draftGraph: serializeGraph(),
      draftForm: JSON.stringify(formSchema.value),
      expectedUpdatedAt
    })
    if (expectedSeq !== sessionSeq || !visible.value || activeDef.value?.id !== targetDefId) {
      return null
    }
    activeDef.value = updated
    loadedDefId.value = updated.id
    // 画布与表单草稿已保存
    ElMessage.success(t('workflow.definitions.draftSavedSuccess'))
    emit('saved')
    return updated
  } catch (err: unknown) {
    if (expectedSeq === sessionSeq) {
      // 保存草稿失败
      showApiError(err, t('workflow.definitions.saveDraftFailed'))
    }
    return null
  } finally {
    if (expectedSeq === sessionSeq) {
      saving.value = false
    }
  }
}

async function handleSaveDraft(): Promise<boolean> {
  if (saving.value || publishing.value) return false
  if (!activeDef.value || !canPersist.value) {
    // 当前流程画布尚未加载完成，请稍后再试
    ElMessage.warning(t('workflow.definitions.designerNotReady'))
    return false
  }
  const saved = await saveDraftForSession(sessionSeq, activeDef.value.id)
  return Boolean(saved)
}

async function handlePublish() {
  if (saving.value || publishing.value) return
  if (!activeDef.value || !canPersist.value) {
    // 当前流程画布尚未加载完成，请稍后再试
    ElMessage.warning(t('workflow.definitions.designerNotReady'))
    return
  }

  const issue = validateDesignerBeforePublish({
    nodes: nodes.value,
    edges: edges.value,
    selectedNode: selectedNode.value,
    formSchema: formSchema.value,
    t
  })
  if (issue) {
    ElMessage.warning(issue.message)
    if (issue.switchToMode) designMode.value = issue.switchToMode
    if (issue.focusNodeId) selectedNodeId.value = issue.focusNodeId
    if (issue.focusRightTab) rightTab.value = issue.focusRightTab
    return
  }

  const expectedSeq = sessionSeq
  const targetDefId = activeDef.value.id
  const savedDef = await saveDraftForSession(expectedSeq, targetDefId)
  if (!savedDef || expectedSeq !== sessionSeq || !visible.value || activeDef.value?.id !== targetDefId) {
    return
  }
  publishing.value = true
  try {
    const published = await workflowApi.publishDefinition(targetDefId, {
      expectedUpdatedAt: savedDef.updatedAt ?? null
    })
    if (expectedSeq !== sessionSeq || !visible.value || activeDef.value?.id !== targetDefId) {
      return
    }
    activeDef.value = published
    loadedDefId.value = published.id
    // 已发布 v{version} 版本，现在可前往「发起流程」使用
    ElMessage.success(t('workflow.definitions.publishedAndReady', { version: published.currentVersion }))
    emit('saved')
  } catch (err: unknown) {
    if (expectedSeq === sessionSeq) {
      // 发布失败
      showApiError(err, t('workflow.definitions.publishFailed'))
    }
  } finally {
    if (expectedSeq === sessionSeq) {
      publishing.value = false
    }
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    size="100%"
    class="wf-designer-drawer"
    :close-on-click-modal="false"
    :destroy-on-close="true"
  >
    <template #header>
      <div class="designer-header">
        <div class="designer-header__title">
          <!-- 流程与表单设计：{name} -->
          <span>{{ t('workflow.definitions.designerHeaderTitle', { name: activeDef?.flowName || '' }) }}</span>
          <el-tag size="small" type="info">{{ activeDef?.flowCode }}</el-tag>
          <el-tag v-if="activeDef?.currentVersion" size="small" type="success">
            <!-- 当前版本 v{version} -->
            {{ t('workflow.definitions.designerVersionTag', { version: activeDef.currentVersion }) }}
          </el-tag>
        </div>
        <div class="designer-header__switch">
          <el-radio-group v-model="designMode" size="small">
            <!-- 流程画布 -->
            <el-radio-button value="flow">{{ t('workflow.definitions.modeFlow') }}</el-radio-button>
            <!-- 表单设计 ({count}) -->
            <el-radio-button value="form">{{ t('workflow.definitions.modeForm', { count: allFormFields.length }) }}</el-radio-button>
          </el-radio-group>
        </div>
        <div class="designer-header__actions">
          <!-- 保存草稿 -->
          <el-button :icon="Check" :loading="saving" :disabled="!canPersist || publishing" @click="handleSaveDraft">{{ t('workflow.definitions.saveDraft') }}</el-button>
          <AuthPermission perm="wf:def:publish">
            <el-button type="primary" :icon="Upload" :loading="publishing" :disabled="!canPersist || saving" @click="handlePublish">
              <!-- 保存并发布 -->
              {{ t('workflow.definitions.saveAndPublish') }}
            </el-button>
          </AuthPermission>
        </div>
      </div>
    </template>

    <div v-if="designMode === 'form'" class="form-designer-shell">
      <WorkflowFormDesigner
        :schema="formSchema"
        :condition-references="conditionFieldReferences"
      />
    </div>

    <div v-else class="designer-shell">
      <DesignerNodePalette @add-node="(type) => addNode(type)" />

      <main
        class="designer-canvas"
        :class="{ 'is-drag-over': isDraggingOver }"
        @dragover="onCanvasDragOver"
        @dragleave="isDraggingOver = false"
        @drop="onCanvasDrop"
      >
        <VueFlow
          id="wf-designer-flow"
          v-model:nodes="nodes"
          v-model:edges="edges"
          :node-types="nodeTypes"
          :nodes-connectable="true"
          no-drag-class-name="nodrag"
          :connection-radius="28"
          :connection-drag-threshold="0"
          :delete-key-code="null"
          :default-viewport="{ zoom: 0.95, x: 40, y: 40 }"
          fit-view
          @connect="handleConnect"
          @node-click="({ node }) => { selectedNodeId = node.id; selectedEdgeId = null; rightTab = 'node' }"
          @edge-click="({ edge }) => { selectedEdgeId = edge.id; selectedNodeId = null }"
          @pane-click="() => { selectedNodeId = null; selectedEdgeId = null }"
        >
          <Background color="#cbd5e1" :gap="18" />
          <Controls />
          <MiniMap />
        </VueFlow>
      </main>

      <DesignerNodeInspector
        v-model:active-tab="rightTab"
        :selected-node="selectedNode"
        :all-form-fields="allFormFields"
        :form-user-fields="formUserFields"
        :reject-candidate-nodes="rejectCandidateNodes"
        :chat-models="chatModels"
        :prompt-templates="promptTemplates"
        :published-agent-apps="publishedAgentApps"
        @delete-node="handleDeleteSelectedNode"
        @add-branch="addConditionBranch"
        @remove-branch="removeConditionBranch"
        @go-form-design="designMode = 'form'"
      />
    </div>
  </CudxDrawer>
</template>

<style scoped>
.designer-header {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.designer-header__title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
}

.designer-header__actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.designer-shell {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  overflow: hidden;
  background: var(--cudx-bg-subtle);
}

.designer-canvas {
  flex: 1;
  min-width: 0;
  min-height: 0;
  position: relative;
  transition: box-shadow 0.15s ease;
}

.designer-canvas.is-drag-over {
  box-shadow: inset 0 0 0 2px #3b82f6;
}

.designer-canvas :deep(.vue-flow__edge.selected .vue-flow__edge-path) {
  stroke: #2563eb;
  stroke-width: 2.5;
}

.form-designer-shell {
  flex: 1;
  min-height: 0;
  height: 100%;
  padding: 12px;
  background: var(--cudx-bg-muted);
  box-sizing: border-box;
}
</style>

<style>
.wf-designer-drawer .el-drawer__body {
  padding: 0 !important;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
</style>
