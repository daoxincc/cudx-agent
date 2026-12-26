<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { formatDateTime } from '@/utils/date'
import type { LoginLogAuditItem } from '@/api/audit'

const { t } = useI18n()

const visible = ref(false)
const currentRow = ref<LoginLogAuditItem | null>(null)

function open(row: LoginLogAuditItem) {
  currentRow.value = row
  visible.value = true
}

defineExpose({ open })
</script>

<template>
  <!-- 登录日志详情 -->
  <CudxDrawer v-model="visible" :title="t('ops.audit.loginLogs.detailTitle')" size="680px">
    <template v-if="currentRow">
      <el-descriptions :column="2" border size="small">
        <!-- 用户名 -->
        <el-descriptions-item :label="t('auth.username')">{{ currentRow.username }}</el-descriptions-item>
        <!-- 发生时间 -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.occurredAt')">
          {{ formatDateTime(currentRow.createdAt) }}
        </el-descriptions-item>

        <!-- 事件类型 -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.eventType')">
          <BizDictTag code="audit_login_event_type" :value="currentRow.eventType" />
        </el-descriptions-item>
        <!-- 认证结果 -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.authResult')">
          <BizDictTag code="audit_login_status" :value="currentRow.status" />
        </el-descriptions-item>

        <!-- 认证方式 -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.loginMethod')">
          <BizDictTag code="audit_login_method" :value="currentRow.loginMethod" />
        </el-descriptions-item>
        <!-- 客户端应用 -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.clientApp')">
          <code>{{ currentRow.clientId || '-' }}</code>
        </el-descriptions-item>

        <!-- 客户端 IP -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.colClientIp')">
          <code>{{ currentRow.clientIp || '-' }}</code>
        </el-descriptions-item>
        <!-- 终端环境 -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.colDevice')">
          <!-- 未知 -->
          {{ currentRow.os || t('ops.audit.unknown') }} / {{ currentRow.browser || t('ops.audit.unknown') }}
        </el-descriptions-item>

        <!-- 用户 ID -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.userId')">
          <code class="mono">{{ currentRow.userId || '-' }}</code>
        </el-descriptions-item>
        <!-- 组织 ID -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.orgId')">
          <code class="mono">{{ currentRow.orgId || '-' }}</code>
        </el-descriptions-item>

        <!-- 归档状态 -->
        <el-descriptions-item :label="t('ops.audit.loginLogs.archiveStatus')">
          <el-tag size="small" :type="currentRow.archived ? 'info' : 'success'" effect="plain">
            <!-- 已归档 / 热数据 -->
            {{ currentRow.archived ? t('ops.audit.loginLogs.archived') : t('ops.audit.loginLogs.hotData') }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="TraceId">
          <CudxCopyText :text="currentRow.traceId" label="TraceId" />
        </el-descriptions-item>

        <!-- 失败原因 -->
        <el-descriptions-item v-if="currentRow.failureReason" :label="t('ops.audit.loginLogs.colFailureReason')" :span="2">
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

.failure-text {
  color: var(--el-color-danger);
  font-weight: 500;
}

.ua-box {
  font-family: 'Cascadia Code', 'Fira Code', Consolas, monospace;
  font-size: 12px;
  line-height: 1.5;
  color: var(--cudx-text-secondary);
  word-break: break-all;
}
</style>
