<script setup lang="ts">
import { nextTick, reactive, ref } from 'vue'
import { ElMessage, type ElTree } from 'element-plus'
import type { MenuTreeNode } from '@/api/auth'
import { skillsApi, type SkillSummary } from '@/api/skills'
import { systemApi, type DataScopeType, type OrgTreeNode, type RoleItem } from '@/api/system'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const DATA_SCOPE_OPTIONS: { value: DataScopeType; label: string; desc: string }[] = [
  { value: 'ALL', label: '全部数据', desc: '可查看和操作本租户全部组织数据' },
  { value: 'ORG_AND_CHILD', label: '本组织及下级组织', desc: '可查看当前激活组织及其全部子孙组织数据' },
  { value: 'CUSTOM', label: '自定义组织', desc: '仅可查看下方勾选的指定组织数据' },
  { value: 'ORG', label: '仅本组织', desc: '仅可查看当前激活组织自身的数据' },
  { value: 'SELF', label: '仅本人数据', desc: '仅可查看在当前激活组织下由本人创建的数据' }
]

const visible = ref(false)
const submitting = ref(false)
const menuTree = ref<MenuTreeNode[]>([])
const orgTree = ref<OrgTreeNode[]>([])
const allSkills = ref<SkillSummary[]>([])
const permTreeRef = ref<InstanceType<typeof ElTree> | null>(null)
const orgTreeRef = ref<InstanceType<typeof ElTree> | null>(null)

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
  form.roleCode = role.roleCode
  form.roleName = role.roleName
  form.isAdmin = role.isAdmin
  form.dataScope = role.dataScope || (role.isAdmin ? 'ALL' : 'ORG_AND_CHILD')
  form.customOrgIds = [...(role.customOrgIds || [])]
  form.permCodes = [...role.permCodes]
  form.skillNames = [...role.skillNames]
  visible.value = true

  const [mTree, sList, oTree] = await Promise.all([
    systemApi.listMenuTree().catch(() => []),
    skillsApi.listAdminAllSkills().catch(() => []),
    systemApi.listOrgTree().catch(() => [])
  ])
  menuTree.value = mTree
  allSkills.value = sList
  orgTree.value = oTree
  await nextTick()
  permTreeRef.value?.setCheckedKeys(form.permCodes, false)
  if (form.dataScope === 'CUSTOM') {
    orgTreeRef.value?.setCheckedKeys(form.customOrgIds, false)
  }
}

async function handleScopeChange() {
  if (form.dataScope === 'CUSTOM') {
    await nextTick()
    orgTreeRef.value?.setCheckedKeys(form.customOrgIds, false)
  }
}

async function handleSubmit() {
  submitting.value = true
  try {
    const checkedKeys = (permTreeRef.value?.getCheckedKeys(false) as string[]) || form.permCodes
    const customOrgIds =
      form.dataScope === 'CUSTOM'
        ? ((orgTreeRef.value?.getCheckedKeys(false) as string[]) || form.customOrgIds)
        : []
    await Promise.all([
      systemApi.updateRolePermissions(form.roleCode, checkedKeys),
      systemApi.updateRoleSkills(form.roleCode, form.skillNames),
      systemApi.updateRoleDataScope(form.roleCode, form.dataScope, customOrgIds)
    ])
    visible.value = false
    ElMessage.success(`已保存角色「${form.roleName}」的功能权限、数据权限与技能白名单`)
    emit('submitted')
  } catch (err: any) {
    showApiError(err, '保存授权失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="`编辑角色授权：${form.roleName} (${form.roleCode})`" width="640px">
    <el-form :model="form" label-width="150px">
      <el-form-item label="数据权限范围">
        <el-select
          v-model="form.dataScope"
          :disabled="form.isAdmin"
          style="width: 100%"
          @change="handleScopeChange"
        >
          <el-option
            v-for="opt in DATA_SCOPE_OPTIONS"
            :key="opt.value"
            :label="`${opt.label} — ${opt.desc}`"
            :value="opt.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-if="form.dataScope === 'CUSTOM'" label="自定义可见组织">
        <div class="perm-tree-box">
          <el-scrollbar max-height="180px">
            <el-tree
              ref="orgTreeRef"
              :data="orgTree"
              node-key="id"
              show-checkbox
              check-strictly
              default-expand-all
              :props="{ label: 'orgName', children: 'children' }"
            />
          </el-scrollbar>
        </div>
      </el-form-item>
      <el-form-item label="菜单与按钮权限">
        <div class="perm-tree-box">
          <el-scrollbar max-height="280px">
            <el-tree
              ref="permTreeRef"
              :data="menuTree"
              node-key="permCode"
              show-checkbox
              check-strictly
              default-expand-all
              :props="{ label: 'permName', children: 'children' }"
            >
              <template #default="{ data }">
                <span class="tree-node-row">
                  <span>{{ data.permName }}</span>
                  <el-tag
                    size="small"
                    :type="data.permType === 'DIR' ? 'warning' : data.permType === 'MENU' ? 'primary' : 'info'"
                    style="margin-left: 6px"
                  >
                    {{ data.permType === 'DIR' ? '目录' : data.permType === 'MENU' ? '菜单' : '按钮' }}
                  </el-tag>
                  <span class="tree-node-code">{{ data.permCode }}</span>
                </span>
              </template>
            </el-tree>
          </el-scrollbar>
        </div>
      </el-form-item>
      <el-form-item label="Agent 技能白名单">
        <el-select
          v-model="form.skillNames"
          multiple
          filterable
          clearable
          style="width: 100%"
          placeholder="选择允许该角色在对话中使用的技能"
        >
          <el-option v-for="sk in allSkills" :key="sk.name" :label="sk.name" :value="sk.name" />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">保存授权</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.perm-tree-box {
  width: 100%;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  padding: 6px 4px 6px 8px;
}
.tree-node-row { display: inline-flex; align-items: center; font-size: 13px; }
.tree-node-code { margin-left: 8px; font-size: 11.5px; color: #94a3b8; }
</style>
