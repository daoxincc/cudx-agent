<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import type { DataChangeAuditItem } from '@/api/audit'

const { t } = useI18n()

const emit = defineEmits<{
  (e: 'jump-trace', traceId: string): void
}>()

const visible = ref(false)
const currentRow = ref<DataChangeAuditItem | null>(null)

function open(row: DataChangeAuditItem) {
  currentRow.value = row
  visible.value = true
}

function diffRowClass(changeType: string) {
  if (changeType === 'ADDED') return 'diff-added'
  if (changeType === 'REMOVED') return 'diff-removed'
  return 'diff-modified'
}

function formatVal(v: unknown) {
  if (v === null || v === undefined) return 'null'
  return typeof v === 'object' ? JSON.stringify(v) : String(v)
}

function onClickTrace(traceId: string) {
  visible.value = false
  emit('jump-trace', traceId)
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" :title="t('ops.audit.dataChanges.detailTitle')" size="1040px">
    <template v-if="currentRow">
      <el-descriptions :column="2" border size="small" style="margin-bottom: 14px">
        <el-descriptions-item :label="t('ops.audit.dataChanges.bizTableLabel')">
          <span class="inline-meta">
            <BizDictTag code="audit_biz_module" :value="currentRow.bizModule" effect="plain" />
            <span class="mono">{{ currentRow.bizTable }}</span>
          </span>
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.audit.dataChanges.colAction')">
          <BizDictTag code="audit_change_action" :value="currentRow.action" />
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.audit.dataChanges.bizId')">{{ currentRow.bizId || '-' }}</el-descriptions-item>
        <el-descriptions-item :label="t('ops.audit.dataChanges.actorType')">
          <span class="inline-meta">
            <BizDictTag code="audit_operator_type" :value="currentRow.actorType" effect="plain" />
            <span>{{ currentRow.actorName || '-' }}</span>
          </span>
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.audit.dataChanges.clientIp')">{{ currentRow.clientIp || '-' }}</el-descriptions-item>
        <el-descriptions-item label="TraceId">
          <CudxCopyText
            :text="currentRow.traceId"
            label="TraceId"
            :clickable="currentRow.actorType === 'AGENT'"
            :click-tooltip="t('ops.audit.clickToViewAgentTrace')"
            @click="onClickTrace"
          />
        </el-descriptions-item>
        <el-descriptions-item :label="t('ops.audit.dataChanges.requestUri')" :span="2">{{ currentRow.requestUri || '-' }}</el-descriptions-item>
        <el-descriptions-item :label="t('ops.audit.dataChanges.ticketOrReason')" :span="2">{{ currentRow.ticketNo || currentRow.reason || '-' }}</el-descriptions-item>
        <el-descriptions-item :label="t('ops.audit.sha256Hash')" :span="2">
          <CudxCopyText :text="currentRow.recordHash" :label="t('ops.audit.sha256Hash')" />
        </el-descriptions-item>
      </el-descriptions>

      <div v-if="currentRow.executedSql" class="sql-block-wrap">
        <CudxCodeBlock
          :title="t('ops.audit.dataChanges.executedSqlTitle')"
          :copy-label="t('ops.audit.dataChanges.executedSqlCopy')"
          :content="currentRow.executedSql"
          max-height="180px"
        >
          <template #header-extra>
            <el-tag
              v-if="currentRow.affectedRows !== null && currentRow.affectedRows !== undefined"
              size="small"
              type="info"
              effect="plain"
            >
              {{ t('ops.audit.dataChanges.affectedRows', { count: currentRow.affectedRows }) }}
            </el-tag>
          </template>
        </CudxCodeBlock>
      </div>

      <template v-if="currentRow.beforeData || currentRow.afterData || (currentRow.changedFields && currentRow.changedFields.length > 0)">
        <div class="section-title">{{ t('ops.audit.dataChanges.fieldDiffTitle') }}</div>
        <div class="diff-table-wrap">
          <table class="diff-table">
            <thead>
              <tr>
                <th style="width: 180px">{{ t('ops.audit.dataChanges.colFieldName') }}</th>
                <th style="width: 100px">{{ t('ops.audit.dataChanges.colChangeType') }}</th>
                <th>{{ t('ops.audit.dataChanges.colBefore') }}</th>
                <th>{{ t('ops.audit.dataChanges.colAfter') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="item in currentRow.changedFields"
                :key="item.field"
                :class="diffRowClass(item.changeType)"
              >
                <td class="mono">{{ item.field }}</td>
                <td>{{ item.changeType }}</td>
                <td class="mono break-all">{{ formatVal(item.beforeValue) }}</td>
                <td class="mono break-all">{{ formatVal(item.afterValue) }}</td>
              </tr>
              <tr v-if="!currentRow.changedFields || currentRow.changedFields.length === 0">
                <td colspan="4" style="text-align: center; color: #9ca3af">{{ t('ops.audit.dataChanges.noFieldDiff') }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="snapshot-grid">
          <CudxCodeBlock
            :title="t('ops.audit.dataChanges.beforeSnapshotTitle')"
            :copy-label="t('ops.audit.dataChanges.beforeSnapshotCopy')"
            :content="currentRow.beforeData"
            format-json
            empty-text="null"
            max-height="200px"
          />
          <CudxCodeBlock
            :title="t('ops.audit.dataChanges.afterSnapshotTitle')"
            :copy-label="t('ops.audit.dataChanges.afterSnapshotCopy')"
            :content="currentRow.afterData"
            format-json
            empty-text="null"
            max-height="200px"
          />
        </div>
      </template>
      <div v-else-if="currentRow.executedSql" class="sql-only-hint">
        {{ t('ops.audit.dataChanges.sqlOnlyHint') }}
      </div>
    </template>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.inline-meta {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--cudx-text-regular);
  margin: 12px 0 6px;
}
.sql-block-wrap {
  margin-top: 12px;
}
.diff-table-wrap {
  max-height: 220px;
  overflow: auto;
  border: 1px solid var(--cudx-border-light);
  border-radius: 6px;
}
.diff-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}
.diff-table th,
.diff-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--cudx-border-light);
  text-align: left;
  vertical-align: top;
}
.diff-table th {
  background: var(--cudx-bg-subtle);
  font-weight: 600;
}
.diff-added {
  background: var(--cudx-success-bg);
}
.diff-modified {
  background: var(--cudx-warning-bg);
}
.diff-removed {
  background: var(--cudx-danger-bg);
}
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
.break-all {
  word-break: break-all;
}
.snapshot-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  margin-top: 12px;
}
.sql-only-hint {
  margin-top: 12px;
  padding: 10px 12px;
  background: var(--cudx-bg-subtle);
  border: 1px dashed var(--cudx-border-strong);
  border-radius: 6px;
  font-size: 12px;
  color: var(--cudx-text-muted);
}
</style>
