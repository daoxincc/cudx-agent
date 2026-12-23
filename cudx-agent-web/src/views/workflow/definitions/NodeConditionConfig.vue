<script setup lang="ts">
import { Delete, Plus } from '@element-plus/icons-vue'
import type { WorkflowConditionBranch } from '../../../api/workflow'

defineProps<{
  branches: WorkflowConditionBranch[]
}>()

const emit = defineEmits<{
  add: []
  remove: [index: number]
}>()
</script>

<template>
  <div class="branch-header">
    <span>分支规则列表</span>
    <el-button type="primary" link size="small" :icon="Plus" @click="emit('add')">添加分支</el-button>
  </div>
  <div v-for="(branch, idx) in branches" :key="branch.id" class="branch-card">
    <div class="branch-card__top">
      <el-input v-model="branch.label" size="small" placeholder="分支名称" />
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
        placeholder="变量路径，如 start.amount 或 ai_1.riskLevel"
      />
      <div class="branch-card__expr">
        <el-select v-model="branch.operator" size="small" style="width: 110px">
          <el-option label="等于" value="EQ" />
          <el-option label="不等于" value="NE" />
          <el-option label="大于" value="GT" />
          <el-option label="大于等于" value="GTE" />
          <el-option label="小于" value="LT" />
          <el-option label="小于等于" value="LTE" />
          <el-option label="包含" value="CONTAINS" />
          <el-option label="非空" value="NOT_EMPTY" />
        </el-select>
        <el-input v-model="branch.value" size="small" placeholder="期望值" />
      </div>
    </template>
    <div v-else class="branch-default-tip">未命中上述任何条件时自动走此默认分支</div>
  </div>
</template>

<style scoped>
.branch-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 600;
  color: #334155;
  margin-bottom: 10px;
}

.branch-card {
  padding: 10px;
  border-radius: 8px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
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
  color: #64748b;
}
</style>
