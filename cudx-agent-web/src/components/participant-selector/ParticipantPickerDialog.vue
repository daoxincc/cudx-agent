<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ElMessage, type ElTree } from 'element-plus'
import { Document, OfficeBuilding, Search, User, UserFilled } from '@element-plus/icons-vue'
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

// 人员 Tab
const userKeyword = shallowRef('')
const userLoading = shallowRef(false)
const userOptions = ref<UserOptionItem[]>([])
let userDebounceTimer: ReturnType<typeof setTimeout> | null = null

// 角色 Tab
const roleKeyword = shallowRef('')
const roleLoading = shallowRef(false)
const roleList = ref<RoleItem[]>([])
const roleLoaded = shallowRef(false)

// 组织 Tab
const orgKeyword = shallowRef('')
const orgLoading = shallowRef(false)
const orgTree = ref<OrgTreeNode[]>([])
const orgLoaded = shallowRef(false)
const defaultOrgMode = shallowRef<OrgResolveMode>('MEMBERS')
const orgTreeRef = ref<InstanceType<typeof ElTree> | null>(null)

// 发起人维度 Tab
const deptLeaderEscalate = shallowRef(false)
const upperLeaderLevel = shallowRef(1)
const upperLeaderEscalate = shallowRef(false)

// 表单人员 Tab
const formFieldKeyword = shallowRef('')

const filteredRoles = computed(() => {
  const kw = roleKeyword.value.trim().toLowerCase()
  if (!kw) return roleList.value
  return roleList.value.filter(
    (r) => r.roleName.toLowerCase().includes(kw) || r.roleCode.toLowerCase().includes(kw)
  )
})

const filteredFormUserFields = computed(() => {
  const kw = formFieldKeyword.value.trim().toLowerCase()
  const list = Array.isArray(props.formUserFields) ? props.formUserFields : []
  if (!kw) return list
  return list.filter(
    (f) => f.label.toLowerCase().includes(kw) || f.field.toLowerCase().includes(kw)
  )
})

function canAddMore(): boolean {
  if (props.maxCount > 0 && draftList.value.length >= props.maxCount) {
    // 最多只能选择 {max} 项
    ElMessage.warning(t('components.participantSelector.maxCountLimit', { max: props.maxCount }))
    return false
  }
  return true
}

function isUserSelected(id: string): boolean {
  return draftList.value.some((i) => i.type === 'USER' && i.id === id)
}

function isRoleSelected(roleCode: string): boolean {
  return draftList.value.some((i) => i.type === 'ROLE' && i.id === roleCode)
}

function isOrgSelected(orgId: string, mode: OrgResolveMode): boolean {
  return draftList.value.some(
    (i) => i.type === 'ORG' && i.id === orgId && (i.extra?.orgMode || 'MEMBERS') === mode
  )
}

function isFormUserSelected(field: string): boolean {
  return draftList.value.some((i) => i.type === 'FORM_USER' && i.id === field)
}

function toggleUser(user: UserOptionItem) {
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

function toggleRole(role: RoleItem) {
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

function toggleFormUserField(opt: FormUserFieldOption) {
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

function filterOrgNode(value: string, data: OrgTreeNode) {
  if (!value) return true
  const kw = value.toLowerCase()
  return data.orgName.toLowerCase().includes(kw) || (data.orgCode || '').toLowerCase().includes(kw)
}

watch(userKeyword, (val) => {
  if (!visible.value) return
  if (userDebounceTimer) clearTimeout(userDebounceTimer)
  userDebounceTimer = setTimeout(() => {
    void fetchUsers(val)
  }, 240)
})

watch(orgKeyword, (val) => {
  orgTreeRef.value?.filter(val)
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
            <div class="tab-search">
              <!-- 搜索姓名或账号 -->
              <el-input
                v-model="userKeyword"
                :prefix-icon="Search"
                :placeholder="t('components.participantSelector.searchUserPlaceholder')"
                clearable
                size="small"
              />
            </div>
            <div v-loading="userLoading" class="tab-scroll-list">
              <div
                v-for="u in userOptions"
                :key="u.id"
                class="pick-row"
                :class="{ 'is-checked': isUserSelected(u.id) }"
                @click="toggleUser(u)"
              >
                <el-checkbox :model-value="isUserSelected(u.id)" @click.stop @change="toggleUser(u)" />
                <el-icon class="pick-icon pick-icon--user"><User /></el-icon>
                <div class="pick-row__text">
                  <span class="pick-row__name">{{ u.nickname || u.username }}</span>
                  <span class="pick-row__sub">{{ u.username }}</span>
                </div>
              </div>
              <!-- 未找到匹配人员 -->
              <el-empty
                v-if="!userLoading && userOptions.length === 0"
                :description="t('components.participantSelector.emptyUser')"
                :image-size="48"
              />
            </div>
          </el-tab-pane>

          <!-- 按角色 -->
          <el-tab-pane v-if="allowedTypes.includes('ROLE')" :label="t('components.participantSelector.tabRole')" name="ROLE">
            <div class="tab-search">
              <!-- 搜索角色名称或编码 -->
              <el-input
                v-model="roleKeyword"
                :prefix-icon="Search"
                :placeholder="t('components.participantSelector.searchRolePlaceholder')"
                clearable
                size="small"
              />
            </div>
            <div v-loading="roleLoading" class="tab-scroll-list">
              <div
                v-for="r in filteredRoles"
                :key="r.roleCode"
                class="pick-row"
                :class="{ 'is-checked': isRoleSelected(r.roleCode) }"
                @click="toggleRole(r)"
              >
                <el-checkbox :model-value="isRoleSelected(r.roleCode)" @click.stop @change="toggleRole(r)" />
                <el-icon class="pick-icon pick-icon--role"><UserFilled /></el-icon>
                <div class="pick-row__text">
                  <span class="pick-row__name">{{ r.roleName }}</span>
                  <span class="pick-row__sub">{{ r.roleCode }}</span>
                </div>
              </div>
              <!-- 暂无匹配角色 -->
              <el-empty
                v-if="!roleLoading && filteredRoles.length === 0"
                :description="t('components.participantSelector.emptyRole')"
                :image-size="48"
              />
            </div>
          </el-tab-pane>

          <!-- 按组织机构 -->
          <el-tab-pane v-if="allowedTypes.includes('ORG')" :label="t('components.participantSelector.tabOrg')" name="ORG">
            <div class="tab-search tab-search--org">
              <!-- 搜索组织名称或编码 -->
              <el-input
                v-model="orgKeyword"
                :prefix-icon="Search"
                :placeholder="t('components.participantSelector.searchOrgPlaceholder')"
                clearable
                size="small"
              />
              <el-radio-group v-if="enableOrgLeaderMode" v-model="defaultOrgMode" size="small">
                <!-- 按全员 -->
                <el-radio-button value="MEMBERS">{{ t('components.participantSelector.orgModeByMembers') }}</el-radio-button>
                <!-- 按负责人 -->
                <el-radio-button value="LEADER">{{ t('components.participantSelector.orgModeByLeader') }}</el-radio-button>
              </el-radio-group>
            </div>
            <div v-loading="orgLoading" class="tab-scroll-list">
              <el-tree
                ref="orgTreeRef"
                :data="orgTree"
                node-key="id"
                default-expand-all
                :expand-on-click-node="false"
                :filter-node-method="filterOrgNode as any"
                :props="{ label: 'orgName', children: 'children' }"
              >
                <template #default="{ data }">
                  <div class="org-tree-row" @click.stop="toggleOrg(data)">
                    <el-checkbox
                      :model-value="isOrgSelected(data.id, defaultOrgMode)"
                      @click.stop
                      @change="toggleOrg(data)"
                    />
                    <el-icon class="pick-icon pick-icon--org"><OfficeBuilding /></el-icon>
                    <span class="org-tree-row__name">{{ data.orgName }}</span>
                    <span v-if="data.leaderName" class="org-tree-row__leader">
                      <!-- 负责人：{name} -->
                      {{ t('components.participantSelector.orgLeaderPrefix', { name: data.leaderName }) }}
                    </span>
                  </div>
                </template>
              </el-tree>
              <!-- 暂无组织机构数据 -->
              <el-empty
                v-if="!orgLoading && orgTree.length === 0"
                :description="t('components.participantSelector.emptyOrg')"
                :image-size="48"
              />
            </div>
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
            <div class="tab-search">
              <!-- 搜索表单人员字段名称或编码 -->
              <el-input
                v-model="formFieldKeyword"
                :prefix-icon="Search"
                :placeholder="t('components.participantSelector.searchFormFieldPlaceholder')"
                clearable
                size="small"
              />
            </div>
            <div class="tab-scroll-list">
              <div
                v-for="f in filteredFormUserFields"
                :key="f.field"
                class="pick-row"
                :class="{ 'is-checked': isFormUserSelected(f.field) }"
                @click="toggleFormUserField(f)"
              >
                <el-checkbox
                  :model-value="isFormUserSelected(f.field)"
                  @click.stop
                  @change="toggleFormUserField(f)"
                />
                <el-icon class="pick-icon pick-icon--form"><Document /></el-icon>
                <div class="pick-row__text">
                  <span class="pick-row__name">{{ f.label }}</span>
                  <span class="pick-row__sub">{{ f.field }}</span>
                </div>
              </div>
              <!-- 当前表单暂无「人员选择」字段，请先在表单设计中添加 / 未找到匹配的表单人员字段 -->
              <el-empty
                v-if="filteredFormUserFields.length === 0"
                :description="
                  formUserFields.length === 0
                    ? t('components.participantSelector.emptyFormFieldsNotConfigured')
                    : t('components.participantSelector.emptyFormFieldsNoMatch')
                "
                :image-size="48"
              />
            </div>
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

.tab-search {
  padding: 10px 12px;
  border-bottom: 1px solid var(--cudx-border-lighter);
  flex-shrink: 0;
}

.tab-search--org {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tab-scroll-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px 10px;
}

.pick-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  border-radius: 6px;
  cursor: pointer;
  transition: background-color 0.12s ease;
}

.pick-row:hover {
  background: var(--cudx-bg-subtle);
}

.pick-row.is-checked {
  background: var(--cudx-accent-bg);
}

.pick-icon {
  flex-shrink: 0;
}

.pick-icon--user {
  color: #2563eb;
}

.pick-icon--role {
  color: #d97706;
}

.pick-icon--org {
  color: #059669;
}

.pick-icon--form {
  color: #6366f1;
}

.pick-row__text {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.pick-row__name {
  font-size: 13px;
  color: var(--cudx-text-heading);
  font-weight: 500;
}

.pick-row__sub {
  font-size: 11.5px;
  color: var(--cudx-text-placeholder);
  font-family: var(--cudx-font-mono);
}

.org-tree-row {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  padding-right: 8px;
}

.org-tree-row__name {
  font-size: 13px;
  color: var(--cudx-text-heading);
}

.org-tree-row__leader {
  margin-left: auto;
  font-size: 11.5px;
  color: var(--cudx-text-muted);
}
</style>
