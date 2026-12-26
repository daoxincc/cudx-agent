<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Connection, Delete, Edit, Plus, Refresh, Upload, VideoPause, VideoPlay } from '@element-plus/icons-vue'
import { workflowApi, type WorkflowDefinition } from '@/api/workflow'
import { showApiError } from '@/utils/http'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import DefinitionForm from './Form.vue'
import DesignerDrawer from './DesignerDrawer.vue'

const { t } = useI18n()
const tableRef = ref<CudxTableInstance<WorkflowDefinition> | null>(null)
const formRef = ref<InstanceType<typeof DefinitionForm> | null>(null)
const designerRef = ref<InstanceType<typeof DesignerDrawer> | null>(null)

const query = reactive({
  keyword: '',
  status: ''
})

async function fetchDefinitions(params: { pageNum: number; pageSize: number }) {
  return workflowApi.pageDefinitions({
    keyword: query.keyword,
    status: query.status,
    pageNum: params.pageNum,
    pageSize: params.pageSize
  })
}

async function handlePublish(row: WorkflowDefinition) {
  try {
    const res = await workflowApi.publishDefinition(row.id)
    ElMessage.success(t('workflow.definitions.publishedSuccess', { name: row.flowName, version: res.currentVersion }))
    await tableRef.value?.reload()
  } catch (err: any) {
    showApiError(err, t('workflow.definitions.publishFailed'))
  }
}

async function handleToggleStatus(row: WorkflowDefinition) {
  const target = row.status === 'PUBLISHED' ? 'DISABLED' : 'PUBLISHED'
  try {
    await workflowApi.toggleDefinitionStatus(row.id, target)
    ElMessage.success(target === 'PUBLISHED' ? t('workflow.definitions.enabledSuccess') : t('workflow.definitions.disabledSuccess'))
    await tableRef.value?.reload()
  } catch (err: any) {
    showApiError(err, t('workflow.definitions.toggleStatusFailed'))
  }
}

async function handleDelete(row: WorkflowDefinition) {
  try {
    await ElMessageBox.confirm(
      t('workflow.definitions.deleteConfirmMessage', { name: row.flowName, code: row.flowCode }),
      t('workflow.definitions.deleteConfirmTitle'),
      {
        type: 'warning',
        confirmButtonText: t('common.delete'),
        cancelButtonText: t('common.cancel')
      }
    )
    await workflowApi.deleteDefinition(row.id)
    ElMessage.success(t('workflow.definitions.deletedSuccess'))
    await tableRef.value?.removeAndReload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('workflow.definitions.deleteFailed'))
    }
  }
}
</script>

<template>
  <CudxPage
    :title="t('pages.workflow.definitionsTitle')"
    :subtitle="t('workflow.definitions.subtitle')"
  >
    <template #actions>
      <AuthPermission perm="wf:def:create">
        <el-button type="primary" :icon="Plus" @click="formRef?.openCreate()">{{ t('common.create') }}</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="fetchDefinitions"
      :query="query"
      :error-message="t('workflow.definitions.loadFailed')"
    >
      <template #search>
        <el-input v-model="query.keyword" :placeholder="t('workflow.definitions.searchPlaceholder')" clearable style="width: 220px" />
        <BizDictSelect
          v-model="query.status"
          code="wf_def_status"
          :placeholder="t('workflow.definitions.allStatus')"
          style="width: 140px"
        />
      </template>

      <el-table-column prop="flowName" :label="t('workflow.definitions.flowName')" min-width="170" />
      <el-table-column prop="flowCode" :label="t('workflow.definitions.flowCode')" min-width="160" />
      <el-table-column :label="t('workflow.definitions.category')" width="110" align="center">
        <template #default="{ row }">
          <BizDictTag code="wf_category" :value="row.category" effect="plain" />
        </template>
      </el-table-column>
      <el-table-column :label="t('workflow.definitions.currentVersion')" width="96" align="center">
        <template #default="{ row }">
          <span>{{ row.currentVersion > 0 ? `v${row.currentVersion}` : t('workflow.definitions.unpublished') }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.status')" width="90" align="center">
        <template #default="{ row }">
          <BizDictTag code="wf_def_status" :value="row.status" />
        </template>
      </el-table-column>
      <el-table-column prop="description" :label="t('workflow.definitions.description')" min-width="200" show-overflow-tooltip />
      <el-table-column :label="t('common.actions')" width="350" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="wf:def:edit">
            <el-button size="small" type="primary" link :icon="Connection" @click="designerRef?.open(row)">
              {{ t('workflow.definitions.designCanvas') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:publish">
            <el-button size="small" type="success" link :icon="Upload" @click="handlePublish(row)">
              {{ t('workflow.definitions.publish') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:edit">
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">
              {{ t('common.edit') }}
            </el-button>
          </AuthPermission>
          <AuthPermission v-if="row.currentVersion > 0" perm="wf:def:edit">
            <el-button
              size="small"
              :type="row.status === 'PUBLISHED' ? 'warning' : 'success'"
              link
              :icon="row.status === 'PUBLISHED' ? VideoPause : VideoPlay"
              @click="handleToggleStatus(row)"
            >
              {{ row.status === 'PUBLISHED' ? t('workflow.definitions.disable') : t('workflow.definitions.enable') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:delete">
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">
              {{ t('common.delete') }}
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <DefinitionForm ref="formRef" @submitted="tableRef?.reload()" />
    <DesignerDrawer ref="designerRef" @saved="tableRef?.reload()" />
  </CudxPage>
</template>
