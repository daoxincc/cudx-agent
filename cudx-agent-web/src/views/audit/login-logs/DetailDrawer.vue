<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { CopyDocument } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { formatDateTime } from '@/utils/date'
import type { LoginLogAuditItem } from '@/api/audit'

const visible = ref(false)
const currentRow = ref<LoginLogAuditItem | null>(null)

function open(row: LoginLogAuditItem) {
  currentRow.value = row
  visible.value = true
}

async function copyText(val?: string | null, label = '内容') {
  if (!val || val === 'N/A') return
  try {
    await navigator.clipboard.writeText(val)
    ElMessage.success(`已复制 ${label}`)
  } catch {
    ElMessage.warning('复制失败，请手动选中复制')
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" title="登录日志详情" size="680px">
    <template v-if="currentRow">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="用户名">{{ currentRow.username }}</el-descriptions-item>
        <el-descriptions-item label="发生时间">
          {{ formatDateTime(currentRow.createdAt) }}
        </el-descriptions-item>

        <el-descriptions-item label="事件类型">
          <BizDictTag code="audit_login_event_type" :value="currentRow.eventType" />
        </el-descriptions-item>
        <el-descriptions-item label="认证结果">
          <BizDictTag code="audit_login_status" :value="currentRow.status" />
        </el-descriptions-item>

        <el-descriptions-item label="认证方式">
          <BizDictTag code="audit_login_method" :value="currentRow.loginMethod" />
        </el-descriptions-item>
        <el-descriptions-item label="客户端应用">
          <code>{{ currentRow.clientId || '-' }}</code>
        </el-descriptions-item>

        <el-descriptions-item label="客户端 IP">
          <code>{{ currentRow.clientIp || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item label="终端环境">
          {{ currentRow.os || '未知' }} / {{ currentRow.browser || '未知' }}
        </el-descriptions-item>

        <el-descriptions-item label="用户 ID">
          <code class="mono">{{ currentRow.userId || '-' }}</code>
        </el-descriptions-item>
        <el-descriptions-item label="组织 ID">
          <code class="mono">{{ currentRow.orgId || '-' }}</code>
        </el-descriptions-item>

        <el-descriptions-item label="归档状态">
          <el-tag size="small" :type="currentRow.archived ? 'info' : 'success'" effect="plain">
            {{ currentRow.archived ? '已归档' : '热数据' }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="TraceId">
          <div v-if="currentRow.traceId && currentRow.traceId !== 'N/A'" class="trace-inline">
            <code class="mono">{{ currentRow.traceId }}</code>
            <el-tooltip content="复制 TraceId" placement="top">
              <el-button
                link
                size="small"
                :icon="CopyDocument"
                @click="copyText(currentRow.traceId, 'TraceId')"
              />
            </el-tooltip>
          </div>
          <span v-else>-</span>
        </el-descriptions-item>

        <el-descriptions-item v-if="currentRow.failureReason" label="失败原因" :span="2">
          <span class="failure-text">{{ currentRow.failureReason }}</span>
        </el-descriptions-item>

        <el-descriptions-item label="User-Agent" :span="2">
          <div class="ua-box">{{ currentRow.userAgent || '-' }}</div>
        </el-descriptions-item>
      </el-descriptions>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.mono {
  font-family: 'Cascadia Code', 'Fira Code', Consolas, monospace;
  font-size: 12px;
  word-break: break-all;
}

.trace-inline {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.failure-text {
  color: var(--el-color-danger);
  font-weight: 500;
}

.ua-box {
  font-family: 'Cascadia Code', 'Fira Code', Consolas, monospace;
  font-size: 12px;
  line-height: 1.5;
  color: #475569;
  word-break: break-all;
}
</style>
