<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { FieldPermission } from '@/api/workflow'
import { FIELD_PERMISSION_OPTIONS, type FormFieldItem } from '@/utils/workflowForm'
import type { WorkflowFlowNode } from './flowTypes'

const props = defineProps<{
  selectedNode: WorkflowFlowNode | null
  allFormFields: FormFieldItem[]
}>()

const emit = defineEmits<{
  'go-form-design': []
}>()

const { t } = useI18n()

const canConfigFieldPerm = computed(
  () =>
    props.selectedNode?.data?.nodeType === 'START' ||
    props.selectedNode?.data?.nodeType === 'APPROVAL'
)

const defaultPerm = computed<FieldPermission>(() =>
  props.selectedNode?.data?.nodeType === 'START' ? 'EDIT' : 'READONLY'
)

function getPermission(field: string): FieldPermission {
  if (!props.selectedNode) return 'READONLY'
  const map = props.selectedNode.data.config?.fieldPermissions as
    | Record<string, FieldPermission>
    | undefined
  return map?.[field] || defaultPerm.value
}

function setPermission(field: string, perm: FieldPermission) {
  if (!props.selectedNode) return
  if (!props.selectedNode.data.config) props.selectedNode.data.config = {}
  if (!props.selectedNode.data.config.fieldPermissions) {
    props.selectedNode.data.config.fieldPermissions = {}
  }
  props.selectedNode.data.config.fieldPermissions[field] = perm
}

function setAllPermissions(perm: FieldPermission) {
  if (!props.selectedNode) return
  if (!props.selectedNode.data.config) props.selectedNode.data.config = {}
  const next: Record<string, FieldPermission> = {}
  for (const f of props.allFormFields) {
    next[f.field] = perm
  }
  props.selectedNode.data.config.fieldPermissions = next
}
</script>

<template>
  <div v-if="!selectedNode" class="inspector-body">
    <!-- 请先在画布中选中「开始」或「人工审批」节点 -->
    <el-empty :description="t('workflow.nodeConfig.fieldPerm.selectNodeTip')" :image-size="60" />
  </div>
  <div v-else-if="!canConfigFieldPerm" class="inspector-body">
    <!-- 仅「开始」与「人工审批」节点支持配置字段显隐与编辑权限 -->
    <el-empty :description="t('workflow.nodeConfig.fieldPerm.unsupportedNodeTip')" :image-size="60" />
  </div>
  <div v-else-if="allFormFields.length === 0" class="inspector-body">
    <!-- 尚未配置任何表单字段 -->
    <el-empty :description="t('workflow.nodeConfig.fieldPerm.noFieldsTip')" :image-size="60">
      <!-- 前往表单设计 -->
      <el-button type="primary" @click="emit('go-form-design')">{{ t('workflow.nodeConfig.fieldPerm.goFormDesign') }}</el-button>
    </el-empty>
  </div>
  <div v-else class="inspector-body">
    <div class="perm-tip">
      <!-- 当前节点： / （未显式配置的字段默认{perm}） / 可修改 / 只读 -->
      {{ t('workflow.nodeConfig.fieldPerm.currentNodePrefix') }}<strong>{{ selectedNode.data.label }}</strong>{{
        t('workflow.nodeConfig.fieldPerm.defaultPermHint', {
          perm: defaultPerm === 'EDIT' ? t('workflow.nodeConfig.fieldPerm.defaultEditable') : t('workflow.nodeConfig.fieldPerm.defaultReadonly')
        })
      }}
    </div>
    <div class="perm-batch-bar">
      <!-- 批量设置： -->
      <span>{{ t('workflow.nodeConfig.fieldPerm.batchSet') }}</span>
      <!-- 全可改 -->
      <el-button link type="primary" size="small" @click="setAllPermissions('EDIT')">{{ t('workflow.nodeConfig.fieldPerm.allEdit') }}</el-button>
      <!-- 全只读 -->
      <el-button link type="info" size="small" @click="setAllPermissions('READONLY')">{{ t('workflow.nodeConfig.fieldPerm.allReadonly') }}</el-button>
      <!-- 全隐藏 -->
      <el-button link type="warning" size="small" @click="setAllPermissions('HIDDEN')">{{ t('workflow.nodeConfig.fieldPerm.allHidden') }}</el-button>
    </div>
    <div v-for="field in allFormFields" :key="field.id" class="perm-row">
      <div class="perm-row__meta">
        <span class="perm-row__label" :title="field.label">{{ field.label }}</span>
        <span class="perm-row__code">{{ field.field }}</span>
      </div>
      <el-select
        :model-value="getPermission(field.field)"
        size="small"
        style="width: 108px"
        @update:model-value="(val: FieldPermission) => setPermission(field.field, val)"
      >
        <el-option
          v-for="opt in FIELD_PERMISSION_OPTIONS"
          :key="opt.value"
          :label="t(`workflow.nodeConfig.fieldPerm.options.${opt.value}`)"
          :value="opt.value"
        />
      </el-select>
    </div>
  </div>
</template>

<style scoped>
.inspector-body {
  padding: 14px;
}

.perm-tip {
  font-size: 12px;
  color: var(--cudx-text-secondary);
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  padding: 8px 10px;
  margin-bottom: 10px;
  line-height: 1.5;
}

.perm-batch-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--cudx-text-muted);
  margin-bottom: 10px;
}

.perm-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  background: var(--cudx-bg-subtle);
  margin-bottom: 8px;
}

.perm-row__meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.perm-row__label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--cudx-text-heading);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.perm-row__code {
  font-size: 11px;
  color: var(--cudx-text-muted);
  font-family: ui-monospace, SFMono-Regular, monospace;
}
</style>
