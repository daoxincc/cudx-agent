<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Key } from '@element-plus/icons-vue'
import { systemApi, type PermissionItem, type RoleItem } from '@/api/system'
import { showApiError } from '@/utils/http'
import { useAuthStore } from '@/stores/auth'
import { registerDynamicRoutes } from '@/router'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import RoleForm from './Form.vue'
import RoleAuthForm from './AuthForm.vue'
import RolePermPopover from './RolePermPopover.vue'

const authStore = useAuthStore()

const permissions = ref<PermissionItem[]>([])
const tableRef = ref<CudxTableInstance<RoleItem> | null>(null)
const roleFormRef = ref<InstanceType<typeof RoleForm> | null>(null)
const authFormRef = ref<InstanceType<typeof RoleAuthForm> | null>(null)

const PREVIEW_SKILL_LIMIT = 2

async function syncCurrentUserSession() {
  try {
    const profile = await authStore.fetchCurrentUser()
    registerDynamicRoutes(profile.menus || [])
    authStore.markRoutesLoaded(true)
  } catch {
    // ignore
  }
}

async function loadPermissions() {
  permissions.value = await systemApi.listPermissions().catch(() => [])
}

async function handleRefresh() {
  await Promise.all([loadPermissions(), tableRef.value?.reload()])
}

async function handleSubmitted() {
  await handleRefresh()
  await syncCurrentUserSession()
}

async function handleDeleteRole(role: RoleItem) {
  try {
    await ElMessageBox.confirm(
      t('system.role.deleteConfirm', { name: role.roleName, code: role.roleCode }),
      t('system.role.deleteTitle'),
      {
        type: 'warning',
        confirmButtonText: t('common.delete'),
        cancelButtonText: t('common.cancel')
      }
    )
    await systemApi.deleteRole(role.roleCode)
    await handleSubmitted()
    ElMessage.success(t('system.role.deleteSuccess'))
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      showApiError(err, t('system.role.deleteFailed'))
    }
  }
}

const { t } = useI18n()
onMounted(loadPermissions)
</script>

<template>
  <CudxPage :title="t('system.role.title')" :subtitle="t('system.role.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:role:create">
        <el-button type="primary" @click="roleFormRef?.openCreate()">+ {{ t('system.role.create') }}</el-button>
      </AuthPermission>
      <el-button :loading="tableRef?.loading" @click="handleRefresh">{{ t('common.refresh') }}</el-button>
    </template>

    <CudxTable
      ref="tableRef"
      :request="systemApi.listRoles"
      :pagination="false"
      row-key="id"
      :error-message="t('system.role.loadFailed')"
    >
      <el-table-column prop="roleCode" :label="t('system.role.roleCode')" width="130" />
      <el-table-column prop="roleName" :label="t('system.role.roleName')" width="120" />
      <el-table-column :label="t('system.role.dataScope')" width="130" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_data_scope" :value="row.dataScope || 'SELF'" effect="plain" />
        </template>
      </el-table-column>
      <el-table-column prop="description" :label="t('system.role.description')" min-width="160" show-overflow-tooltip />
      <el-table-column :label="t('system.role.menuButtonPerms')" min-width="290">
        <template #default="{ row }">
          <RolePermPopover :perm-codes="row.permCodes" :permissions="permissions" />
        </template>
      </el-table-column>
      <el-table-column :label="t('system.role.skillAllowlist')" min-width="220">
        <template #default="{ row }">
          <template v-if="row.skillNames && row.skillNames.length > 0">
            <div class="compact-tag-row">
              <el-tag
                v-for="sk in row.skillNames.slice(0, PREVIEW_SKILL_LIMIT)"
                :key="sk"
                size="small"
                type="success"
                effect="plain"
                class="compact-tag"
                :title="sk"
              >
                {{ sk }}
              </el-tag>
              <el-popover
                v-if="row.skillNames.length > PREVIEW_SKILL_LIMIT"
                placement="bottom-start"
                :width="320"
                trigger="hover"
                :show-after="120"
              >
                <template #reference>
                  <span class="overflow-badge is-skill">+{{ row.skillNames.length - PREVIEW_SKILL_LIMIT }}</span>
                </template>
                <div class="perm-popover">
                  <div class="skill-popover-header">
                    <span class="skill-popover-title">{{ t('system.role.grantedSkillsTitle', { count: row.skillNames.length }) }}</span>
                  </div>
                  <el-scrollbar max-height="200px">
                    <div class="tag-list" style="padding: 2px 6px 2px 0">
                      <el-tag v-for="sk in row.skillNames" :key="sk" size="small" type="success" effect="plain">
                        {{ sk }}
                      </el-tag>
                    </div>
                  </el-scrollbar>
                </div>
              </el-popover>
            </div>
          </template>
          <span v-else class="muted-text">{{ t('system.role.noSkills') }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('common.actions')" width="185" fixed="right">
        <template #default="{ row }">
          <AuthPermission :perm="['sys:role:edit', 'sys:role:auth', 'sys:role:manage', 'sys:skill:grant']">
            <el-button size="small" type="primary" link :icon="Key" @click="authFormRef?.open(row)">{{ t('system.role.editAuth') }}</el-button>
          </AuthPermission>
          <AuthPermission v-if="!row.isAdmin" perm="sys:role:delete">
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDeleteRole(row)">{{ t('common.delete') }}</el-button>
          </AuthPermission>
        </template>
      </el-table-column>
    </CudxTable>

    <RoleForm ref="roleFormRef" @submitted="handleSubmitted" />
    <RoleAuthForm ref="authFormRef" @submitted="handleSubmitted" />
  </CudxPage>
</template>

<style scoped>
.compact-tag-row {
  display: flex;
  align-items: center;
  flex-wrap: nowrap;
  gap: 5px;
  min-width: 0;
}

.compact-tag {
  max-width: 108px;
  overflow: hidden;
  flex-shrink: 1;
}

.compact-tag :deep(.el-tag__content) {
  display: block;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.overflow-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 22px;
  padding: 0 7px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 500;
  color: #409eff;
  background-color: var(--cudx-accent-bg-hover);
  border: 1px solid #d9ecff;
  cursor: pointer;
  flex-shrink: 0;
  transition: background-color 0.18s ease, border-color 0.18s ease;
}

.overflow-badge:hover {
  background-color: #d9ecff;
  border-color: #a0cfff;
}

.overflow-badge.is-skill {
  color: #67c23a;
  background-color: var(--cudx-success-bg);
  border-color: #e1f3d8;
}

.overflow-badge.is-skill:hover {
  background-color: var(--cudx-success-bg);
  border-color: #b3e19d;
}

.skill-popover-header {
  padding-bottom: 8px;
  margin-bottom: 10px;
  border-bottom: 1px solid #f1f5f9;
}

.skill-popover-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.muted-text {
  color: var(--cudx-text-placeholder);
  font-size: 12px;
}
</style>
