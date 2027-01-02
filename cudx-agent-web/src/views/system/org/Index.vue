<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus } from '@element-plus/icons-vue'
import { systemApi, type OrgTreeNode } from '@/api/system'
import { showApiError } from '@/utils/http'
import { withFallback } from '@/utils/errorLog'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import OrgForm from './Form.vue'

defineOptions({ name: 'SystemOrgsView' })

const orgTree = ref<OrgTreeNode[]>([])
const fullOrgTree = ref<OrgTreeNode[]>([])
const tableRef = ref<CudxTableInstance<OrgTreeNode> | null>(null)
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
    fullOrgTree.value = await withFallback(systemApi.listOrgTree(), rows, 'SystemOrgs.listFullOrgTree')
  }
}

async function handleSubmitted() {
  await tableRef.value?.reload()
  if (query.keyword.trim() || query.status) {
    fullOrgTree.value = await withFallback(
      systemApi.listOrgTree(),
      fullOrgTree.value,
      'SystemOrgs.refreshFullOrgTree'
    )
  }
}

async function handleDelete(row: OrgTreeNode) {
  try {
    await ElMessageBox.confirm(
      // 确定删除组织机构「{name} ({code})」及其所有下级机构吗？
      t('system.org.deleteConfirm', { name: row.orgName, code: row.orgCode }),
      // 删除组织机构
      t('system.org.deleteTitle'),
      {
        type: 'warning',
        // 删除
        confirmButtonText: t('common.delete'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    await systemApi.deleteOrg(row.id)
    await handleSubmitted()
    // 组织机构已删除
    ElMessage.success(t('system.org.deleteSuccess'))
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 删除失败
      showApiError(err, t('system.org.deleteFailed'))
    }
  }
}
const { t } = useI18n()
</script>

<template>
  <!-- 组织机构 / 维护多级组织架构树与部门负责人 -->
  <CudxPage :title="t('system.org.title')" :subtitle="t('system.org.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:org:create">
        <!-- 新增机构 -->
        <el-button type="primary" @click="formRef?.openCreate()">+ {{ t('system.org.create') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :loading="tableRef?.loading" @click="tableRef?.reload()">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载组织机构树失败 -->
    <CudxTable
      ref="tableRef"
      :request="systemApi.listOrgTree"
      :query="query"
      :pagination="false"
      tree
      :error-message="t('system.org.loadTreeFailed')"
      @loaded="handleLoaded"
    >
      <template #search="{ search }">
        <!-- 搜索机构名称 / 编码 / 负责人 -->
        <el-input
          v-model="query.keyword"
          :placeholder="t('system.org.searchPlaceholder')"
          clearable
          style="width: 240px"
          @keyup.enter="search"
          @clear="search"
        />
        <!-- 机构状态 -->
        <BizDictSelect
          v-model="query.status"
          code="sys_common_status"
          :placeholder="t('system.org.statusPlaceholder')"
          style="width: 130px"
          @change="search"
        />
      </template>

      <!-- 机构名称 -->
      <el-table-column prop="orgName" :label="t('system.org.orgName')" min-width="200" />
      <!-- 机构编码 -->
      <el-table-column prop="orgCode" :label="t('system.org.orgCode')" width="150" />
      <!-- 上级路径 -->
      <el-table-column :label="t('system.org.ancestorPath')" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.ancestorNames" class="path-text">{{ row.ancestorNames }}</span>
          <span v-else class="muted-text">-</span>
        </template>
      </el-table-column>
      <!-- 负责人 -->
      <el-table-column :label="t('system.org.leader')" width="120">
        <template #default="{ row }">
          <span v-if="row.leaderName">{{ row.leaderName }}</span>
          <!-- 未设置 -->
          <span v-else class="muted-text">{{ t('system.org.leaderUnset') }}</span>
        </template>
      </el-table-column>
      <!-- 联系电话 -->
      <el-table-column prop="phone" :label="t('system.org.phone')" width="140" />
      <!-- 排序 -->
      <el-table-column prop="sortOrder" :label="t('system.org.sortOrder')" width="76" align="center" />
      <!-- 状态 -->
      <el-table-column :label="t('common.status')" width="84" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_common_status" :value="row.status" />
        </template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="245" fixed="right">
        <template #default="{ row }">
          <AuthPermission perm="sys:org:create">
            <!-- 新增下级 -->
            <el-button size="small" type="success" link :icon="Plus" @click="formRef?.openCreate(row)">{{ t('system.org.createChild') }}</el-button>
          </AuthPermission>
          <AuthPermission perm="sys:org:edit">
            <!-- 编辑 -->
            <el-button size="small" type="primary" link :icon="Edit" @click="formRef?.openEdit(row)">{{ t('common.edit') }}</el-button>
          </AuthPermission>
          <AuthPermission perm="sys:org:delete">
            <!-- 删除 -->
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(row)">{{ t('common.delete') }}</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <OrgForm ref="formRef" :org-tree="fullOrgTree" @submitted="handleSubmitted" />
  </CudxPage>
</template>

<style scoped>
.path-text {
  font-size: 13px;
  color: var(--cudx-text-secondary);
}

.muted-text {
  color: var(--cudx-text-placeholder);
  font-size: 12px;
}
</style>
