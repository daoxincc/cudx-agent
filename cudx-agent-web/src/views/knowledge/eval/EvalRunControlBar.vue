<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { Delete, Download, List, Refresh, VideoPause } from '@element-plus/icons-vue'
import type { RagEvalDataset, RagEvalRun } from '@/api/ragEval'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { formatDateTime } from '@/utils/date'

defineProps<{
  datasets: RagEvalDataset[]
  runs: RagEvalRun[]
  activeDataset: RagEvalDataset | null
  activeRun: RagEvalRun | null
  loadingRuns: boolean
  isRunInProgress: boolean
  runProgress: number
  exporting: boolean
}>()

const activeDatasetId = defineModel<string>('activeDatasetId', { default: '' })
const activeRunId = defineModel<string>('activeRunId', { default: '' })

const emit = defineEmits<{
  datasetChange: []
  runChange: []
  manageQueries: []
  deleteDataset: []
  cancelRun: []
  refreshRun: []
  exportJsonl: []
  deleteRun: []
}>()

const { t } = useI18n()
</script>

<template>
  <div class="control-bar">
    <div class="selector-group">
      <!-- 评测集 -->
      <span class="bar-label">{{ t('knowledge.eval.datasetLabel') }}</span>
      <!-- 请选择或新建评测集 -->
      <el-select
        v-model="activeDatasetId"
        :placeholder="t('knowledge.eval.selectOrCreateDataset')"
        filterable
        style="width: 240px"
        @change="emit('datasetChange')"
      >
        <!-- {name} ({count}条) -->
        <el-option
          v-for="ds in datasets"
          :key="ds.id"
          :label="t('knowledge.eval.datasetOptionLabel', { name: ds.name, count: ds.queryCount })"
          :value="ds.id"
        />
      </el-select>
      <el-button v-if="activeDataset" :icon="List" @click="emit('manageQueries')">
        <!-- 管理条目 -->
        {{ t('knowledge.eval.manageQueriesBtn') }}
      </el-button>
      <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
        <el-button v-if="activeDataset" link type="danger" :icon="Delete" @click="emit('deleteDataset')">
          <!-- 删除 -->
          {{ t('common.delete') }}
        </el-button>
      </AuthPermission>
    </div>

    <div class="selector-group">
      <!-- 实验批次 -->
      <span class="bar-label">{{ t('knowledge.eval.runBatchLabel') }}</span>
      <!-- 暂无实验记录 -->
      <el-select
        v-model="activeRunId"
        v-loading="loadingRuns"
        :placeholder="t('knowledge.eval.noRunsPlaceholder')"
        filterable
        style="width: 280px"
        @change="emit('runChange')"
      >
        <el-option
          v-for="r in runs"
          :key="r.id"
          :label="`${r.runName} (${formatDateTime(r.createdAt)})`"
          :value="r.id"
        />
      </el-select>
      <BizDictTag v-if="activeRun" code="rag_eval_run_status" :value="activeRun.status" />
    </div>

    <div v-if="activeRun" class="run-actions">
      <el-progress
        v-if="isRunInProgress"
        :percentage="runProgress"
        :stroke-width="10"
        style="width: 140px"
      />
      <AuthPermission v-if="isRunInProgress" :perm="['kb:eval:run', 'kb:eval:manage', 'kb:manage']">
        <!-- 取消 -->
        <el-button :icon="VideoPause" type="warning" plain @click="emit('cancelRun')">
          {{ t('common.cancel') }}
        </el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" @click="emit('refreshRun')">{{ t('common.refresh') }}</el-button>
      <el-button :icon="Download" :loading="exporting" @click="emit('exportJsonl')">
        <!-- 导出 JSONL -->
        {{ t('knowledge.eval.exportJsonlBtn') }}
      </el-button>
      <AuthPermission :perm="['kb:eval:manage', 'kb:manage']">
        <el-button link type="danger" :icon="Delete" @click="emit('deleteRun')">
          <!-- 删除实验 -->
          {{ t('knowledge.eval.deleteRunBtn') }}
        </el-button>
      </AuthPermission>
    </div>
  </div>
</template>

<style scoped>
.control-bar {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
  flex-shrink: 0;
}

.selector-group {
  display: flex;
  align-items: center;
  gap: 8px;
}

.bar-label {
  font-size: 13px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

.run-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
