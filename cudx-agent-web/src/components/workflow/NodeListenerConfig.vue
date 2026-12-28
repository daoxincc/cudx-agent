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
import { useDict } from '@/composables/useDict'
import { i18n } from '@/locales'
import { logWarn, withFallback } from '@/utils/errorLog'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import BizDictTag from '@/components/BizDictTag.vue'

const t = i18n.global.t

const props = defineProps<{
  modelValue?: WorkflowNodeListenerConfig[]
  nodeType: WorkflowNodeType
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: WorkflowNodeListenerConfig[]): void
}>()

const { items: dictItems } = useDict('wf_listener_event')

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
  const allowed: WorkflowListenerEventType[] =
    props.nodeType === 'APPROVAL'
      ? ['NODE_ENTER', 'TASK_CREATED', 'TASK_APPROVED', 'TASK_REJECTED', 'NODE_COMPLETE']
      : ['NODE_ENTER', 'NODE_COMPLETE']
  const opts = dictItems('wf_listener_event')
  return allowed.map((code) => ({
    value: code,
    label: opts.find((o) => o.value === code)?.label || code
  }))
})

async function loadMetadata() {
  try {
    const [svcs, eps] = await Promise.all([
      withFallback(workflowApi.listListenerServices(), [], 'NodeListenerConfig.listListenerServices'),
      withFallback(
        workflowApi.listListenerIntegrationEndpoints(),
        [],
        'NodeListenerConfig.listListenerIntegrationEndpoints'
      )
    ])
    services.value = svcs || []
    integrationEndpoints.value = eps || []
  } catch (err: unknown) {
    logWarn('NodeListenerConfig', '加载节点监听器元数据失败，已降级为空选项', err)
  }
}

async function handleServiceChange(serviceName: string) {
  serviceHandlers.value = []
  if (!serviceName) return
  loadingHandlers.value = true
  try {
    serviceHandlers.value = await workflowApi.listListenerHandlers(serviceName)
  } catch (err: unknown) {
    logWarn('NodeListenerConfig', `加载服务 [${serviceName}] 处理器列表失败`, err)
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
      // 请选择目标微服务并填写监听器处理器编码
      return ElMessage.warning(t('components.workflow.serviceRequired'))
    }
  } else if (!form.endpointCode.trim()) {
    // 请选择外部接口中心已维护的接口
    return ElMessage.warning(t('components.workflow.endpointRequired'))
  }
  if (form.extraParams.trim()) {
    try {
      JSON.parse(form.extraParams)
    } catch {
      // 扩展参数必须是合法 JSON 对象
      return ElMessage.warning(t('components.workflow.extraParamsInvalidJson'))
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
    return ep
      ? `[${ep.protocol}] ${ep.systemName} / ${ep.endpointName}`
      // 外部接口：{code}
      : t('components.workflow.externalEndpointPrefix', { code: item.endpointCode })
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
      <span class="listener-section__title">
        <!-- 业务监听（{count}） -->
        {{ t('components.workflow.sectionTitle', { count: listeners.length }) }}
      </span>
      <el-button type="primary" link size="small" :icon="Plus" @click="openAdd">
        <!-- 添加监听 -->
        {{ t('components.workflow.addListener') }}
      </el-button>
    </div>

    <div v-if="listeners.length === 0" class="listener-empty">
      <!-- 未配置监听；可绑定平台内部服务或「外部接口管理」中的 REST / SOAP 接口实现业务联动 -->
      {{ t('components.workflow.emptyListener') }}
    </div>

    <div v-else class="listener-list">
      <div v-for="(item, idx) in listeners" :key="item.id || idx" class="listener-card">
        <div class="listener-card__top">
          <div class="listener-card__tags">
            <BizDictTag code="wf_listener_event" :value="item.eventType" effect="light" />
            <BizDictTag code="wf_listener_exec_mode" :value="item.execMode" effect="plain" />
            <BizDictTag code="wf_listener_failure_policy" :value="item.failurePolicy" effect="plain" />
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
          <el-button size="small" type="primary" link :icon="Edit" @click="openEdit(idx)">
            <!-- 编辑 -->
            {{ t('common.edit') }}
          </el-button>
          <el-button size="small" type="danger" link :icon="Delete" @click="removeListener(idx)">
            <!-- 删除 -->
            {{ t('common.delete') }}
          </el-button>
        </div>
      </div>
    </div>

    <!-- 编辑业务监听器 / 添加业务监听器 -->
    <CudxDialog
      v-model="dialogVisible"
      :title="editingIndex >= 0 ? t('components.workflow.editDialogTitle') : t('components.workflow.addDialogTitle')"
      width="560px"
    >
      <el-form label-width="130px">
        <!-- 监听名称 -->
        <el-form-item :label="t('components.workflow.nameLabel')">
          <!-- 选填，如 同步更新订单状态 -->
          <el-input v-model="form.name" :placeholder="t('components.workflow.namePlaceholder')" />
        </el-form-item>
        <!-- 触发时机 -->
        <el-form-item :label="t('components.workflow.eventTypeLabel')" required>
          <el-select v-model="form.eventType" style="width: 100%">
            <el-option
              v-for="ev in availableEvents"
              :key="ev.value"
              :label="ev.label"
              :value="ev.value"
            />
          </el-select>
        </el-form-item>
        <!-- 联动方式 -->
        <el-form-item :label="t('components.workflow.targetTypeLabel')" required>
          <el-radio-group v-model="form.targetType">
            <!-- 外部接口中心（REST / SOAP） -->
            <el-radio value="INTEGRATION">{{ t('components.workflow.targetTypeIntegration') }}</el-radio>
            <!-- 平台内部微服务（@WorkflowListener） -->
            <el-radio value="SERVICE">{{ t('components.workflow.targetTypeService') }}</el-radio>
          </el-radio-group>
        </el-form-item>

        <template v-if="form.targetType === 'INTEGRATION'">
          <!-- 外部接口 -->
          <el-form-item :label="t('components.workflow.endpointLabel')" required>
            <!-- 选择在「集成中心 → 外部接口管理」中维护的接口 / 暂无启用中的外部接口，请先前往「集成中心」创建 -->
            <el-select
              v-model="form.endpointCode"
              filterable
              style="width: 100%"
              :placeholder="t('components.workflow.endpointPlaceholder')"
              :no-data-text="t('components.workflow.endpointNoData')"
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
          <!-- 目标微服务 -->
          <el-form-item :label="t('components.workflow.targetServiceLabel')" required>
            <!-- 选择或输入目标微服务名 -->
            <el-select
              v-model="form.targetService"
              filterable
              allow-create
              style="width: 100%"
              :placeholder="t('components.workflow.targetServicePlaceholder')"
              @change="handleServiceChange"
            >
              <el-option v-for="svc in services" :key="svc" :label="svc" :value="svc" />
            </el-select>
          </el-form-item>
          <!-- 处理器编码 -->
          <el-form-item :label="t('components.workflow.handlerCodeLabel')" required>
            <!-- 选择该服务已注册的 @WorkflowListener，或手动输入编码 / 目标服务暂未注册 @WorkflowListener，可手动输入编码 -->
            <el-select
              v-model="form.handlerCode"
              filterable
              allow-create
              :loading="loadingHandlers"
              style="width: 100%"
              :placeholder="t('components.workflow.handlerCodePlaceholder')"
              :no-data-text="t('components.workflow.handlerCodeNoData')"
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

        <!-- 执行方式 -->
        <el-form-item :label="t('components.workflow.execModeLabel')">
          <BizDictRadio v-model="form.execMode" code="wf_listener_exec_mode" />
        </el-form-item>

        <!-- 失败策略 -->
        <el-form-item :label="t('components.workflow.failurePolicyLabel')">
          <BizDictRadio
            v-model="form.failurePolicy"
            code="wf_listener_failure_policy"
            :disabled-values="form.execMode === 'ASYNC' ? ['BLOCK'] : []"
          />
        </el-form-item>

        <!-- 扩展参数 JSON -->
        <el-form-item :label="t('components.workflow.extraParamsLabel')">
          <!-- 选填，如 {"action": "APPROVE"} -->
          <el-input
            v-model="form.extraParams"
            type="textarea"
            :rows="3"
            :placeholder="t('components.workflow.extraParamsPlaceholder')"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <!-- 取消 -->
        <el-button @click="dialogVisible = false">{{ t('common.cancel') }}</el-button>
        <!-- 确认 -->
        <el-button type="primary" @click="saveListener">{{ t('common.confirm') }}</el-button>
      </template>
    </CudxDialog>
  </div>
</template>

<style scoped>
.listener-section {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--cudx-border-color);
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
  color: var(--cudx-text-heading);
}

.listener-empty {
  font-size: 12px;
  color: var(--cudx-text-muted);
  background: var(--cudx-bg-subtle);
  border: 1px dashed var(--cudx-border-strong);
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
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  padding: 8px 10px;
  background: var(--cudx-bg-surface);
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
  color: var(--cudx-text-regular);
  word-break: break-all;
}

.listener-card__name {
  font-weight: 600;
  color: var(--cudx-text-primary);
}

.listener-card__actions {
  margin-top: 6px;
  padding-top: 4px;
  border-top: 1px dashed var(--cudx-border-lighter);
  display: flex;
  gap: 8px;
}
</style>
