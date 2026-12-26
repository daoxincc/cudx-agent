<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Refresh, Setting } from '@element-plus/icons-vue'
import { agentAppApi, type AgentAppItem } from '@/api/agentApp'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import AuthPermission from '@/components/AuthPermission.vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable from '@/components/CudxTable.vue'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import AppConfigDrawer from './AppConfigDrawer.vue'

defineOptions({ name: 'AgentAppsView' })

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
    apps.value = await agentAppApi.listApps(keyword.value.trim() || undefined)
  } catch (err: any) {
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
    return ElMessage.warning(t('agent.apps.codeNameRequired'))
  }
  submitting.value = true
  try {
    if (editingId.value) {
      await agentAppApi.updateApp(editingId.value, { ...form })
      ElMessage.success(t('agent.apps.updatedSuccess'))
    } else {
      const res = await agentAppApi.createApp({ ...form })
      ElMessage.success(t('agent.apps.createdSuccess'))
      dialogVisible.value = false
      await loadApps()
      configDrawerRef.value?.open(res.id)
      return
    }
    dialogVisible.value = false
    await loadApps()
  } catch (err: any) {
    showApiError(err, t('agent.apps.saveFailed'))
  } finally {
    submitting.value = false
  }
}

async function handleDelete(row: AgentAppItem) {
  try {
    await ElMessageBox.confirm(t('agent.apps.deleteConfirm', { name: row.name }), t('agent.apps.deleteTitle'), { type: 'warning' })
    await agentAppApi.deleteApp(row.id)
    ElMessage.success(t('agent.apps.deletedSuccess'))
    await loadApps()
  } catch (err: any) {
    if (err !== 'cancel') showApiError(err, t('agent.apps.deleteFailed'))
  }
}

const { t } = useI18n()
onMounted(loadApps)
</script>

<template>
  <CudxPage :title="t('pages.agent.appsTitle')" :subtitle="t('pages.agent.appsSubtitle')">
    <template #actions>
      <el-input
        v-model="keyword"
        :placeholder="t('common.search')"
        clearable
        style="width: 220px"
        @keyup.enter="loadApps"
        @clear="loadApps"
      />
      <el-button :icon="Refresh" :loading="loading" @click="loadApps">{{ t('common.refresh') }}</el-button>
      <AuthPermission perm="agent:manage">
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
      <el-table-column prop="name" :label="t('agent.apps.appName')" min-width="160" />
      <el-table-column prop="appCode" :label="t('agent.apps.appCode')" min-width="140" />
      <el-table-column prop="mode" :label="t('agent.apps.execMode')" width="145">
        <template #default="{ row }">
          <BizDictTag code="ai_app_mode" :value="row.mode" />
        </template>
      </el-table-column>
      <el-table-column prop="visibility" :label="t('agent.apps.visibility')" width="135">
        <template #default="{ row }">
          <BizDictTag code="ai_visibility_scope" :value="row.visibility" />
        </template>
      </el-table-column>
      <el-table-column :label="t('agent.apps.onlineVersion')" width="110">
        <template #default="{ row }">
          <el-tag v-if="row.publishedVersionNo" size="small" type="success">v{{ row.publishedVersionNo }}</el-tag>
          <el-tag v-else size="small" type="warning">{{ t('agent.apps.unpublished') }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="description" :label="t('agent.apps.description')" min-width="200" show-overflow-tooltip />
      <el-table-column :label="t('agent.apps.lastUpdated')" width="165">
        <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="240" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="agent:manage">
            <el-button size="small" type="primary" link :icon="Setting" @click="configDrawerRef?.open(row.id)">
              {{ t('agent.apps.orchestrateConfig') }}
            </el-button>
            <el-button size="small" type="primary" link :icon="Edit" @click="openEdit(row)">
              {{ t('common.edit') }}
            </el-button>
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">
              {{ t('common.delete') }}
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <CudxDialog v-model="dialogVisible" :title="editingId ? t('agent.apps.editTitle') : t('agent.apps.createTitle')" width="500px">
      <el-form :model="form" label-width="104px">
        <el-form-item :label="t('agent.apps.appCode')" required>
          <el-input v-model="form.appCode" :disabled="Boolean(editingId)" :placeholder="t('agent.apps.appCodePlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('agent.apps.appName')" required>
          <el-input v-model="form.name" :placeholder="t('agent.apps.appNamePlaceholder')" />
        </el-form-item>
        <el-form-item :label="t('agent.apps.execMode')">
          <BizDictSelect v-model="form.mode" code="ai_app_mode" :clearable="false" />
        </el-form-item>
        <el-form-item :label="t('agent.apps.visibility')">
          <BizDictSelect v-model="form.visibility" code="ai_visibility_scope" :clearable="false" />
        </el-form-item>
        <el-form-item :label="t('agent.apps.appDescLabel')">
          <el-input v-model="form.description" type="textarea" :rows="3" :placeholder="t('agent.apps.appDescPlaceholder')" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.confirm') }}</el-button>
      </template>
    </CudxDialog>

    <AppConfigDrawer ref="configDrawerRef" @updated="loadApps" />
  </CudxPage>
</template>
