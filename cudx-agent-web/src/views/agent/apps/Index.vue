<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Refresh, Setting } from '@element-plus/icons-vue'
import { agentAppApi, type AgentAppItem } from '@/api/agentApp'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import AuthPermission from '@/components/AuthPermission.vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import { useDict } from '@/composables/useDict'
import AppConfigDrawer from './AppConfigDrawer.vue'

defineOptions({ name: 'AgentAppsView' })

const { ready: dictReady } = useDict('ai_app_mode', 'ai_visibility_scope')

const loading = ref(false)
const keyword = ref('')
const apps = ref<AgentAppItem[]>([])
const configDrawerRef = ref<InstanceType<typeof AppConfigDrawer> | null>(null)

const dialogVisible = ref(false)
const editingId = ref<string | null>(null)
const submitting = ref(false)
const form = reactive({
  appCode: '',
  name: '',
  icon: 'Cpu',
  description: '',
  mode: 'REACT',
  visibility: 'TENANT',
  status: 'ACTIVE'
})

async function loadApps() {
  loading.value = true
  try {
    const [list] = await Promise.all([
      agentAppApi.listApps(keyword.value.trim() || undefined),
      dictReady()
    ])
    apps.value = list
  } catch (err: any) {
    // 加载 Agent 应用列表失败
    showApiError(err, t('agent.apps.loadFailed'))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  form.appCode = ''
  form.name = ''
  form.icon = 'Cpu'
  form.description = ''
  form.mode = 'REACT'
  form.visibility = 'TENANT'
  form.status = 'ACTIVE'
  dialogVisible.value = true
}

function openEdit(row: AgentAppItem) {
  editingId.value = row.id
  form.appCode = row.appCode
  form.name = row.name
  form.icon = row.icon || 'Cpu'
  form.description = row.description || ''
  form.mode = row.mode || 'REACT'
  form.visibility = row.visibility || 'TENANT'
  form.status = row.status || 'ACTIVE'
  dialogVisible.value = true
}

async function handleSubmit() {
  if (!form.appCode.trim() || !form.name.trim()) {
    // 请填写应用编码和名称
    return ElMessage.warning(t('agent.apps.codeNameRequired'))
  }
  submitting.value = true
  try {
    if (editingId.value) {
      await agentAppApi.updateApp(editingId.value, { ...form })
      // Agent 应用信息已更新
      ElMessage.success(t('agent.apps.updatedSuccess'))
    } else {
      const res = await agentAppApi.createApp({ ...form })
      // Agent 应用已创建，请继续配置模型、知识库并发布
      ElMessage.success(t('agent.apps.createdSuccess'))
      dialogVisible.value = false
      await loadApps()
      configDrawerRef.value?.open(res.id)
      return
    }
    dialogVisible.value = false
    await loadApps()
  } catch (err: any) {
    // 保存应用失败
    showApiError(err, t('agent.apps.saveFailed'))
  } finally {
    submitting.value = false
  }
}

async function handleDelete(row: AgentAppItem) {
  try {
    // 确认删除 Agent 应用「{name}」及其所有发布版本吗？ / 删除确认
    await ElMessageBox.confirm(t('agent.apps.deleteConfirm', { name: row.name }), t('agent.apps.deleteTitle'), { type: 'warning' })
    await agentAppApi.deleteApp(row.id)
    // 应用已删除
    ElMessage.success(t('agent.apps.deletedSuccess'))
    await loadApps()
  } catch (err: any) {
    // 删除应用失败
    if (err !== 'cancel') showApiError(err, t('agent.apps.deleteFailed'))
  }
}

const { t } = useI18n()
onMounted(loadApps)
</script>

<template>
  <!-- Agent 应用管理 / 编排 Agent 提示词、知识库、工具与模型参数，支持不可变版本发布 -->
  <CudxPage :title="t('pages.agent.appsTitle')" :subtitle="t('pages.agent.appsSubtitle')">
    <template #actions>
      <!-- 查询 -->
      <el-input
        v-model="keyword"
        :placeholder="t('common.search')"
        clearable
        style="width: 220px"
        @keyup.enter="loadApps"
        @clear="loadApps"
      />
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="loading" @click="loadApps">{{ t('common.refresh') }}</el-button>
      <AuthPermission perm="agent:manage">
        <!-- 新增 -->
        <el-button type="primary" :icon="Plus" @click="openCreate">{{ t('common.create') }}</el-button>
      </AuthPermission>
    </template>

    <CudxTable
      :data="apps"
      :loading="loading"
      :pagination="false"
      :show-search-actions="false"
      row-key="id"
    >
      <!-- 应用名称 -->
      <el-table-column prop="name" :label="t('agent.apps.appName')" min-width="160" />
      <!-- 应用编码 -->
      <el-table-column prop="appCode" :label="t('agent.apps.appCode')" min-width="140" />
      <!-- 执行模式 -->
      <el-table-column prop="mode" :label="t('agent.apps.execMode')" width="145">
        <template #default="{ row }">
          <BizDictTag code="ai_app_mode" :value="row.mode" />
        </template>
      </el-table-column>
      <!-- 可见范围 -->
      <el-table-column prop="visibility" :label="t('agent.apps.visibility')" width="135">
        <template #default="{ row }">
          <BizDictTag code="ai_visibility_scope" :value="row.visibility" />
        </template>
      </el-table-column>
      <!-- 线上版本 -->
      <el-table-column :label="t('agent.apps.onlineVersion')" width="110">
        <template #default="{ row }">
          <el-tag v-if="row.publishedVersionNo" size="small" type="success">v{{ row.publishedVersionNo }}</el-tag>
          <!-- 未发布 -->
          <el-tag v-else size="small" type="warning">{{ t('agent.apps.unpublished') }}</el-tag>
        </template>
      </el-table-column>
      <!-- 描述 -->
      <el-table-column prop="description" :label="t('agent.apps.description')" min-width="200" show-overflow-tooltip />
      <!-- 最近更新 -->
      <el-table-column :label="t('agent.apps.lastUpdated')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="240" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="agent:manage">
            <CudxLinkButton :icon="Setting" @click="configDrawerRef?.open(row.id)">
              <!-- 编排配置 -->
              {{ t('agent.apps.orchestrateConfig') }}
            </CudxLinkButton>
            <CudxLinkButton preset="edit" @click="openEdit(row)">
              <!-- 编辑 -->
              {{ t('common.edit') }}
            </CudxLinkButton>
            <CudxLinkButton preset="delete" @click="handleDelete(row)">
              <!-- 删除 -->
              {{ t('common.delete') }}
            </CudxLinkButton>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <!-- 编辑 Agent 应用 / 新建 Agent 应用 -->
    <CudxDialog v-model="dialogVisible" :title="editingId ? t('agent.apps.editTitle') : t('agent.apps.createTitle')" width="500px">
      <el-form :model="form" label-width="104px">
        <!-- 应用编码 -->
        <el-form-item :label="t('agent.apps.appCode')" required>
          <!-- 如 finance-assistant -->
          <el-input v-model="form.appCode" :disabled="Boolean(editingId)" :placeholder="t('agent.apps.appCodePlaceholder')" />
        </el-form-item>
        <!-- 应用名称 -->
        <el-form-item :label="t('agent.apps.appName')" required>
          <!-- 如 财务制度问答专家 -->
          <el-input v-model="form.name" :placeholder="t('agent.apps.appNamePlaceholder')" />
        </el-form-item>
        <!-- 执行模式 -->
        <el-form-item :label="t('agent.apps.execMode')">
          <BizDictSelect v-model="form.mode" code="ai_app_mode" :clearable="false" />
        </el-form-item>
        <!-- 可见范围 -->
        <el-form-item :label="t('agent.apps.visibility')">
          <BizDictSelect v-model="form.visibility" code="ai_visibility_scope" :clearable="false" />
        </el-form-item>
        <!-- 应用描述 -->
        <el-form-item :label="t('agent.apps.appDescLabel')">
          <!-- 说明该智能体适用的业务场景与能力边界 -->
          <el-input v-model="form.description" type="textarea" :rows="3" :placeholder="t('agent.apps.appDescPlaceholder')" />
        </el-form-item>
      </el-form>
      <template #footer>
        <!-- 取消 -->
        <el-button @click="dialogVisible = false">{{ t('common.cancel') }}</el-button>
        <!-- 确认 -->
        <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.confirm') }}</el-button>
      </template>
    </CudxDialog>

    <AppConfigDrawer ref="configDrawerRef" @updated="loadApps" />
  </CudxPage>
</template>
