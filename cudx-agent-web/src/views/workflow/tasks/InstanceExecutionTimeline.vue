<script setup lang="ts">
import type { WorkflowNodeExecution } from '../../../api/workflow'
import { formatDateTime } from '../../../utils/date'

interface FormChangeItem {
  field: string
  label: string
  oldValue: unknown
  newValue: unknown
}

interface FormChangeEntry {
  operatorName: string
  handledAt: string
  changes: FormChangeItem[]
}

defineProps<{
  executions: WorkflowNodeExecution[]
  showExecutionJson: boolean
  statusLabel: Record<string, string>
  statusTagType: (status: string) => 'success' | 'warning' | 'danger' | 'info'
}>()

function parseOutputObject(raw?: string): Record<string, unknown> {
  if (!raw || raw === '{}') return {}
  try {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : {}
  } catch {
    return {}
  }
}

function extractFormChanges(exec: WorkflowNodeExecution): FormChangeEntry[] {
  const obj = parseOutputObject(exec.outputData)
  return Array.isArray(obj.formChanges) ? (obj.formChanges as FormChangeEntry[]) : []
}

function formatNonChangeOutput(exec: WorkflowNodeExecution): string {
  const obj = parseOutputObject(exec.outputData)
  const rest = { ...obj }
  delete rest.formChanges
  if (Object.keys(rest).length === 0) return ''
  return JSON.stringify(rest, null, 2)
}

function formatChangeVal(val: unknown): string {
  if (val === undefined || val === null || val === '') return '（空）'
  if (Array.isArray(val)) return val.join('、')
  if (typeof val === 'boolean') return val ? '是' : '否'
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
}
</script>

<template>
  <el-timeline>
    <el-timeline-item
      v-for="exec in executions"
      :key="exec.id"
      :type="statusTagType(exec.status)"
      :timestamp="`${formatDateTime(exec.startedAt)} · 耗时 ${exec.durationMs}ms`"
    >
      <div class="exec-card">
        <div class="exec-card__header">
          <strong>{{ exec.nodeName }}</strong>
          <el-tag size="small" effect="plain">{{ exec.nodeType }}</el-tag>
          <el-tag :type="statusTagType(exec.status)" size="small">
            {{ statusLabel[exec.status] || exec.status }}
          </el-tag>
        </div>

        <template v-if="showExecutionJson">
          <div
            v-for="(entry, eIdx) in extractFormChanges(exec)"
            :key="eIdx"
            class="change-audit-box"
          >
            <div class="change-audit-box__title">
              表单修改留痕 · {{ entry.operatorName }}（{{ formatDateTime(entry.handledAt) }}）
            </div>
            <div v-for="(chg, cIdx) in entry.changes" :key="cIdx" class="change-audit-row">
              <span class="change-field">{{ chg.label || chg.field }}：</span>
              <span class="change-old">{{ formatChangeVal(chg.oldValue) }}</span>
              <span class="change-arrow">→</span>
              <span class="change-new">{{ formatChangeVal(chg.newValue) }}</span>
            </div>
          </div>

          <pre v-if="formatNonChangeOutput(exec)" class="exec-json">{{ formatNonChangeOutput(exec) }}</pre>
        </template>
        <div v-if="exec.errorMessage" class="exec-error">{{ exec.errorMessage }}</div>
      </div>
    </el-timeline-item>
  </el-timeline>
</template>

<style scoped>
.exec-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  background: #f8fafc;
}

.exec-card__header {
  display: flex;
  align-items: center;
  gap: 8px;
}

.change-audit-box {
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 6px;
  background: #fffbeb;
  border: 1px solid #fde68a;
}

.change-audit-box__title {
  font-size: 12px;
  font-weight: 600;
  color: #92400e;
  margin-bottom: 4px;
}

.change-audit-row {
  font-size: 12px;
  line-height: 1.6;
  color: #334155;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
}

.change-field {
  font-weight: 600;
}

.change-old {
  color: #64748b;
  text-decoration: line-through;
}

.change-arrow {
  color: #94a3b8;
}

.change-new {
  color: #059669;
  font-weight: 600;
}

.exec-json {
  margin: 8px 0 0;
  padding: 8px 10px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-size: 12px;
  overflow-x: auto;
  line-height: 1.5;
}

.exec-error {
  margin-top: 6px;
  color: #dc2626;
  font-size: 12.5px;
}
</style>
