<script setup lang="ts">
import { computed, nextTick, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, type ElTree } from 'element-plus'
import type { MenuTreeNode } from '@/api/auth'
import { skillsApi, type SkillSummary } from '@/api/skills'
import { systemApi, type DataScopeType, type OrgTreeNode, type RoleItem } from '@/api/system'
import { showApiError } from '@/utils/http'
import { withFallback } from '@/utils/errorLog'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()
const visible = ref(false)
const submitting = ref(false)
const menuLoading = ref(false)
const orgLoading = ref(false)
const skillsLoading = ref(false)
const treeDataLoading = computed(() => menuLoading.value || orgLoading.value)
const menuTree = ref<MenuTreeNode[]>([])
const orgTree = ref<OrgTreeNode[]>([])
const allSkills = ref<SkillSummary[]>([])
const permTreeRef = ref<InstanceType<typeof ElTree> | null>(null)
const orgTreeRef = ref<InstanceType<typeof ElTree> | null>(null)
let loadSeq = 0

const form = reactive({
  roleCode: '',
  roleName: '',
  isAdmin: false,
  dataScope: 'ORG_AND_CHILD' as DataScopeType,
  customOrgIds: [] as string[],
  permCodes: [] as string[],
  skillNames: [] as string[]
})

async function open(role: RoleItem) {
  const seq = ++loadSeq
  form.roleCode = role.roleCode
  form.roleName = role.roleName
  form.isAdmin = role.isAdmin
  form.dataScope = role.dataScope || (role.isAdmin ? 'ALL' : 'ORG_AND_CHILD')
  form.customOrgIds = [...(role.customOrgIds || [])]
  form.permCodes = [...role.permCodes]
  form.skillNames = [...role.skillNames]
  visible.value = true

  menuLoading.value = true
  orgLoading.value = true
  skillsLoading.value = true

  await nextTick()
  permTreeRef.value?.setCheckedKeys([], false)
  orgTreeRef.value?.setCheckedKeys([], false)

  const loadMenuTree = withFallback(
    systemApi.listMenuTree(),
    [] as MenuTreeNode[],
    'RoleAuthForm.listMenuTree'
  )
    .then(async (mTree) => {
      if (seq !== loadSeq) return
      menuTree.value = mTree
      await nextTick()
      if (seq !== loadSeq) return
      permTreeRef.value?.setCheckedKeys(form.permCodes, false)
    })
    .finally(() => {
      if (seq === loadSeq) {
        menuLoading.value = false
      }
    })

  const loadOrgTree = withFallback(
    systemApi.listOrgTree(),
    [] as OrgTreeNode[],
    'RoleAuthForm.listOrgTree'
  )
    .then(async (oTree) => {
      if (seq !== loadSeq) return
      orgTree.value = oTree
      await nextTick()
      if (seq !== loadSeq) return
      if (form.dataScope === 'CUSTOM') {
        orgTreeRef.value?.setCheckedKeys(form.customOrgIds, false)
      }
    })
    .finally(() => {
      if (seq === loadSeq) {
        orgLoading.value = false
      }
    })

  const loadSkills = withFallback(
    skillsApi.listAdminAllSkills(),
    [] as SkillSummary[],
    'RoleAuthForm.listAdminAllSkills'
  )
    .then((sList) => {
      if (seq !== loadSeq) return
      allSkills.value = sList
    })
    .finally(() => {
      if (seq === loadSeq) {
        skillsLoading.value = false
      }
    })

  await Promise.all([loadMenuTree, loadOrgTree, loadSkills])
}

async function handleScopeChange() {
  if (form.dataScope === 'CUSTOM') {
    await nextTick()
    orgTreeRef.value?.setCheckedKeys(form.customOrgIds, false)
  }
}

async function handleSubmit() {
  const checkedKeys = (permTreeRef.value?.getCheckedKeys(false) as string[]) || form.permCodes
  const customOrgIds =
    form.dataScope === 'CUSTOM'
      ? ((orgTreeRef.value?.getCheckedKeys(false) as string[]) || form.customOrgIds)
      : []
  if (form.dataScope === 'CUSTOM' && customOrgIds.length === 0) {
    // 自定义数据权限至少需要选择一个组织机构
    ElMessage.warning(t('system.role.customOrgsRequired'))
    return
  }
  submitting.value = true
  try {
    await systemApi.updateRoleDataScope(form.roleCode, form.dataScope, customOrgIds)
    await systemApi.updateRolePermissions(form.roleCode, checkedKeys)
    await systemApi.updateRoleSkills(form.roleCode, form.skillNames)
    visible.value = false
    // 已保存角色「{name}」的功能权限、数据权限与技能白名单
    ElMessage.success(t('system.role.saveAuthSuccess', { name: form.roleName }))
    emit('submitted')
  } catch (err: any) {
    // 保存授权失败
    showApiError(err, t('system.role.saveAuthFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 编辑角色授权：{name} ({code}) -->
  <CudxDialog v-model="visible" :title="t('system.role.editAuthTitle', { name: form.roleName, code: form.roleCode })" width="640px">
    <el-form :model="form" label-width="150px">
      <!-- 数据权限范围 -->
      <el-form-item :label="t('system.role.dataScopeLabel')">
        <BizDictSelect
          v-model="form.dataScope"
          code="sys_data_scope"
          :clearable="false"
          :disabled="form.isAdmin"
          @change="handleScopeChange"
        />
      </el-form-item>
      <!-- 自定义可见组织 -->
      <el-form-item v-if="form.dataScope === 'CUSTOM'" :label="t('system.role.customOrgs')" required>
        <!-- 加载组织架构... -->
        <div
          v-loading="orgLoading"
          :element-loading-text="t('system.role.loadingOrgs')"
          class="perm-tree-box perm-tree-box--org"
        >
          <el-scrollbar max-height="180px">
            <!-- 暂无组织数据 -->
            <el-tree
              ref="orgTreeRef"
              :data="orgTree"
              node-key="id"
              show-checkbox
              check-strictly
              default-expand-all
              :empty-text="orgLoading ? '' : t('system.role.emptyOrgs')"
              :props="{ label: 'orgName', children: 'children' }"
            />
          </el-scrollbar>
        </div>
      </el-form-item>
      <!-- 菜单与按钮权限 -->
      <el-form-item :label="t('system.role.menuButtonPerms')">
        <!-- 加载菜单与按钮权限... -->
        <div
          v-loading="menuLoading"
          :element-loading-text="t('system.role.loadingPerms')"
          class="perm-tree-box perm-tree-box--menu"
        >
          <el-scrollbar max-height="280px">
            <!-- 暂无权限数据 -->
            <el-tree
              ref="permTreeRef"
              :data="menuTree"
              node-key="permCode"
              show-checkbox
              check-strictly
              default-expand-all
              :empty-text="menuLoading ? '' : t('system.role.emptyPerms')"
              :props="{ label: 'permName', children: 'children' }"
            >
              <template #default="{ data }">
                <span class="tree-node-row">
                  <span>{{ data.permName }}</span>
                  <BizDictTag
                    code="sys_perm_type"
                    :value="data.permType"
                    style="margin-left: 6px"
                  />
                  <span class="tree-node-code">{{ data.permCode }}</span>
                </span>
              </template>
            </el-tree>
          </el-scrollbar>
        </div>
      </el-form-item>
      <!-- Agent 技能白名单 -->
      <el-form-item :label="t('system.role.skillAllowlist')">
        <!-- 选择允许该角色在对话中使用的技能 -->
        <el-select
          v-model="form.skillNames"
          multiple
          filterable
          clearable
          :loading="skillsLoading"
          style="width: 100%"
          :placeholder="t('system.role.skillPlaceholder')"
        >
          <el-option v-for="sk in allSkills" :key="sk.name" :label="sk.name" :value="sk.name" />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 保存授权 -->
      <el-button type="primary" :loading="submitting" :disabled="treeDataLoading" @click="handleSubmit">{{ t('system.role.saveAuth') }}</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.perm-tree-box {
  width: 100%;
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  padding: 6px 4px 6px 8px;
}
.perm-tree-box--menu {
  min-height: 180px;
}
.perm-tree-box--org {
  min-height: 120px;
}
.tree-node-row { display: inline-flex; align-items: center; font-size: 13px; }
.tree-node-code { margin-left: 8px; font-size: 11.5px; color: #94a3b8; }
</style>
