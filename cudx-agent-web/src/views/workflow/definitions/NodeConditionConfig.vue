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
    <!-- 分支规则列表 -->
    <span>{{ t('workflow.nodeConfig.condition.header') }}</span>
    <!-- 添加分支 -->
    <el-button type="primary" link size="small" :icon="Plus" @click="emit('add')">{{ t('workflow.nodeConfig.condition.addBranch') }}</el-button>
  </div>
  <div v-for="(branch, idx) in branches" :key="branch.id" class="branch-card">
    <div class="branch-card__top">
      <!-- 分支名称 -->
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
      <!-- 变量路径，如 start.amount 或 ai_1.riskLevel -->
      <el-input
        v-model="branch.expression"
        size="small"
        :placeholder="t('workflow.nodeConfig.condition.expressionPlaceholder')"
      />
      <div class="branch-card__expr">
        <el-select v-model="branch.operator" size="small" style="width: 110px">
          <!-- 等于 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.EQ')" value="EQ" />
          <!-- 不等于 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.NE')" value="NE" />
          <!-- 大于 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.GT')" value="GT" />
          <!-- 大于等于 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.GTE')" value="GTE" />
          <!-- 小于 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.LT')" value="LT" />
          <!-- 小于等于 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.LTE')" value="LTE" />
          <!-- 包含 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.CONTAINS')" value="CONTAINS" />
          <!-- 为空 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.EMPTY')" value="EMPTY" />
          <!-- 非空 -->
          <el-option :label="t('workflow.nodeConfig.condition.operators.NOT_EMPTY')" value="NOT_EMPTY" />
        </el-select>
        <!-- 期望值（EMPTY / NOT_EMPTY 为单参数运算符，无需比较值） -->
        <el-input
          v-if="branch.operator !== 'EMPTY' && branch.operator !== 'NOT_EMPTY'"
          v-model="branch.value"
          size="small"
          :placeholder="t('workflow.nodeConfig.condition.valuePlaceholder')"
        />
      </div>
    </template>
    <!-- 未命中上述任何条件时自动走此默认分支 -->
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
