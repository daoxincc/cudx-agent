<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Connection, Delete, Edit, Plus, Refresh, Upload, VideoPause, VideoPlay } from '@element-plus/icons-vue'
import { workflowApi, type WorkflowDefinition } from '../../../api/workflow'
import { showApiError } from '../../../utils/http'
import CudxPage from '../../../components/CudxPage.vue'
import CudxTable from '../../../components/CudxTable.vue'
import DefinitionForm from './Form.vue'
import DesignerDrawer from './DesignerDrawer.vue'

const tableRef = ref<InstanceType<typeof CudxTable<WorkflowDefinition>> | null>(null)
const formRef = ref<InstanceType<typeof DefinitionForm> | null>(null)
const designerRef = ref<InstanceType<typeof DesignerDrawer> | null>(null)

const query = reactive({
  keyword: '',
  status: ''
})

const CATEGORY_LABEL: Record<string, string> = {
  APPROVAL: '业务审批',
  AI_PIPELINE: 'AI 编排',
  HYBRID: '智能混合流'
}

function statusTagType(status: string) {
  if (status === 'PUBLISHED') return 'success'
  if (status === 'DISABLED') return 'danger'
  return 'info'
}

function statusLabel(status: string) {
  if (status === 'PUBLISHED') return '已发布'
  if (status === 'DISABLED') return '已停用'
  return '草稿'
}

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
    ElMessage.success(`流程「${row.flowName}」已发布 v${res.currentVersion}`)
    await tableRef.value?.reload()
  } catch (err: any) {
    showApiError(err, '发布失败')
  }
}

async function handleToggleStatus(row: WorkflowDefinition) {
  const target = row.status === 'PUBLISHED' ? 'DISABLED' : 'PUBLISHED'
  try {
    await workflowApi.toggleDefinitionStatus(row.id, target)
    ElMessage.success(target === 'PUBLISHED' ? '已启用' : '已停用')
    await tableRef.value?.reload()
  } catch (err: any) {
    showApiError(err, '切换状态失败')
  }
}

async function handleDelete(row: WorkflowDefinition) {
  try {
    await ElMessageBox.confirm(`确定删除工作流「${row.flowName} (${row.flowCode})」吗？`, '删除流程定义', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await workflowApi.deleteDefinition(row.id)
    ElMessage.success('已删除')
    await tableRef.value?.removeAndReload()
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除失败')
    }
  }
}
</script>

<template>
  <CudxPage
    title="流程设计"
    subtitle="基于可视化自由连线画布统一编排企业业务审批流与 AI 智能体节点，支持多版本发布与表单配置"
  >
    <template #actions>
      <AuthPermission perm="wf:def:create">
        <el-button type="primary" :icon="Plus" @click="formRef?.openCreate()">新建工作流</el-button>
      </AuthPermission>
      <el-button :icon="Refresh" :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="fetchDefinitions"
      error-message="加载工作流定义失败"
      @search="tableRef?.search()"
      @reset="() => { query.keyword = ''; query.status = ''; tableRef?.reset() }"
    >
      <template #search>
        <el-input v-model="query.keyword" placeholder="搜索流程名称或编码" clearable style="width: 220px" />
        <el-select v-model="query.status" placeholder="全部状态" clearable style="width: 140px">
          <el-option label="已发布" value="PUBLISHED" />
          <el-option label="草稿" value="DRAFT" />
          <el-option label="已停用" value="DISABLED" />
        </el-select>
      </template>

      <el-table-column prop="flowName" label="流程名称" min-width="170" />
      <el-table-column prop="flowCode" label="流程编码" min-width="160" />
      <el-table-column label="分类" width="110" align="center">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ CATEGORY_LABEL[row.category] || row.category }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="当前版本" width="96" align="center">
        <template #default="{ row }">
          <span>{{ row.currentVersion > 0 ? `v${row.currentVersion}` : '未发布' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90" align="center">
        <template #default="{ row }">
          <el-tag :type="statusTagType(row.status)" size="small">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="description" label="说明" min-width="200" show-overflow-tooltip />
      <el-table-column label="操作" width="310" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="wf:def:edit">
            <el-button size="small" type="primary" link :icon="Connection" @click="designerRef?.open(row)">
              设计画布
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:publish">
            <el-button size="small" type="success" link :icon="Upload" @click="handlePublish(row)">
              发布
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:edit">
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">
              编辑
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
              {{ row.status === 'PUBLISHED' ? '停用' : '启用' }}
            </el-button>
          </AuthPermission>
          <AuthPermission perm="wf:def:delete">
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">
              删除
            </el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <DefinitionForm ref="formRef" @submitted="tableRef?.reload()" />
    <DesignerDrawer ref="designerRef" @saved="tableRef?.reload()" />
  </CudxPage>
</template>
