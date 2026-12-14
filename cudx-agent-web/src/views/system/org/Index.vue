<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { systemApi, type OrgTreeNode } from '../../../api/system'
import { showApiError } from '../../../api/http'
import CudxTable from '../../../components/CudxTable.vue'
import OrgForm from './Form.vue'

const orgTree = ref<OrgTreeNode[]>([])
const fullOrgTree = ref<OrgTreeNode[]>([])
const tableRef = ref<InstanceType<typeof CudxTable<OrgTreeNode>> | null>(null)
const formRef = ref<InstanceType<typeof OrgForm> | null>(null)

const query = reactive({
  keyword: '',
  status: '' as '' | 'ACTIVE' | 'DISABLED'
})

async function handleLoaded(rows: OrgTreeNode[]) {
  orgTree.value = rows
  // 无检索条件时同步保存完整机构树，供表单选择上级机构使用
  if (!query.keyword.trim() && !query.status) {
    fullOrgTree.value = rows
  } else if (fullOrgTree.value.length === 0) {
    fullOrgTree.value = await systemApi.listOrgTree().catch(() => rows)
  }
}

async function handleSubmitted() {
  await tableRef.value?.reload()
  if (query.keyword.trim() || query.status) {
    fullOrgTree.value = await systemApi.listOrgTree().catch(() => fullOrgTree.value)
  }
}

async function handleDelete(row: OrgTreeNode) {
  try {
    await ElMessageBox.confirm(
      `确定删除组织机构「${row.orgName} (${row.orgCode})」及其所有下级机构吗？`,
      '删除组织机构',
      {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消'
      }
    )
    await systemApi.deleteOrg(row.id)
    await handleSubmitted()
    ElMessage.success('组织机构已删除')
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, '删除失败')
    }
  }
}
</script>

<template>
  <main class="system-main">
    <div class="system-header">
      <div>
        <h2 style="margin: 0">组织机构</h2>
        <div class="system-subtitle">维护企业多级组织架构，自动记录并级联维护从一级根节点到父级的层级路径</div>
      </div>
      <div class="system-actions">
        <AuthPermission perm="sys:org:create">
          <el-button type="primary" @click="formRef?.openCreate()">+ 新增机构</el-button>
        </AuthPermission>
        <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">刷新</el-button>
      </div>
    </div>

    <CudxTable
      ref="tableRef"
      :request="systemApi.listOrgTree"
      :query="query"
      :pagination="false"
      tree
      error-message="加载组织机构树失败"
      @loaded="handleLoaded"
    >
      <template #search="{ search }">
        <el-input
          v-model="query.keyword"
          placeholder="搜索机构名称 / 编码 / 负责人"
          clearable
          style="width: 240px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-select
          v-model="query.status"
          placeholder="机构状态"
          clearable
          style="width: 130px"
          @change="search"
        >
          <el-option label="启用" value="ACTIVE" />
          <el-option label="停用" value="DISABLED" />
        </el-select>
      </template>

      <el-table-column prop="orgName" label="机构名称" min-width="200" />
      <el-table-column prop="orgCode" label="机构编码" width="150" />
      <el-table-column label="上级路径" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.ancestorNames" class="path-text">{{ row.ancestorNames }}</span>
          <span v-else class="muted-text">-</span>
        </template>
      </el-table-column>
      <el-table-column label="负责人" width="120">
        <template #default="{ row }">
          <span v-if="row.leaderName">{{ row.leaderName }}</span>
          <span v-else class="muted-text">未设置</span>
        </template>
      </el-table-column>
      <el-table-column prop="phone" label="联系电话" width="140" />
      <el-table-column prop="sortOrder" label="排序" width="76" align="center" />
      <el-table-column label="状态" width="84" align="center">
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'danger'" size="small">
            {{ row.status === 'ACTIVE' ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="210" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:org:create">
            <el-button size="small" type="success" link @click="formRef?.openCreate(row)">新增下级</el-button>
          </AuthPermission>
          <AuthPermission perm="sys:org:edit">
            <el-button size="small" type="primary" link @click="formRef?.openEdit(row)">编辑</el-button>
          </AuthPermission>
          <AuthPermission perm="sys:org:delete">
            <el-button size="small" type="danger" link @click="handleDelete(row)">删除</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <OrgForm ref="formRef" :org-tree="fullOrgTree" @submitted="handleSubmitted" />
  </main>
</template>

<style scoped>
.system-main {
  flex: 1;
  min-height: 0;
  max-height: calc(100% - 32px);
  margin: 16px;
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: #ffffff;
  border-radius: 4px;
  box-shadow: 0 1px 4px rgba(0, 21, 41, 0.06);
}

.system-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 14px;
  flex-shrink: 0;
}

.system-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.system-subtitle {
  font-size: 13px;
  color: #64748b;
  margin-top: 4px;
}

.path-text {
  font-size: 13px;
  color: #475569;
}

.muted-text {
  color: #94a3b8;
  font-size: 12px;
}
</style>
