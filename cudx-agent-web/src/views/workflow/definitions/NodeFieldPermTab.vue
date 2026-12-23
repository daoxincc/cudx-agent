<script setup lang="ts">
import { computed } from 'vue'
import type { Node } from '@xyflow/vue'
import type { FieldPermission } from '../../../api/workflow'
import { FIELD_PERMISSION_OPTIONS, type FormFieldItem } from '../../../utils/workflowForm'

const props = defineProps<{
  selectedNode: Node | null
  allFormFields: FormFieldItem[]
}>()

const emit = defineEmits<{
  'go-form-design': []
}>()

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
    <el-empty description="请先在画布中选中「开始」或「人工审批」节点" :image-size="60" />
  </div>
  <div v-else-if="!canConfigFieldPerm" class="inspector-body">
    <el-empty description="仅「开始」与「人工审批」节点支持配置字段显隐与编辑权限" :image-size="60" />
  </div>
  <div v-else-if="allFormFields.length === 0" class="inspector-body">
    <el-empty description="尚未配置任何表单字段" :image-size="60">
      <el-button type="primary" size="small" @click="emit('go-form-design')">前往表单设计</el-button>
    </el-empty>
  </div>
  <div v-else class="inspector-body">
    <div class="perm-tip">
      当前节点：<strong>{{ selectedNode.data.label }}</strong>（未显式配置的字段默认
      {{ defaultPerm === 'EDIT' ? '可修改' : '只读' }}）
    </div>
    <div class="perm-batch-bar">
      <span>批量设置：</span>
      <el-button link type="primary" size="small" @click="setAllPermissions('EDIT')">全可改</el-button>
      <el-button link type="info" size="small" @click="setAllPermissions('READONLY')">全只读</el-button>
      <el-button link type="warning" size="small" @click="setAllPermissions('HIDDEN')">全隐藏</el-button>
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
          :label="opt.label"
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
  color: #475569;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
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
  color: #64748b;
  margin-bottom: 10px;
}

.perm-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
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
  color: #1e293b;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.perm-row__code {
  font-size: 11px;
  color: #64748b;
  font-family: ui-monospace, SFMono-Regular, monospace;
}
</style>
