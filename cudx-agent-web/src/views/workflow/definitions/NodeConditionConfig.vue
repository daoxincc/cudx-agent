<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { Delete, Plus } from '@element-plus/icons-vue'
import type { WorkflowConditionBranch } from '@/api/workflow'

defineProps<{
  branches: WorkflowConditionBranch[]
}>()

const emit = defineEmits<{
  add: []
  remove: [index: number]
}>()

const { t } = useI18n()
</script>

<template>
  <div class="branch-header">
    <span>{{ t('workflow.nodeConfig.condition.header') }}</span>
    <el-button type="primary" link size="small" :icon="Plus" @click="emit('add')">{{ t('workflow.nodeConfig.condition.addBranch') }}</el-button>
  </div>
  <div v-for="(branch, idx) in branches" :key="branch.id" class="branch-card">
    <div class="branch-card__top">
      <el-input v-model="branch.label" size="small" :placeholder="t('workflow.nodeConfig.condition.branchNamePlaceholder')" />
      <el-button
        v-if="!branch.isDefault"
        type="danger"
        link
        size="small"
        :icon="Delete"
        @click="emit('remove', idx)"
      />
    </div>
    <template v-if="!branch.isDefault">
      <el-input
        v-model="branch.expression"
        size="small"
        :placeholder="t('workflow.nodeConfig.condition.expressionPlaceholder')"
      />
      <div class="branch-card__expr">
        <el-select v-model="branch.operator" size="small" style="width: 110px">
          <el-option :label="t('workflow.nodeConfig.condition.operators.EQ')" value="EQ" />
          <el-option :label="t('workflow.nodeConfig.condition.operators.NE')" value="NE" />
          <el-option :label="t('workflow.nodeConfig.condition.operators.GT')" value="GT" />
          <el-option :label="t('workflow.nodeConfig.condition.operators.GTE')" value="GTE" />
          <el-option :label="t('workflow.nodeConfig.condition.operators.LT')" value="LT" />
          <el-option :label="t('workflow.nodeConfig.condition.operators.LTE')" value="LTE" />
          <el-option :label="t('workflow.nodeConfig.condition.operators.CONTAINS')" value="CONTAINS" />
          <el-option :label="t('workflow.nodeConfig.condition.operators.NOT_EMPTY')" value="NOT_EMPTY" />
        </el-select>
        <el-input v-model="branch.value" size="small" :placeholder="t('workflow.nodeConfig.condition.valuePlaceholder')" />
      </div>
    </template>
    <div v-else class="branch-default-tip">{{ t('workflow.nodeConfig.condition.defaultTip') }}</div>
  </div>
</template>

<style scoped>
.branch-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--cudx-text-regular);
  margin-bottom: 10px;
}

.branch-card {
  padding: 10px;
  border-radius: 8px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 10px;
}

.branch-card__top,
.branch-card__expr {
  display: flex;
  align-items: center;
  gap: 6px;
}

.branch-default-tip {
  font-size: 11.5px;
  color: var(--cudx-text-muted);
}
</style>
