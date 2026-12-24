<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Delete, Edit, Plus } from '@element-plus/icons-vue'
import {
  workflowApi,
  type WorkflowIntegrationEndpointOption,
  type WorkflowListenerEventType,
  type WorkflowListenerExecMode,
  type WorkflowListenerFailurePolicy,
  type WorkflowListenerHandlerMeta,
  type WorkflowListenerTargetType,
  type WorkflowNodeListenerConfig,
  type WorkflowNodeType
} from '@/api/workflow'
import CudxDialog from '@/components/CudxDialog.vue'

const props = defineProps<{
  modelValue?: WorkflowNodeListenerConfig[]
  nodeType: WorkflowNodeType
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: WorkflowNodeListenerConfig[]): void
}>()

const services = ref<string[]>([])
const integrationEndpoints = ref<WorkflowIntegrationEndpointOption[]>([])
const serviceHandlers = ref<WorkflowListenerHandlerMeta[]>([])
const loadingHandlers = ref(false)

const dialogVisible = ref(false)
const editingIndex = ref<number>(-1)
const form = reactive({
  id: '',
  name: '',
  enabled: true,
  eventType: 'NODE_COMPLETE' as WorkflowListenerEventType,
  targetType: 'SERVICE' as WorkflowListenerTargetType,
  targetService: '',
  handlerCode: '',
  endpointCode: '',
  execMode: 'SYNC' as WorkflowListenerExecMode,
  failurePolicy: 'IGNORE' as WorkflowListenerFailurePolicy,
  extraParams: '{}'
})

const listeners = computed<WorkflowNodeListenerConfig[]>(() =>
  Array.isArray(props.modelValue) ? props.modelValue : []
)

const availableEvents = computed<Array<{ value: WorkflowListenerEventType; label: string }>>(() => {
  if (props.nodeType === 'START') {
    return [
      { value: 'NODE_ENTER', label: '发起节点进入前' },
      { value: 'NODE_COMPLETE', label: '流程发起完成后' }
    ]
  }
  if (props.nodeType === 'END') {
    return [
      { value: 'NODE_ENTER', label: '归档节点进入前' },
      { value: 'NODE_COMPLETE', label: '流程审批归档后' }
    ]
  }
  if (props.nodeType === 'APPROVAL') {
    return [
      { value: 'NODE_ENTER', label: '进入审批节点前' },
      { value: 'TASK_CREATED', label: '审批待办生成时' },
      { value: 'TASK_APPROVED', label: '单次审批同意时' },
      { value: 'TASK_REJECTED', label: '审批驳回退回时' },
      { value: 'NODE_COMPLETE', label: '整个审批节点通过后' }
    ]
  }
  return [
    { value: 'NODE_ENTER', label: '节点进入前' },
    { value: 'NODE_COMPLETE', label: '节点完成后' }
  ]
})

const EVENT_LABEL: Record<WorkflowListenerEventType, string> = {
  NODE_ENTER: '节点进入前',
  NODE_COMPLETE: '节点完成后',
  TASK_CREATED: '待办生成时',
  TASK_APPROVED: '审批同意时',
  TASK_REJECTED: '审批驳回时'
}

const FAILURE_LABEL: Record<WorkflowListenerFailurePolicy, string> = {
  BLOCK: '阻断回滚',
  IGNORE: '记录继续',
  RETRY: '失败重试'
}

async function loadMetadata() {
  try {
    const [svcs, eps] = await Promise.all([
      workflowApi.listListenerServices().catch(() => []),
      workflowApi.listListenerIntegrationEndpoints().catch(() => [])
    ])
    services.value = svcs || []
    integrationEndpoints.value = eps || []
  } catch {
    // 静默兜底，避免阻塞设计器打开
  }
}

async function handleServiceChange(serviceName: string) {
  serviceHandlers.value = []
  if (!serviceName) return
  loadingHandlers.value = true
  try {
    serviceHandlers.value = await workflowApi.listListenerHandlers(serviceName)
  } catch {
    serviceHandlers.value = []
  } finally {
    loadingHandlers.value = false
  }
}

watch(
  () => form.execMode,
  (mode) => {
    if (mode === 'ASYNC' && form.failurePolicy === 'BLOCK') {
      form.failurePolicy = 'RETRY'
    }
  }
)

function openAdd() {
  editingIndex.value = -1
  const defaultEvent = availableEvents.value[availableEvents.value.length - 1]?.value || 'NODE_COMPLETE'
  Object.assign(form, {
    id: `lst_${Date.now().toString(36)}`,
    name: '',
    enabled: true,
    eventType: defaultEvent,
    targetType: 'INTEGRATION',
    targetService: '',
    handlerCode: '',
    endpointCode: '',
    execMode: 'SYNC',
    failurePolicy: 'IGNORE',
    extraParams: '{}'
  })
  serviceHandlers.value = []
  dialogVisible.value = true
}

function openEdit(idx: number) {
  const item = listeners.value[idx]
  if (!item) return
  editingIndex.value = idx
  Object.assign(form, {
    id: item.id || `lst_${Date.now().toString(36)}`,
    name: item.name || '',
    enabled: item.enabled !== false,
    eventType: item.eventType || 'NODE_COMPLETE',
    targetType: item.targetType || 'SERVICE',
    targetService: item.targetService || '',
    handlerCode: item.handlerCode || '',
    endpointCode: item.endpointCode || '',
    execMode: item.execMode || 'SYNC',
    failurePolicy: item.failurePolicy || 'IGNORE',
    extraParams:
      typeof item.extraParams === 'string'
        ? item.extraParams
        : item.extraParams
          ? JSON.stringify(item.extraParams, null, 2)
          : '{}'
  })
  if (form.targetType === 'SERVICE' && form.targetService) {
    handleServiceChange(form.targetService)
  } else {
    serviceHandlers.value = []
  }
  dialogVisible.value = true
}

function saveListener() {
  if (form.targetType === 'SERVICE') {
    if (!form.targetService.trim() || !form.handlerCode.trim()) {
      return ElMessage.warning('请选择目标微服务并填写监听器处理器编码')
    }
  } else if (!form.endpointCode.trim()) {
    return ElMessage.warning('请选择外部接口中心已维护的接口')
  }
  if (form.extraParams.trim()) {
    try {
      JSON.parse(form.extraParams)
    } catch {
      return ElMessage.warning('扩展参数必须是合法 JSON 对象')
    }
  }

  const nextItem: WorkflowNodeListenerConfig = {
    id: form.id || `lst_${Date.now().toString(36)}`,
    name: form.name.trim(),
    enabled: form.enabled,
    eventType: form.eventType,
    targetType: form.targetType,
    targetService: form.targetType === 'SERVICE' ? form.targetService.trim() : '',
    handlerCode: form.targetType === 'SERVICE' ? form.handlerCode.trim() : '',
    endpointCode: form.targetType === 'INTEGRATION' ? form.endpointCode.trim() : '',
    execMode: form.execMode,
    failurePolicy: form.execMode === 'ASYNC' && form.failurePolicy === 'BLOCK' ? 'RETRY' : form.failurePolicy,
    extraParams: form.extraParams.trim() || '{}'
  }
  const next = [...listeners.value]
  if (editingIndex.value >= 0) {
    next.splice(editingIndex.value, 1, nextItem)
  } else {
    next.push(nextItem)
  }
  emit('update:modelValue', next)
  dialogVisible.value = false
}

function toggleEnabled(idx: number, val: boolean) {
  const next = listeners.value.map((item, i) => (i === idx ? { ...item, enabled: val } : item))
  emit('update:modelValue', next)
}

function removeListener(idx: number) {
  const next = listeners.value.filter((_, i) => i !== idx)
  emit('update:modelValue', next)
}

function formatTargetSummary(item: WorkflowNodeListenerConfig): string {
  if (item.targetType === 'INTEGRATION') {
    const ep = integrationEndpoints.value.find((e) => e.endpointCode === item.endpointCode)
    return ep ? `[${ep.protocol}] ${ep.systemName} / ${ep.endpointName}` : `外部接口：${item.endpointCode}`
  }
  return `${item.targetService} :: ${item.handlerCode}`
}

onMounted(() => {
  loadMetadata()
})
</script>

<template>
  <div class="listener-section">
    <div class="listener-section__header">
      <span class="listener-section__title">业务监听（{{ listeners.length }}）</span>
      <el-button type="primary" link size="small" :icon="Plus" @click="openAdd">添加监听</el-button>
    </div>

    <div v-if="listeners.length === 0" class="listener-empty">
      未配置监听；可绑定平台内部服务或「外部接口管理」中的 REST / SOAP 接口实现业务联动
    </div>

    <div v-else class="listener-list">
      <div v-for="(item, idx) in listeners" :key="item.id || idx" class="listener-card">
        <div class="listener-card__top">
          <div class="listener-card__tags">
            <el-tag size="small" type="primary" effect="light">
              {{ EVENT_LABEL[item.eventType] || item.eventType }}
            </el-tag>
            <el-tag size="small" :type="item.execMode === 'SYNC' ? 'warning' : 'info'" effect="plain">
              {{ item.execMode === 'SYNC' ? '同步' : '异步' }}
            </el-tag>
            <el-tag size="small" effect="plain" type="info">
              {{ FAILURE_LABEL[item.failurePolicy] || item.failurePolicy }}
            </el-tag>
          </div>
          <el-switch
            :model-value="item.enabled !== false"
            size="small"
            @update:model-value="(v: string | number | boolean) => toggleEnabled(idx, Boolean(v))"
          />
        </div>
        <div class="listener-card__target">
          <span v-if="item.name" class="listener-card__name">{{ item.name }} · </span>
          <span>{{ formatTargetSummary(item) }}</span>
        </div>
        <div class="listener-card__actions">
          <el-button size="small" type="primary" link :icon="Edit" @click="openEdit(idx)">编辑</el-button>
          <el-button size="small" type="danger" link :icon="Delete" @click="removeListener(idx)">删除</el-button>
        </div>
      </div>
    </div>

    <CudxDialog
      v-model="dialogVisible"
      :title="editingIndex >= 0 ? '编辑业务监听器' : '添加业务监听器'"
      width="560px"
    >
      <el-form label-width="130px">
        <el-form-item label="监听名称">
          <el-input v-model="form.name" placeholder="选填，如 同步更新订单状态" />
        </el-form-item>
        <el-form-item label="触发时机" required>
          <el-select v-model="form.eventType" style="width: 100%">
            <el-option
              v-for="ev in availableEvents"
              :key="ev.value"
              :label="ev.label"
              :value="ev.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="联动方式" required>
          <el-radio-group v-model="form.targetType">
            <el-radio value="INTEGRATION">外部接口中心（REST / SOAP）</el-radio>
            <el-radio value="SERVICE">平台内部微服务（@WorkflowListener）</el-radio>
          </el-radio-group>
        </el-form-item>

        <template v-if="form.targetType === 'INTEGRATION'">
          <el-form-item label="外部接口" required>
            <el-select
              v-model="form.endpointCode"
              filterable
              style="width: 100%"
              placeholder="选择在「集成中心 → 外部接口管理」中维护的接口"
              no-data-text="暂无启用中的外部接口，请先前往「集成中心」创建"
            >
              <el-option
                v-for="ep in integrationEndpoints"
                :key="ep.endpointCode"
                :label="`[${ep.protocol}] ${ep.systemName} / ${ep.endpointName} (${ep.endpointCode})`"
                :value="ep.endpointCode"
              />
            </el-select>
          </el-form-item>
        </template>

        <template v-else>
          <el-form-item label="目标微服务" required>
            <el-select
              v-model="form.targetService"
              filterable
              allow-create
              style="width: 100%"
              placeholder="选择或输入目标微服务名"
              @change="handleServiceChange"
            >
              <el-option v-for="svc in services" :key="svc" :label="svc" :value="svc" />
            </el-select>
          </el-form-item>
          <el-form-item label="处理器编码" required>
            <el-select
              v-model="form.handlerCode"
              filterable
              allow-create
              :loading="loadingHandlers"
              style="width: 100%"
              placeholder="选择该服务已注册的 @WorkflowListener，或手动输入编码"
              no-data-text="目标服务暂未注册 @WorkflowListener，可手动输入编码"
            >
              <el-option
                v-for="h in serviceHandlers"
                :key="h.code"
                :label="`${h.name} (${h.code})`"
                :value="h.code"
              />
            </el-select>
          </el-form-item>
        </template>

        <el-form-item label="执行方式">
          <el-radio-group v-model="form.execMode">
            <el-radio value="SYNC">同步执行（支持业务阻断与变量回写）</el-radio>
            <el-radio value="ASYNC">异步执行（不阻塞审批响应）</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item label="失败策略">
          <el-radio-group v-model="form.failurePolicy">
            <el-radio value="BLOCK" :disabled="form.execMode === 'ASYNC'">阻断回滚（仅同步）</el-radio>
            <el-radio value="IGNORE">记录并继续</el-radio>
            <el-radio value="RETRY">失败可重试</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item label="扩展参数 JSON">
          <el-input
            v-model="form.extraParams"
            type="textarea"
            :rows="3"
            placeholder='选填，如 {"action": "APPROVE"}'
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="saveListener">确定</el-button>
      </template>
    </CudxDialog>
  </div>
</template>

<style scoped>
.listener-section {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid #e2e8f0;
}

.listener-section__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.listener-section__title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.listener-empty {
  font-size: 12px;
  color: #64748b;
  background: #f8fafc;
  border: 1px dashed #cbd5e1;
  border-radius: 6px;
  padding: 10px;
  line-height: 1.5;
}

.listener-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.listener-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 8px 10px;
  background: #ffffff;
}

.listener-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.listener-card__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.listener-card__target {
  margin-top: 6px;
  font-size: 12px;
  color: #334155;
  word-break: break-all;
}

.listener-card__name {
  font-weight: 600;
  color: #0f172a;
}

.listener-card__actions {
  margin-top: 6px;
  padding-top: 4px;
  border-top: 1px dashed #f1f5f9;
  display: flex;
  gap: 8px;
}
</style>
