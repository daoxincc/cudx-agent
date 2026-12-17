<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage, type ElTree } from 'element-plus'
import {
  Avatar,
  Close,
  Delete,
  Document,
  OfficeBuilding,
  Plus,
  Search,
  User,
  UserFilled
} from '@element-plus/icons-vue'
import {
  systemApi,
  type OrgTreeNode,
  type RoleItem,
  type UserOptionItem
} from '../api/system'
import { showApiError } from '../utils/http'
import CudxDialog from './CudxDialog.vue'

export type ParticipantType = 'USER' | 'ROLE' | 'ORG' | 'STARTER' | 'FORM_USER'
export type OrgResolveMode = 'MEMBERS' | 'LEADER'
export type StarterRuleType = 'SELF' | 'DEPT_LEADER' | 'UPPER_LEADER' | 'DEPT_MEMBERS'

export interface FormUserFieldOption {
  field: string
  label: string
}

export interface ParticipantItem {
  type: ParticipantType
  id: string
  name: string
  extra?: {
    username?: string
    orgMode?: OrgResolveMode
    level?: number
    escalateIfStarter?: boolean
  }
}

defineOptions({
  name: 'BizParticipantSelector'
})

const props = withDefaults(
  defineProps<{
    modelValue?: ParticipantItem[]
    allowedTypes?: ParticipantType[]
    enableOrgLeaderMode?: boolean
    formUserFields?: FormUserFieldOption[]
    title?: string
    placeholder?: string
    disabled?: boolean
    maxCount?: number
  }>(),
  {
    modelValue: () => [],
    allowedTypes: () => ['USER', 'ROLE', 'ORG'],
    enableOrgLeaderMode: true,
    formUserFields: () => [],
    title: '选择参与对象（人员 / 角色 / 组织）',
    placeholder: '点击选择人员、角色或组织机构',
    disabled: false,
    maxCount: 0
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: ParticipantItem[]): void
  (e: 'change', value: ParticipantItem[]): void
}>()

const dialogVisible = ref(false)
const activeTab = ref<ParticipantType>('USER')
const draftList = ref<ParticipantItem[]>([])

// 人员 Tab 状态
const userKeyword = ref('')
const userLoading = ref(false)
const userOptions = ref<UserOptionItem[]>([])
let userDebounceTimer: ReturnType<typeof setTimeout> | null = null

// 角色 Tab 状态
const roleKeyword = ref('')
const roleLoading = ref(false)
const roleList = ref<RoleItem[]>([])
const roleLoaded = ref(false)

// 组织 Tab 状态
const orgKeyword = ref('')
const orgLoading = ref(false)
const orgTree = ref<OrgTreeNode[]>([])
const orgLoaded = ref(false)
const defaultOrgMode = ref<OrgResolveMode>('MEMBERS')
const orgTreeRef = ref<InstanceType<typeof ElTree> | null>(null)

// 发起人维度 Tab 状态（顺延开关默认关闭）
const deptLeaderEscalate = ref(false)
const upperLeaderLevel = ref(1)
const upperLeaderEscalate = ref(false)

// 表单人员 Tab 状态
const formFieldKeyword = ref('')

const safeValue = computed<ParticipantItem[]>(() => (Array.isArray(props.modelValue) ? props.modelValue : []))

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

const groupedDraft = computed(() => ({
  users: draftList.value.filter((i) => i.type === 'USER'),
  roles: draftList.value.filter((i) => i.type === 'ROLE'),
  orgs: draftList.value.filter((i) => i.type === 'ORG'),
  starters: draftList.value.filter((i) => i.type === 'STARTER'),
  formUsers: draftList.value.filter((i) => i.type === 'FORM_USER')
}))

function itemKey(item: Pick<ParticipantItem, 'type' | 'id' | 'extra'>): string {
  if (item.type === 'ORG') {
    return `ORG:${item.id}:${item.extra?.orgMode || 'MEMBERS'}`
  }
  if (item.type === 'STARTER' && item.id === 'UPPER_LEADER') {
    return `STARTER:UPPER_LEADER:${item.extra?.level || 1}`
  }
  return `${item.type}:${item.id}`
}

function formatTagLabel(item: ParticipantItem): string {
  if (item.type === 'ROLE') return `角色：${item.name}`
  if (item.type === 'ORG') {
    const suffix = item.extra?.orgMode === 'LEADER' ? '负责人' : '全员'
    return `组织：${item.name}（${suffix}）`
  }
  if (item.type === 'STARTER') {
    const escalateSuffix = item.extra?.escalateIfStarter ? '·顺延' : ''
    if (item.id === 'UPPER_LEADER') {
      const lv = item.extra?.level || 1
      return `发起人第${lv}级上级负责人${escalateSuffix}`
    }
    if (item.id === 'DEPT_LEADER') {
      return `发起人部门负责人${escalateSuffix}`
    }
    if (item.id === 'DEPT_MEMBERS') return '发起人同部门成员'
    return '发起人本人'
  }
  if (item.type === 'FORM_USER') {
    return `表单人员：${item.name}`
  }
  return item.name
}

function tagTypeOf(type: ParticipantType): 'primary' | 'warning' | 'success' | 'danger' | 'info' {
  if (type === 'ROLE') return 'warning'
  if (type === 'ORG') return 'success'
  if (type === 'STARTER') return 'danger'
  if (type === 'FORM_USER') return 'info'
  return 'primary'
}

function isStarterSelected(ruleType: StarterRuleType, level?: number): boolean {
  if (ruleType === 'UPPER_LEADER') {
    const lv = level ?? upperLeaderLevel.value
    return draftList.value.some(
      (i) => i.type === 'STARTER' && i.id === 'UPPER_LEADER' && (i.extra?.level || 1) === lv
    )
  }
  return draftList.value.some((i) => i.type === 'STARTER' && i.id === ruleType)
}

function isFormUserSelected(field: string): boolean {
  return draftList.value.some((i) => i.type === 'FORM_USER' && i.id === field)
}

function toggleStarterRule(ruleType: StarterRuleType) {
  if (ruleType === 'UPPER_LEADER') {
    const lv = Math.max(1, Math.min(5, upperLeaderLevel.value || 1))
    const idx = draftList.value.findIndex(
      (i) => i.type === 'STARTER' && i.id === 'UPPER_LEADER' && (i.extra?.level || 1) === lv
    )
    if (idx >= 0) {
      draftList.value.splice(idx, 1)
    } else {
      if (!canAddMore()) return
      draftList.value.push({
        type: 'STARTER',
        id: 'UPPER_LEADER',
        name: `发起人第 ${lv} 级上级部门负责人`,
        extra: { level: lv, escalateIfStarter: upperLeaderEscalate.value }
      })
    }
    return
  }

  const idx = draftList.value.findIndex((i) => i.type === 'STARTER' && i.id === ruleType)
  if (idx >= 0) {
    draftList.value.splice(idx, 1)
  } else {
    if (!canAddMore()) return
    const nameMap: Record<Exclude<StarterRuleType, 'UPPER_LEADER'>, string> = {
      SELF: '发起人本人',
      DEPT_LEADER: '发起人所属部门负责人',
      DEPT_MEMBERS: '发起人同部门成员'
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
  } else {
    if (!canAddMore()) return
    draftList.value.push({
      type: 'FORM_USER',
      id: opt.field,
      name: opt.label || opt.field
    })
  }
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

function canAddMore(): boolean {
  if (props.maxCount > 0 && draftList.value.length >= props.maxCount) {
    ElMessage.warning(`最多只能选择 ${props.maxCount} 项`)
    return false
  }
  return true
}

function toggleUser(user: UserOptionItem) {
  const idx = draftList.value.findIndex((i) => i.type === 'USER' && i.id === user.id)
  if (idx >= 0) {
    draftList.value.splice(idx, 1)
  } else {
    if (!canAddMore()) return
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
  } else {
    if (!canAddMore()) return
    draftList.value.push({
      type: 'ROLE',
      id: role.roleCode,
      name: role.roleName
    })
  }
}

function toggleOrg(org: OrgTreeNode, mode: OrgResolveMode = defaultOrgMode.value) {
  const targetMode: OrgResolveMode = props.enableOrgLeaderMode ? mode : 'MEMBERS'
  const idx = draftList.value.findIndex(
    (i) => i.type === 'ORG' && i.id === org.id && (i.extra?.orgMode || 'MEMBERS') === targetMode
  )
  if (idx >= 0) {
    draftList.value.splice(idx, 1)
  } else {
    if (!canAddMore()) return
    draftList.value.push({
      type: 'ORG',
      id: org.id,
      name: org.orgName,
      extra: { orgMode: targetMode }
    })
  }
}

function updateDraftOrgMode(item: ParticipantItem, mode: OrgResolveMode) {
  if (item.type !== 'ORG') return
  const duplicate = draftList.value.some(
    (other) => other !== item && other.type === 'ORG' && other.id === item.id && (other.extra?.orgMode || 'MEMBERS') === mode
  )
  if (duplicate) {
    ElMessage.warning('已存在相同解析模式的该组织')
    return
  }
  if (!item.extra) item.extra = {}
  item.extra.orgMode = mode
}

function removeDraftItem(target: ParticipantItem) {
  const key = itemKey(target)
  draftList.value = draftList.value.filter((i) => itemKey(i) !== key)
}

function removeInlineItem(target: ParticipantItem) {
  if (props.disabled) return
  const key = itemKey(target)
  const next = safeValue.value.filter((i) => itemKey(i) !== key)
  emit('update:modelValue', next)
  emit('change', next)
}

function clearDraft() {
  draftList.value = []
}

async function fetchUsers(keyword = '') {
  userLoading.value = true
  try {
    userOptions.value = await systemApi.listUserOptions({
      keyword: keyword.trim() || undefined,
      status: 'ACTIVE',
      limit: 30
    })
  } catch (err: any) {
    showApiError(err, '加载人员列表失败')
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
  } catch (err: any) {
    showApiError(err, '加载角色列表失败')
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
  } catch (err: any) {
    showApiError(err, '加载组织机构树失败')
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
  if (!dialogVisible.value) return
  if (userDebounceTimer) clearTimeout(userDebounceTimer)
  userDebounceTimer = setTimeout(() => {
    fetchUsers(val)
  }, 240)
})

watch(orgKeyword, (val) => {
  orgTreeRef.value?.filter(val)
})

watch(activeTab, (tab) => {
  if (!dialogVisible.value) return
  if (tab === 'ROLE') ensureRolesLoaded()
  if (tab === 'ORG') ensureOrgTreeLoaded()
})

async function openDialog() {
  if (props.disabled) return
  draftList.value = safeValue.value.map((i) => ({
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
  dialogVisible.value = true

  if (activeTab.value === 'USER') {
    await fetchUsers('')
  } else if (activeTab.value === 'ROLE') {
    await ensureRolesLoaded()
  } else if (activeTab.value === 'ORG') {
    await ensureOrgTreeLoaded()
  }
}

function handleConfirm() {
  const next = draftList.value.map((i) => ({
    ...i,
    extra: i.extra ? { ...i.extra } : undefined
  }))
  emit('update:modelValue', next)
  emit('change', next)
  dialogVisible.value = false
}

onBeforeUnmount(() => {
  if (userDebounceTimer) clearTimeout(userDebounceTimer)
})
</script>

<template>
  <div class="biz-participant-selector" :class="{ 'is-disabled': disabled }">
    <div class="selector-box" @click="openDialog">
      <div v-if="safeValue.length > 0" class="selector-tags" @click.stop>
        <el-tag
          v-for="item in safeValue"
          :key="itemKey(item)"
          :type="tagTypeOf(item.type)"
          size="small"
          effect="light"
          :closable="!disabled"
          @close="removeInlineItem(item)"
        >
          <span class="tag-inner">
            <el-icon :size="12">
              <User v-if="item.type === 'USER'" />
              <UserFilled v-else-if="item.type === 'ROLE'" />
              <OfficeBuilding v-else-if="item.type === 'ORG'" />
              <Avatar v-else-if="item.type === 'STARTER'" />
              <Document v-else />
            </el-icon>
            <span>{{ formatTagLabel(item) }}</span>
          </span>
        </el-tag>
      </div>
      <div v-else class="selector-placeholder">{{ placeholder }}</div>

      <div v-if="!disabled" class="selector-footer" @click.stop>
        <span class="selector-count">已选 {{ safeValue.length }} 项</span>
        <el-button type="primary" link size="small" :icon="Plus" @click="openDialog">
          选择参与对象
        </el-button>
      </div>
    </div>

    <CudxDialog v-model="dialogVisible" :title="title" width="880px">
      <div class="selector-dialog-body">
        <!-- 左栏：三类主体选择区 -->
        <div class="selector-left">
          <el-tabs v-model="activeTab" class="selector-tabs">
            <el-tab-pane v-if="allowedTypes.includes('USER')" label="按人员" name="USER">
              <div class="tab-search">
                <el-input
                  v-model="userKeyword"
                  :prefix-icon="Search"
                  placeholder="搜索姓名或账号"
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
                <el-empty v-if="!userLoading && userOptions.length === 0" description="未找到匹配人员" :image-size="48" />
              </div>
            </el-tab-pane>

            <el-tab-pane v-if="allowedTypes.includes('ROLE')" label="按角色" name="ROLE">
              <div class="tab-search">
                <el-input
                  v-model="roleKeyword"
                  :prefix-icon="Search"
                  placeholder="搜索角色名称或编码"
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
                <el-empty v-if="!roleLoading && filteredRoles.length === 0" description="暂无匹配角色" :image-size="48" />
              </div>
            </el-tab-pane>

            <el-tab-pane v-if="allowedTypes.includes('ORG')" label="按组织机构" name="ORG">
              <div class="tab-search tab-search--org">
                <el-input
                  v-model="orgKeyword"
                  :prefix-icon="Search"
                  placeholder="搜索组织名称或编码"
                  clearable
                  size="small"
                />
                <el-radio-group v-if="enableOrgLeaderMode" v-model="defaultOrgMode" size="small">
                  <el-radio-button value="MEMBERS">按全员</el-radio-button>
                  <el-radio-button value="LEADER">按负责人</el-radio-button>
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
                        负责人：{{ data.leaderName }}
                      </span>
                    </div>
                  </template>
                </el-tree>
                <el-empty v-if="!orgLoading && orgTree.length === 0" description="暂无组织机构数据" :image-size="48" />
              </div>
            </el-tab-pane>

            <el-tab-pane v-if="allowedTypes.includes('STARTER')" label="发起人相关" name="STARTER">
              <div class="tab-scroll-list starter-rule-list">
                <div
                  class="starter-card"
                  :class="{ 'is-checked': isStarterSelected('SELF') }"
                  @click="toggleStarterRule('SELF')"
                >
                  <div class="starter-card__top">
                    <el-checkbox
                      :model-value="isStarterSelected('SELF')"
                      @click.stop
                      @change="toggleStarterRule('SELF')"
                    />
                    <el-icon class="pick-icon pick-icon--starter"><Avatar /></el-icon>
                    <span class="starter-card__title">发起人本人</span>
                  </div>
                  <div class="starter-card__desc">将当前流程提交人作为参与对象，常用于确认、销假或抄送本人</div>
                </div>

                <div
                  class="starter-card"
                  :class="{ 'is-checked': isStarterSelected('DEPT_LEADER') }"
                  @click="toggleStarterRule('DEPT_LEADER')"
                >
                  <div class="starter-card__top">
                    <el-checkbox
                      :model-value="isStarterSelected('DEPT_LEADER')"
                      @click.stop
                      @change="toggleStarterRule('DEPT_LEADER')"
                    />
                    <el-icon class="pick-icon pick-icon--starter"><Avatar /></el-icon>
                    <span class="starter-card__title">发起人所属部门负责人</span>
                  </div>
                  <div class="starter-card__desc">按发起人所在组织的负责人实时解析（优先发起组织，其次主岗组织）</div>
                  <div class="starter-card__opts" @click.stop>
                    <el-checkbox
                      v-model="deptLeaderEscalate"
                      size="small"
                      @change="(val: any) => syncDeptLeaderEscalate(Boolean(val))"
                    >
                      负责人为发起人本人时向上顺延
                    </el-checkbox>
                  </div>
                </div>

                <div
                  class="starter-card"
                  :class="{ 'is-checked': isStarterSelected('UPPER_LEADER', upperLeaderLevel) }"
                >
                  <div class="starter-card__top">
                    <el-icon class="pick-icon pick-icon--starter"><Avatar /></el-icon>
                    <span class="starter-card__title">发起人上级部门负责人</span>
                    <el-button
                      size="small"
                      :type="isStarterSelected('UPPER_LEADER', upperLeaderLevel) ? 'danger' : 'primary'"
                      plain
                      style="margin-left: auto"
                      @click="toggleStarterRule('UPPER_LEADER')"
                    >
                      {{ isStarterSelected('UPPER_LEADER', upperLeaderLevel) ? `移除第 ${upperLeaderLevel} 级` : `添加第 ${upperLeaderLevel} 级` }}
                    </el-button>
                  </div>
                  <div class="starter-card__desc">沿组织树向上查找第 N 级父级部门负责人（可叠加添加多个层级）</div>
                  <div class="starter-card__opts">
                    <span class="starter-opt-label">向上级数：</span>
                    <el-input-number v-model="upperLeaderLevel" :min="1" :max="5" size="small" style="width: 96px" />
                    <el-checkbox
                      v-model="upperLeaderEscalate"
                      size="small"
                      @change="(val: any) => syncUpperLeaderEscalate(Boolean(val))"
                    >
                      负责人为发起人本人时向上顺延
                    </el-checkbox>
                  </div>
                </div>

                <div
                  class="starter-card"
                  :class="{ 'is-checked': isStarterSelected('DEPT_MEMBERS') }"
                  @click="toggleStarterRule('DEPT_MEMBERS')"
                >
                  <div class="starter-card__top">
                    <el-checkbox
                      :model-value="isStarterSelected('DEPT_MEMBERS')"
                      @click.stop
                      @change="toggleStarterRule('DEPT_MEMBERS')"
                    />
                    <el-icon class="pick-icon pick-icon--starter"><Avatar /></el-icon>
                    <span class="starter-card__title">发起人同部门成员</span>
                  </div>
                  <div class="starter-card__desc">实时展开与发起人同属一个组织机构的全部在职成员</div>
                </div>
              </div>
            </el-tab-pane>

            <el-tab-pane v-if="allowedTypes.includes('FORM_USER')" label="表单人员" name="FORM_USER">
              <div class="tab-search">
                <el-input
                  v-model="formFieldKeyword"
                  :prefix-icon="Search"
                  placeholder="搜索表单人员字段名称或编码"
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
                <el-empty
                  v-if="filteredFormUserFields.length === 0"
                  :description="
                    formUserFields.length === 0
                      ? '当前表单暂无「人员选择」字段，请先在表单设计中添加'
                      : '未找到匹配的表单人员字段'
                  "
                  :image-size="48"
                />
              </div>
            </el-tab-pane>
          </el-tabs>
        </div>

        <!-- 右栏：已选对象汇总区 -->
        <div class="selector-right">
          <div class="selector-right__header">
            <span>已选对象（{{ draftList.length }}）</span>
            <el-button
              v-if="draftList.length > 0"
              link
              type="danger"
              size="small"
              :icon="Delete"
              @click="clearDraft"
            >
              清空
            </el-button>
          </div>
          <div class="selector-right__body">
            <template v-if="draftList.length > 0">
              <div v-if="groupedDraft.users.length > 0" class="selected-group">
                <div class="selected-group__title">人员（{{ groupedDraft.users.length }}）</div>
                <div v-for="item in groupedDraft.users" :key="itemKey(item)" class="selected-row">
                  <el-icon class="pick-icon pick-icon--user"><User /></el-icon>
                  <span class="selected-row__name">{{ item.name }}</span>
                  <el-button link size="small" :icon="Close" @click="removeDraftItem(item)" />
                </div>
              </div>

              <div v-if="groupedDraft.roles.length > 0" class="selected-group">
                <div class="selected-group__title">角色（{{ groupedDraft.roles.length }}）</div>
                <div v-for="item in groupedDraft.roles" :key="itemKey(item)" class="selected-row">
                  <el-icon class="pick-icon pick-icon--role"><UserFilled /></el-icon>
                  <span class="selected-row__name">{{ item.name }}</span>
                  <el-button link size="small" :icon="Close" @click="removeDraftItem(item)" />
                </div>
              </div>

              <div v-if="groupedDraft.orgs.length > 0" class="selected-group">
                <div class="selected-group__title">组织机构（{{ groupedDraft.orgs.length }}）</div>
                <div v-for="item in groupedDraft.orgs" :key="itemKey(item)" class="selected-row">
                  <el-icon class="pick-icon pick-icon--org"><OfficeBuilding /></el-icon>
                  <span class="selected-row__name" :title="item.name">{{ item.name }}</span>
                  <el-select
                    v-if="enableOrgLeaderMode"
                    :model-value="item.extra?.orgMode || 'MEMBERS'"
                    size="small"
                    style="width: 82px; flex-shrink: 0"
                    @update:model-value="(val: OrgResolveMode) => updateDraftOrgMode(item, val)"
                  >
                    <el-option label="全员" value="MEMBERS" />
                    <el-option label="负责人" value="LEADER" />
                  </el-select>
                  <el-button link size="small" :icon="Close" @click="removeDraftItem(item)" />
                </div>
              </div>

              <div v-if="groupedDraft.starters.length > 0" class="selected-group">
                <div class="selected-group__title">发起人相关（{{ groupedDraft.starters.length }}）</div>
                <div v-for="item in groupedDraft.starters" :key="itemKey(item)" class="selected-row selected-row--starter">
                  <div class="selected-row__main">
                    <el-icon class="pick-icon pick-icon--starter"><Avatar /></el-icon>
                    <span class="selected-row__name" :title="formatTagLabel(item)">{{ formatTagLabel(item) }}</span>
                    <el-button link size="small" :icon="Close" @click="removeDraftItem(item)" />
                  </div>
                  <div
                    v-if="item.id === 'DEPT_LEADER' || item.id === 'UPPER_LEADER'"
                    class="selected-row__subopt"
                  >
                    <el-checkbox
                      :model-value="Boolean(item.extra?.escalateIfStarter)"
                      size="small"
                      @change="(val: any) => toggleDraftStarterEscalate(item, Boolean(val))"
                    >
                      本人负责时向上顺延
                    </el-checkbox>
                  </div>
                </div>
              </div>

              <div v-if="groupedDraft.formUsers.length > 0" class="selected-group">
                <div class="selected-group__title">表单人员（{{ groupedDraft.formUsers.length }}）</div>
                <div v-for="item in groupedDraft.formUsers" :key="itemKey(item)" class="selected-row">
                  <el-icon class="pick-icon pick-icon--form"><Document /></el-icon>
                  <span class="selected-row__name" :title="item.name">{{ item.name }}</span>
                  <el-button link size="small" :icon="Close" @click="removeDraftItem(item)" />
                </div>
              </div>
            </template>
            <el-empty v-else description="请从左侧选择参与对象" :image-size="52" />
          </div>
        </div>
      </div>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="handleConfirm">确定选择（{{ draftList.length }}）</el-button>
      </template>
    </CudxDialog>
  </div>
</template>

<style scoped>
.biz-participant-selector {
  width: 100%;
}

.selector-box {
  border: 1px solid #dcdfe6;
  border-radius: 6px;
  background: #ffffff;
  padding: 8px 10px;
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.selector-box:hover {
  border-color: #3b82f6;
}

.biz-participant-selector.is-disabled .selector-box {
  background: #f5f7fa;
  cursor: not-allowed;
}

.selector-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 6px;
}

.tag-inner {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.selector-placeholder {
  font-size: 12px;
  color: #94a3b8;
  padding: 2px 0 6px;
}

.selector-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-top: 1px dashed #e2e8f0;
  padding-top: 6px;
}

.selector-count {
  font-size: 11.5px;
  color: #64748b;
}

.selector-dialog-body {
  display: grid;
  grid-template-columns: 1fr 290px;
  gap: 14px;
  height: 430px;
}

.selector-left,
.selector-right {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
  background: #ffffff;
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
  background: #f8fafc;
}

.selector-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.selector-tabs :deep(.el-tab-pane) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.tab-search {
  padding: 10px 12px;
  border-bottom: 1px solid #f1f5f9;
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
  background: #f8fafc;
}

.pick-row.is-checked {
  background: #eff6ff;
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

.pick-icon--starter {
  color: #e11d48;
}

.pick-icon--form {
  color: #6366f1;
}

.starter-rule-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.starter-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  background: #ffffff;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.starter-card:hover {
  border-color: #93c5fd;
  background: #f8fafc;
}

.starter-card.is-checked {
  border-color: #3b82f6;
  background: #eff6ff;
}

.starter-card__top {
  display: flex;
  align-items: center;
  gap: 8px;
}

.starter-card__title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.starter-card__desc {
  margin-top: 4px;
  font-size: 11.5px;
  color: #64748b;
  line-height: 1.45;
}

.starter-card__opts {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed #e2e8f0;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.starter-opt-label {
  font-size: 12px;
  color: #475569;
}

.selected-row--starter {
  flex-direction: column;
  align-items: stretch;
  gap: 2px;
}

.selected-row__main {
  display: flex;
  align-items: center;
  gap: 6px;
}

.selected-row__subopt {
  padding-left: 20px;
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
  color: #1e293b;
  font-weight: 500;
}

.pick-row__sub {
  font-size: 11.5px;
  color: #94a3b8;
  font-family: ui-monospace, SFMono-Regular, monospace;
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
  color: #1e293b;
}

.org-tree-row__leader {
  margin-left: auto;
  font-size: 11.5px;
  color: #64748b;
}

.selector-right__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  background: #f8fafc;
  border-bottom: 1px solid #e2e8f0;
  font-size: 13px;
  font-weight: 600;
  color: #334155;
}

.selector-right__body {
  flex: 1;
  overflow-y: auto;
  padding: 10px 12px;
}

.selected-group {
  margin-bottom: 12px;
}

.selected-group__title {
  font-size: 11.5px;
  font-weight: 600;
  color: #64748b;
  margin-bottom: 6px;
}

.selected-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border-radius: 6px;
  background: #f8fafc;
  margin-bottom: 5px;
}

.selected-row__name {
  flex: 1;
  min-width: 0;
  font-size: 12.5px;
  color: #1e293b;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
</style>
