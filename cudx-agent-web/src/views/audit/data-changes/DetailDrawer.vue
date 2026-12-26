<script setup lang="ts">
import { ref } from 'vue'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import type { DataChangeAuditItem } from '@/api/audit'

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
  <CudxDrawer v-model="visible" title="数据变更详情（敏感字段已脱敏）" size="1040px">
    <template v-if="currentRow">
      <el-descriptions :column="2" border size="small" style="margin-bottom: 14px">
        <el-descriptions-item label="业务表">
          <span class="inline-meta">
            <BizDictTag code="audit_biz_module" :value="currentRow.bizModule" effect="plain" />
            <span class="mono">{{ currentRow.bizTable }}</span>
          </span>
        </el-descriptions-item>
        <el-descriptions-item label="动作">
          <BizDictTag code="audit_change_action" :value="currentRow.action" />
        </el-descriptions-item>
        <el-descriptions-item label="业务单据 ID">{{ currentRow.bizId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="操作主体">
          <span class="inline-meta">
            <BizDictTag code="audit_operator_type" :value="currentRow.actorType" effect="plain" />
            <span>{{ currentRow.actorName || '-' }}</span>
          </span>
        </el-descriptions-item>
        <el-descriptions-item label="客户端 IP">{{ currentRow.clientIp || '-' }}</el-descriptions-item>
        <el-descriptions-item label="TraceId">
          <CudxCopyText
            :text="currentRow.traceId"
            label="TraceId"
            :clickable="currentRow.actorType === 'AGENT'"
            click-tooltip="点击查看关联的 Agent 审计轨迹"
            @click="onClickTrace"
          />
        </el-descriptions-item>
        <el-descriptions-item label="请求路径" :span="2">{{ currentRow.requestUri || '-' }}</el-descriptions-item>
        <el-descriptions-item label="工单 / 原因" :span="2">{{ currentRow.ticketNo || currentRow.reason || '-' }}</el-descriptions-item>
        <el-descriptions-item label="SHA-256 哈希" :span="2">
          <CudxCopyText :text="currentRow.recordHash" label="SHA-256 哈希" />
        </el-descriptions-item>
      </el-descriptions>

      <div v-if="currentRow.executedSql" class="sql-block-wrap">
        <CudxCodeBlock
          title="执行 SQL（敏感参数已脱敏）"
          copy-label="执行 SQL"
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
              影响行数：{{ currentRow.affectedRows }}
            </el-tag>
          </template>
        </CudxCodeBlock>
      </div>

      <template v-if="currentRow.beforeData || currentRow.afterData || (currentRow.changedFields && currentRow.changedFields.length > 0)">
        <div class="section-title">字段级变更高亮 Diff</div>
        <div class="diff-table-wrap">
          <table class="diff-table">
            <thead>
              <tr>
                <th style="width: 180px">字段名</th>
                <th style="width: 100px">变更类型</th>
                <th>变更前 (Before)</th>
                <th>变更后 (After)</th>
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
                <td colspan="4" style="text-align: center; color: #9ca3af">无字段差异</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="snapshot-grid">
          <CudxCodeBlock
            title="操作前完整快照 (before_data)"
            copy-label="操作前快照"
            :content="currentRow.beforeData"
            format-json
            empty-text="null"
            max-height="200px"
          />
          <CudxCodeBlock
            title="操作后完整快照 (after_data)"
            copy-label="操作后快照"
            :content="currentRow.afterData"
            format-json
            empty-text="null"
            max-height="200px"
          />
        </div>
      </template>
      <div v-else-if="currentRow.executedSql" class="sql-only-hint">
        本次变更采用轻量 SQL 审计模式，未开启变更前后行快照对比。
      </div>
    </template>
    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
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
  color: #374151;
  margin: 12px 0 6px;
}
.sql-block-wrap {
  margin-top: 12px;
}
.diff-table-wrap {
  max-height: 220px;
  overflow: auto;
  border: 1px solid #e5e7eb;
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
  border-bottom: 1px solid #e5e7eb;
  text-align: left;
  vertical-align: top;
}
.diff-table th {
  background: #f9fafb;
  font-weight: 600;
}
.diff-added {
  background: #ecfdf5;
}
.diff-modified {
  background: #fffbeb;
}
.diff-removed {
  background: #fef2f2;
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
  background: #f8fafc;
  border: 1px dashed #cbd5e1;
  border-radius: 6px;
  font-size: 12px;
  color: #64748b;
}
</style>
