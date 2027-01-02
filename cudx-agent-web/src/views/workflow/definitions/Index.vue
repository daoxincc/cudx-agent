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

defineOptions({ name: 'WorkflowDefinitionsView' })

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
    const res = await workflowApi.publishDefinition(row.id, {
      expectedUpdatedAt: row.updatedAt ?? null
    })
    // 流程「{name}」已发布 v{version}
    ElMessage.success(t('workflow.definitions.publishedSuccess', { name: row.flowName, version: res.currentVersion }))
    await tableRef.value?.reload()
  } catch (err: any) {
    // 发布失败
    showApiError(err, t('workflow.definitions.publishFailed'))
    if (err?.code === 409 || err?.messageCode === 'workflow.definition.draft_conflict') {
      await tableRef.value?.reload()
    }
  }
}

async function handleToggleStatus(row: WorkflowDefinition) {
  const target = row.status === 'PUBLISHED' ? 'DISABLED' : 'PUBLISHED'
  try {
    await workflowApi.toggleDefinitionStatus(row.id, target)
    // 已启用 / 已停用
    ElMessage.success(target === 'PUBLISHED' ? t('workflow.definitions.enabledSuccess') : t('workflow.definitions.disabledSuccess'))
    await tableRef.value?.reload()
  } catch (err: any) {
    // 切换状态失败
    showApiError(err, t('workflow.definitions.toggleStatusFailed'))
  }
}

async function handleDelete(row: WorkflowDefinition) {
  try {
    await ElMessageBox.confirm(
      // 确定删除工作流「{name} ({code})」吗？
      t('workflow.definitions.deleteConfirmMessage', { name: row.flowName, code: row.flowCode }),
      // 删除流程定义
      t('workflow.definitions.deleteConfirmTitle'),
      {
        type: 'warning',
        // 删除
        confirmButtonText: t('common.delete'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    await workflowApi.deleteDefinition(row.id)
    // 已删除
    ElMessage.success(t('workflow.definitions.deletedSuccess'))
    await tableRef.value?.removeAndReload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 删除失败
      showApiError(err, t('workflow.definitions.deleteFailed'))
    }
  }
}
</script>

<template>
  <!-- 流程设计 / 基于可视化自由连线画布统一编排企业业务审批流与 AI 智能体节点，支持多版本发布与表单配置 -->
  <CudxPage
    :title="t('pages.workflow.definitionsTitle')"
    :subtitle="t('workflow.definitions.subtitle')"
  >
    <template #actions>
      <AuthPermission perm="wf:def:create">
        <!-- 新增 -->
        <el-button type="primary" :icon="Plus" @click="formRef?.openCreate()">{{ t('common.create') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载工作流定义失败 -->
    <CudxTable
      ref="tableRef"
      :request="fetchDefinitions"
      :query="query"
      :error-message="t('workflow.definitions.loadFailed')"
    >
      <template #search>
        <!-- 搜索流程名称或编码 -->
        <el-input v-model="query.keyword" :placeholder="t('workflow.definitions.searchPlaceholder')" clearable style="width: 220px" />
        <!-- 全部状态 -->
        <BizDictSelect
          v-model="query.status"
          code="wf_def_status"
          :placeholder="t('workflow.definitions.allStatus')"
          style="width: 140px"
        />
      </template>

      <!-- 流程名称 -->
      <el-table-column prop="flowName" :label="t('workflow.definitions.flowName')" min-width="170" />
      <!-- 流程编码 -->
      <el-table-column prop="flowCode" :label="t('workflow.definitions.flowCode')" min-width="160" />
      <!-- 分类 -->
      <el-table-column :label="t('workflow.definitions.category')" width="110" align="center">
        <template #default="{ row }">
          <BizDictTag code="wf_category" :value="row.category" effect="plain" />
        </template>
      </el-table-column>
      <!-- 当前版本 -->
      <el-table-column :label="t('workflow.definitions.currentVersion')" width="96" align="center">
        <template #default="{ row }">
          <!-- 未发布 -->
          <span>{{ row.currentVersion > 0 ? `v${row.currentVersion}` : t('workflow.definitions.unpublished') }}</span>
        </template>
      </el-table-column>
      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="90" align="center">
        <template #default="{ row }">
          <BizDictTag code="wf_def_status" :value="row.status" />
        </template>
      </el-table-column>
      <!-- 说明 -->
      <el-table-column prop="description" :label="t('workflow.definitions.description')" min-width="200" show-overflow-tooltip />
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="350" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="wf:def:edit">
            <el-button size="small" type="primary" link :icon="Connection" @click="designerRef?.open(row)">
              <!-- 设计画布 -->
              {{ t('workflow.definitions.designCanvas') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:publish">
            <el-button size="small" type="success" link :icon="Upload" @click="handlePublish(row)">
              <!-- 发布 -->
              {{ t('workflow.definitions.publish') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:edit">
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">
              <!-- 编辑 -->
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
              <!-- 停用 / 启用 -->
              {{ row.status === 'PUBLISHED' ? t('workflow.definitions.disable') : t('workflow.definitions.enable') }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:delete">
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">
              <!-- 删除 -->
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
