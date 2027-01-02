<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Key } from '@element-plus/icons-vue'
import { systemApi, type PermissionItem, type RoleItem } from '@/api/system'
import { showApiError } from '@/utils/http'
import { logWarn, withFallback } from '@/utils/errorLog'
import { useAuthStore } from '@/stores/auth'
import { useDict } from '@/composables/useDict'
import { registerDynamicRoutes } from '@/router'
import CudxPage from '@/components/CudxPage.vue'
import CudxTable, { type CudxTableInstance } from '@/components/CudxTable.vue'
import CudxLinkButton from '@/components/CudxLinkButton.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import RoleForm from './Form.vue'
import RoleAuthForm from './AuthForm.vue'
import RolePermPopover from './RolePermPopover.vue'

defineOptions({ name: 'SystemRolesView' })

useDict('sys_data_scope')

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
  } catch (err: unknown) {
    logWarn('SystemRoles', '同步当前用户权限与动态菜单失败', err)
  }
}

async function loadPermissions() {
  permissions.value = await withFallback(systemApi.listPermissions(), [], 'SystemRoles.listPermissions')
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
      // 确定删除角色「{name} ({code})」？
      t('system.role.deleteConfirm', { name: role.roleName, code: role.roleCode }),
      // 删除角色
      t('system.role.deleteTitle'),
      {
        type: 'warning',
        // 删除
        confirmButtonText: t('common.delete'),
        // 取消
        cancelButtonText: t('common.cancel')
      }
    )
    await systemApi.deleteRole(role.roleCode)
    await handleSubmitted()
    // 角色已删除
    ElMessage.success(t('system.role.deleteSuccess'))
  } catch (err: any) {
    if (err !== 'cancel' && err !== 'close') {
      // 删除角色失败
      showApiError(err, t('system.role.deleteFailed'))
    }
  }
}

const { t } = useI18n()
onMounted(loadPermissions)
</script>

<template>
  <!-- 角色授权 / 配置角色数据权限范围、菜单按钮权限及可用技能白名单 -->
  <CudxPage :title="t('system.role.title')" :subtitle="t('system.role.subtitle')">
    <template #actions>
      <AuthPermission perm="sys:role:create">
        <!-- 新增角色 -->
        <el-button type="primary" @click="roleFormRef?.openCreate()">+ {{ t('system.role.create') }}</el-button>
      </AuthPermission>
      <!-- 刷新 -->
      <el-button :loading="tableRef?.loading" @click="handleRefresh">{{ t('common.refresh') }}</el-button>
    </template>

    <!-- i18n(error-message): 加载角色列表失败 -->
    <CudxTable
      ref="tableRef"
      :request="systemApi.listRoles"
      :pagination="false"
      row-key="id"
      :error-message="t('system.role.loadFailed')"
    >
      <!-- 角色编码 -->
      <el-table-column prop="roleCode" :label="t('system.role.roleCode')" width="130" />
      <!-- 角色名称 -->
      <el-table-column prop="roleName" :label="t('system.role.roleName')" width="120" />
      <!-- 数据权限 -->
      <el-table-column :label="t('system.role.dataScope')" width="130" align="center">
        <template #default="{ row }">
          <BizDictTag code="sys_data_scope" :value="row.dataScope || 'SELF'" effect="plain" />
        </template>
      </el-table-column>
      <!-- 描述 -->
      <el-table-column prop="description" :label="t('system.role.description')" min-width="160" show-overflow-tooltip />
      <!-- 菜单与按钮权限 -->
      <el-table-column :label="t('system.role.menuButtonPerms')" min-width="290">
        <template #default="{ row }">
          <RolePermPopover :perm-codes="row.permCodes" :permissions="permissions" />
        </template>
      </el-table-column>
      <!-- Agent 技能白名单 -->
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
                    <!-- 已授权技能（共 {count} 项） -->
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
          <!-- 无可用技能 -->
          <span v-else class="muted-text">{{ t('system.role.noSkills') }}</span>
        </template>
      </el-table-column>
      <!-- 操作 -->
      <el-table-column :label="t('common.actions')" width="185" fixed="right">
        <template #default="{ row }">
          <!-- 编辑授权 -->
          <CudxLinkButton
            :perm="['sys:role:edit', 'sys:role:auth', 'sys:role:manage', 'sys:skill:grant']"
            :icon="Key"
            @click="authFormRef?.open(row)"
          >
            {{ t('system.role.editAuth') }}
          </CudxLinkButton>
          <!-- 删除 -->
          <CudxLinkButton v-if="!row.isAdmin" preset="delete" perm="sys:role:delete" @click="handleDeleteRole(row)">{{ t('common.delete') }}</CudxLinkButton>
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
  color: var(--cudx-accent-text);
  background-color: var(--cudx-accent-bg);
  border: 1px solid var(--cudx-accent-border);
  cursor: pointer;
  flex-shrink: 0;
  transition: background-color 0.18s ease, border-color 0.18s ease;
}

.overflow-badge:hover {
  background-color: var(--cudx-accent-bg-hover);
  border-color: var(--el-color-primary);
}

.overflow-badge.is-skill {
  color: var(--cudx-success-text);
  background-color: var(--cudx-success-bg);
  border-color: var(--cudx-success-border);
}

.overflow-badge.is-skill:hover {
  background-color: var(--cudx-success-bg);
  border-color: var(--el-color-success);
}

.skill-popover-header {
  padding-bottom: 8px;
  margin-bottom: 10px;
  border-bottom: 1px solid var(--cudx-border-lighter);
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
