<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  systemApi,
  type OrgTreeNode,
  type RoleItem,
  type UserOptionItem
} from '@/api/system'
import { showApiError } from '@/utils/http'
import { i18n } from '@/locales'
import CudxDialog from '@/components/CudxDialog.vue'
import StarterRuleTab from './StarterRuleTab.vue'
import SelectedSummaryPanel from './SelectedSummaryPanel.vue'
import ParticipantSimpleListTab, { type SimplePickRow } from './ParticipantSimpleListTab.vue'
import ParticipantOrgTab from './ParticipantOrgTab.vue'
import {
  participantItemKey,
  type FormUserFieldOption,
  type OrgResolveMode,
  type ParticipantItem,
  type ParticipantType,
  type StarterRuleType
} from './types'

const props = defineProps<{
  title: string
  allowedTypes: ParticipantType[]
  enableOrgLeaderMode: boolean
  formUserFields: FormUserFieldOption[]
  maxCount: number
}>()

const emit = defineEmits<{
  confirm: [items: ParticipantItem[]]
}>()

const t = i18n.global.t

const visible = shallowRef(false)
const activeTab = shallowRef<ParticipantType>('USER')
const draftList = ref<ParticipantItem[]>([])

const userKeyword = shallowRef('')
const userLoading = shallowRef(false)
const userOptions = ref<UserOptionItem[]>([])
let userDebounceTimer: ReturnType<typeof setTimeout> | null = null

const roleKeyword = shallowRef('')
const roleLoading = shallowRef(false)
const roleList = ref<RoleItem[]>([])
const roleLoaded = shallowRef(false)

const orgKeyword = shallowRef('')
const orgLoading = shallowRef(false)
const orgTree = ref<OrgTreeNode[]>([])
const orgLoaded = shallowRef(false)
const defaultOrgMode = shallowRef<OrgResolveMode>('MEMBERS')

const deptLeaderEscalate = shallowRef(false)
const upperLeaderLevel = shallowRef(1)
const upperLeaderEscalate = shallowRef(false)

const formFieldKeyword = shallowRef('')

const selectedUserIds = computed(
  () => new Set(draftList.value.filter((i) => i.type === 'USER').map((i) => i.id))
)
const selectedRoleIds = computed(
  () => new Set(draftList.value.filter((i) => i.type === 'ROLE').map((i) => i.id))
)
const selectedFormUserIds = computed(
  () => new Set(draftList.value.filter((i) => i.type === 'FORM_USER').map((i) => i.id))
)

const userRows = computed<SimplePickRow[]>(() =>
  userOptions.value.map((u) => ({
    id: u.id,
    name: u.nickname || u.username,
    sub: u.username
  }))
)

const filteredRoleRows = computed<SimplePickRow[]>(() => {
  const kw = roleKeyword.value.trim().toLowerCase()
  const list = kw
    ? roleList.value.filter(
        (r) => r.roleName.toLowerCase().includes(kw) || r.roleCode.toLowerCase().includes(kw)
      )
    : roleList.value
  return list.map((r) => ({ id: r.roleCode, name: r.roleName, sub: r.roleCode }))
})

const filteredFormUserRows = computed<SimplePickRow[]>(() => {
  const kw = formFieldKeyword.value.trim().toLowerCase()
  const list = Array.isArray(props.formUserFields) ? props.formUserFields : []
  const matched = kw
    ? list.filter((f) => f.label.toLowerCase().includes(kw) || f.field.toLowerCase().includes(kw))
    : list
  return matched.map((f) => ({ id: f.field, name: f.label, sub: f.field }))
})

function canAddMore(): boolean {
  if (props.maxCount > 0 && draftList.value.length >= props.maxCount) {
    // 最多只能选择 {max} 项
    ElMessage.warning(t('components.participantSelector.maxCountLimit', { max: props.maxCount }))
    return false
  }
  return true
}

function isOrgSelected(orgId: string, mode: OrgResolveMode): boolean {
  return draftList.value.some(
    (i) => i.type === 'ORG' && i.id === orgId && (i.extra?.orgMode || 'MEMBERS') === mode
  )
}

function toggleUserById(userId: string) {
  const user = userOptions.value.find((u) => u.id === userId)
  if (!user) return
  const idx = draftList.value.findIndex((i) => i.type === 'USER' && i.id === user.id)
  if (idx >= 0) {
    draftList.value.splice(idx, 1)
  } else if (canAddMore()) {
    draftList.value.push({
      type: 'USER',
      id: user.id,
      name: user.nickname || user.username,
      extra: { username: user.username }
    })
  }
}

function toggleRoleByCode(roleCode: string) {
  const role = roleList.value.find((r) => r.roleCode === roleCode)
  if (!role) return
  const idx = draftList.value.findIndex((i) => i.type === 'ROLE' && i.id === role.roleCode)
  if (idx >= 0) {
    draftList.value.splice(idx, 1)
  } else if (canAddMore()) {
    draftList.value.push({ type: 'ROLE', id: role.roleCode, name: role.roleName })
  }
}

function toggleOrg(org: OrgTreeNode, mode: OrgResolveMode = defaultOrgMode.value) {
  const targetMode: OrgResolveMode = props.enableOrgLeaderMode ? mode : 'MEMBERS'
  const idx = draftList.value.findIndex(
    (i) => i.type === 'ORG' && i.id === org.id && (i.extra?.orgMode || 'MEMBERS') === targetMode
  )
  if (idx >= 0) {
    draftList.value.splice(idx, 1)
  } else if (canAddMore()) {
    draftList.value.push({
      type: 'ORG',
      id: org.id,
      name: org.orgName,
      extra: { orgMode: targetMode }
    })
  }
}

function toggleStarterRule(ruleType: StarterRuleType) {
  if (ruleType === 'UPPER_LEADER') {
    const lv = Math.max(1, Math.min(5, upperLeaderLevel.value || 1))
    const idx = draftList.value.findIndex(
      (i) => i.type === 'STARTER' && i.id === 'UPPER_LEADER' && (i.extra?.level || 1) === lv
    )
    if (idx >= 0) {
      draftList.value.splice(idx, 1)
    } else if (canAddMore()) {
      draftList.value.push({
        type: 'STARTER',
        id: 'UPPER_LEADER',
        // 发起人第 {level} 级上级部门负责人
        name: t('components.participantSelector.upperLeaderName', { level: lv }),
        extra: { level: lv, escalateIfStarter: upperLeaderEscalate.value }
      })
    }
    return
  }

  const idx = draftList.value.findIndex((i) => i.type === 'STARTER' && i.id === ruleType)
  if (idx >= 0) {
    draftList.value.splice(idx, 1)
  } else if (canAddMore()) {
    const nameMap: Record<Exclude<StarterRuleType, 'UPPER_LEADER'>, string> = {
      // 发起人本人
      SELF: t('components.participantSelector.starterSelf'),
      // 发起人所属部门负责人
      DEPT_LEADER: t('components.participantSelector.starterDeptLeader'),
      // 发起人同部门成员
      DEPT_MEMBERS: t('components.participantSelector.starterDeptMembers')
    }
    draftList.value.push({
      type: 'STARTER',
      id: ruleType,
      name: nameMap[ruleType],
      extra: ruleType === 'DEPT_LEADER' ? { escalateIfStarter: deptLeaderEscalate.value } : undefined
    })
  }
}

function syncDeptLeaderEscalate(val: boolean) {
  const existing = draftList.value.find((i) => i.type === 'STARTER' && i.id === 'DEPT_LEADER')
  if (existing) {
    if (!existing.extra) existing.extra = {}
    existing.extra.escalateIfStarter = val
  }
}

function syncUpperLeaderEscalate(val: boolean) {
  const lv = Math.max(1, Math.min(5, upperLeaderLevel.value || 1))
  const existing = draftList.value.find(
    (i) => i.type === 'STARTER' && i.id === 'UPPER_LEADER' && (i.extra?.level || 1) === lv
  )
  if (existing) {
    if (!existing.extra) existing.extra = {}
    existing.extra.escalateIfStarter = val
  }
}

function toggleDraftStarterEscalate(item: ParticipantItem, val: boolean) {
  if (!item.extra) item.extra = {}
  item.extra.escalateIfStarter = val
  if (item.id === 'DEPT_LEADER') {
    deptLeaderEscalate.value = val
  } else if (item.id === 'UPPER_LEADER' && (item.extra.level || 1) === upperLeaderLevel.value) {
    upperLeaderEscalate.value = val
  }
}

function toggleFormUserByField(field: string) {
  const opt = props.formUserFields.find((f) => f.field === field)
  if (!opt) return
  const idx = draftList.value.findIndex((i) => i.type === 'FORM_USER' && i.id === opt.field)
  if (idx >= 0) {
    draftList.value.splice(idx, 1)
  } else if (canAddMore()) {
    draftList.value.push({ type: 'FORM_USER', id: opt.field, name: opt.label || opt.field })
  }
}

function updateDraftOrgMode(item: ParticipantItem, mode: OrgResolveMode) {
  if (item.type !== 'ORG') return
  const duplicate = draftList.value.some(
    (other) =>
      other !== item &&
      other.type === 'ORG' &&
      other.id === item.id &&
      (other.extra?.orgMode || 'MEMBERS') === mode
  )
  if (duplicate) {
    // 已存在相同解析模式的该组织
    ElMessage.warning(t('components.participantSelector.duplicateOrgMode'))
    return
  }
  if (!item.extra) item.extra = {}
  item.extra.orgMode = mode
}

function removeDraftItem(target: ParticipantItem) {
  const key = participantItemKey(target)
  draftList.value = draftList.value.filter((i) => participantItemKey(i) !== key)
}

async function fetchUsers(keyword = '') {
  userLoading.value = true
  try {
    userOptions.value = await systemApi.listUserOptions({
      keyword: keyword.trim() || undefined,
      status: 'ACTIVE',
      limit: 30
    })
  } catch (err: unknown) {
    // 加载人员列表失败
    showApiError(err, t('components.participantSelector.loadUsersFailed'))
  } finally {
    userLoading.value = false
  }
}

async function ensureRolesLoaded() {
  if (roleLoaded.value) return
  roleLoading.value = true
  try {
    roleList.value = await systemApi.listRoles()
    roleLoaded.value = true
  } catch (err: unknown) {
    // 加载角色列表失败
    showApiError(err, t('components.participantSelector.loadRolesFailed'))
  } finally {
    roleLoading.value = false
  }
}

async function ensureOrgTreeLoaded() {
  if (orgLoaded.value) return
  orgLoading.value = true
  try {
    orgTree.value = await systemApi.listOrgTree({ status: 'ACTIVE' })
    orgLoaded.value = true
  } catch (err: unknown) {
    // 加载组织机构树失败
    showApiError(err, t('components.participantSelector.loadOrgsFailed'))
  } finally {
    orgLoading.value = false
  }
}

watch(userKeyword, (val) => {
  if (!visible.value) return
  if (userDebounceTimer) clearTimeout(userDebounceTimer)
  userDebounceTimer = setTimeout(() => {
    void fetchUsers(val)
  }, 240)
})

watch(activeTab, (tab) => {
  if (!visible.value) return
  if (tab === 'ROLE') void ensureRolesLoaded()
  if (tab === 'ORG') void ensureOrgTreeLoaded()
})

async function open(initialItems: ParticipantItem[]) {
  draftList.value = initialItems.map((i) => ({
    ...i,
    extra: i.extra ? { ...i.extra } : undefined
  }))
  activeTab.value = props.allowedTypes[0] || 'USER'
  userKeyword.value = ''
  roleKeyword.value = ''
  orgKeyword.value = ''
  formFieldKeyword.value = ''
  const existingDeptLeader = draftList.value.find((i) => i.type === 'STARTER' && i.id === 'DEPT_LEADER')
  deptLeaderEscalate.value = Boolean(existingDeptLeader?.extra?.escalateIfStarter)
  upperLeaderLevel.value = 1
  const existingUpper1 = draftList.value.find(
    (i) => i.type === 'STARTER' && i.id === 'UPPER_LEADER' && (i.extra?.level || 1) === 1
  )
  upperLeaderEscalate.value = Boolean(existingUpper1?.extra?.escalateIfStarter)
  visible.value = true

  if (activeTab.value === 'USER') await fetchUsers('')
  else if (activeTab.value === 'ROLE') await ensureRolesLoaded()
  else if (activeTab.value === 'ORG') await ensureOrgTreeLoaded()
}

function handleConfirm() {
  const next = draftList.value.map((i) => ({
    ...i,
    extra: i.extra ? { ...i.extra } : undefined
  }))
  emit('confirm', next)
  visible.value = false
}

onBeforeUnmount(() => {
  if (userDebounceTimer) clearTimeout(userDebounceTimer)
})

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" :title="title" width="880px">
    <div class="selector-dialog-body">
      <div class="selector-left">
        <el-tabs v-model="activeTab" class="selector-tabs">
          <!-- 按人员 -->
          <el-tab-pane v-if="allowedTypes.includes('USER')" :label="t('components.participantSelector.tabUser')" name="USER">
            <!-- i18n(search-placeholder): 搜索姓名或账号 -->
            <!-- i18n(empty-description): 未找到匹配人员 -->
            <ParticipantSimpleListTab
              v-model:keyword="userKeyword"
              :items="userRows"
              :selected-ids="selectedUserIds"
              :loading="userLoading"
              :search-placeholder="t('components.participantSelector.searchUserPlaceholder')"
              :empty-description="t('components.participantSelector.emptyUser')"
              icon-kind="user"
              @toggle="toggleUserById"
            />
          </el-tab-pane>

          <!-- 按角色 -->
          <el-tab-pane v-if="allowedTypes.includes('ROLE')" :label="t('components.participantSelector.tabRole')" name="ROLE">
            <!-- i18n(search-placeholder): 搜索角色名称或编码 -->
            <!-- i18n(empty-description): 暂无匹配角色 -->
            <ParticipantSimpleListTab
              v-model:keyword="roleKeyword"
              :items="filteredRoleRows"
              :selected-ids="selectedRoleIds"
              :loading="roleLoading"
              :search-placeholder="t('components.participantSelector.searchRolePlaceholder')"
              :empty-description="t('components.participantSelector.emptyRole')"
              icon-kind="role"
              @toggle="toggleRoleByCode"
            />
          </el-tab-pane>

          <!-- 按组织机构 -->
          <el-tab-pane v-if="allowedTypes.includes('ORG')" :label="t('components.participantSelector.tabOrg')" name="ORG">
            <ParticipantOrgTab
              v-model:keyword="orgKeyword"
              v-model:org-mode="defaultOrgMode"
              :org-tree="orgTree"
              :loading="orgLoading"
              :enable-org-leader-mode="enableOrgLeaderMode"
              :is-org-selected="isOrgSelected"
              @toggle="toggleOrg"
            />
          </el-tab-pane>

          <!-- 发起人相关 -->
          <el-tab-pane v-if="allowedTypes.includes('STARTER')" :label="t('components.participantSelector.tabStarter')" name="STARTER">
            <StarterRuleTab
              v-model:dept-leader-escalate="deptLeaderEscalate"
              v-model:upper-leader-level="upperLeaderLevel"
              v-model:upper-leader-escalate="upperLeaderEscalate"
              :draft-list="draftList"
              @toggle="toggleStarterRule"
              @sync-dept-escalate="syncDeptLeaderEscalate"
              @sync-upper-escalate="syncUpperLeaderEscalate"
            />
          </el-tab-pane>

          <!-- 表单人员 -->
          <el-tab-pane v-if="allowedTypes.includes('FORM_USER')" :label="t('components.participantSelector.tabFormUser')" name="FORM_USER">
            <!-- i18n(search-placeholder): 搜索表单人员字段名称或编码 -->
            <!-- i18n(empty-description): 当前表单暂无「人员选择」字段 / 未找到匹配的表单人员字段 -->
            <ParticipantSimpleListTab
              v-model:keyword="formFieldKeyword"
              :items="filteredFormUserRows"
              :selected-ids="selectedFormUserIds"
              :search-placeholder="t('components.participantSelector.searchFormFieldPlaceholder')"
              :empty-description="
                formUserFields.length === 0
                  ? t('components.participantSelector.emptyFormFieldsNotConfigured')
                  : t('components.participantSelector.emptyFormFieldsNoMatch')
              "
              icon-kind="form"
              @toggle="toggleFormUserByField"
            />
          </el-tab-pane>
        </el-tabs>
      </div>

      <SelectedSummaryPanel
        :draft-list="draftList"
        :enable-org-leader-mode="enableOrgLeaderMode"
        @clear="draftList = []"
        @remove="removeDraftItem"
        @update-org-mode="updateDraftOrgMode"
        @toggle-starter-escalate="toggleDraftStarterEscalate"
      />
    </div>

    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" @click="handleConfirm">
        <!-- 确定选择（{count}） -->
        {{ t('components.participantSelector.confirmSelection', { count: draftList.length }) }}
      </el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.selector-dialog-body {
  display: grid;
  grid-template-columns: 1fr 290px;
  gap: 14px;
  height: 430px;
}

.selector-left {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
  background: var(--cudx-bg-surface);
}

.selector-tabs {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.selector-tabs :deep(.el-tabs__header) {
  margin: 0;
  padding: 0 12px;
  background: var(--cudx-bg-subtle);
}

.selector-tabs :deep(.el-tabs__content),
.selector-tabs :deep(.el-tab-pane) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
</style>
