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
    showApiError(err, '加载 Agent 应用列表失败')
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
    return ElMessage.warning('请填写应用编码和名称')
  }
  submitting.value = true
  try {
    if (editingId.value) {
      await agentAppApi.updateApp(editingId.value, { ...form })
      ElMessage.success('Agent 应用信息已更新')
    } else {
      const res = await agentAppApi.createApp({ ...form })
      ElMessage.success('Agent 应用已创建，请继续配置模型、知识库并发布')
      dialogVisible.value = false
      await loadApps()
      configDrawerRef.value?.open(res.id)
      return
    }
    dialogVisible.value = false
    await loadApps()
  } catch (err: any) {
    showApiError(err, '保存应用失败')
  } finally {
    submitting.value = false
  }
}

async function handleDelete(row: AgentAppItem) {
  try {
    await ElMessageBox.confirm(`确认删除 Agent 应用「${row.name}」及其所有发布版本吗？`, '删除确认', { type: 'warning' })
    await agentAppApi.deleteApp(row.id)
    ElMessage.success('应用已删除')
    await loadApps()
  } catch (err: any) {
    if (err !== 'cancel') showApiError(err, '删除应用失败')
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
      <el-table-column prop="name" label="应用名称" min-width="160" />
      <el-table-column prop="appCode" label="应用编码" min-width="140" />
      <el-table-column prop="mode" label="执行模式" width="145">
        <template #default="{ row }">
          <BizDictTag code="ai_app_mode" :value="row.mode" />
        </template>
      </el-table-column>
      <el-table-column prop="visibility" label="可见范围" width="135">
        <template #default="{ row }">
          <BizDictTag code="ai_visibility_scope" :value="row.visibility" />
        </template>
      </el-table-column>
      <el-table-column label="线上版本" width="110">
        <template #default="{ row }">
          <el-tag v-if="row.publishedVersionNo" size="small" type="success">v{{ row.publishedVersionNo }}</el-tag>
          <el-tag v-else size="small" type="warning">未发布</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="description" label="描述" min-width="200" show-overflow-tooltip />
      <el-table-column label="最近更新" width="165">
        <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="agent:manage">
            <el-button size="small" type="primary" link :icon="Setting" @click="configDrawerRef?.open(row.id)">
              编排配置
            </el-button>
            <el-button size="small" type="primary" link :icon="Edit" @click="openEdit(row)">
              编辑
            </el-button>
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">
              删除
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <CudxDialog v-model="dialogVisible" :title="editingId ? '编辑 Agent 应用' : '新建 Agent 应用'" width="500px">
      <el-form :model="form" label-width="104px">
        <el-form-item label="应用编码" required>
          <el-input v-model="form.appCode" :disabled="Boolean(editingId)" placeholder="如 finance-assistant" />
        </el-form-item>
        <el-form-item label="应用名称" required>
          <el-input v-model="form.name" placeholder="如 财务制度问答专家" />
        </el-form-item>
        <el-form-item label="执行模式">
          <BizDictSelect v-model="form.mode" code="ai_app_mode" :clearable="false" />
        </el-form-item>
        <el-form-item label="可见范围">
          <BizDictSelect v-model="form.visibility" code="ai_visibility_scope" :clearable="false" />
        </el-form-item>
        <el-form-item label="应用描述">
          <el-input v-model="form.description" type="textarea" :rows="3" placeholder="说明该智能体适用的业务场景与能力边界" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">确定</el-button>
      </template>
    </CudxDialog>

    <AppConfigDrawer ref="configDrawerRef" @updated="loadApps" />
  </CudxPage>
</template>
