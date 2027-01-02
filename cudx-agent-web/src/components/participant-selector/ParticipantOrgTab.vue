<script setup lang="ts">
import { ref, watch } from 'vue'
import type { ElTree } from 'element-plus'
import { OfficeBuilding, Search } from '@element-plus/icons-vue'
import type { OrgTreeNode } from '@/api/system'
import { i18n } from '@/locales'
import type { OrgResolveMode } from './types'

defineProps<{
  orgTree: OrgTreeNode[]
  loading: boolean
  enableOrgLeaderMode: boolean
  isOrgSelected: (orgId: string, mode: OrgResolveMode) => boolean
}>()

const keyword = defineModel<string>('keyword', { default: '' })
const orgMode = defineModel<OrgResolveMode>('orgMode', { default: 'MEMBERS' })

const emit = defineEmits<{
  toggle: [org: OrgTreeNode]
}>()

const t = i18n.global.t
const orgTreeRef = ref<InstanceType<typeof ElTree> | null>(null)

function filterOrgNode(value: string, data: OrgTreeNode) {
  if (!value) return true
  const kw = value.toLowerCase()
  return data.orgName.toLowerCase().includes(kw) || (data.orgCode || '').toLowerCase().includes(kw)
}

watch(keyword, (val) => {
  orgTreeRef.value?.filter(val)
})
</script>

<template>
  <div class="tab-search tab-search--org">
    <!-- 搜索组织名称或编码 -->
    <el-input
      v-model="keyword"
      :prefix-icon="Search"
      :placeholder="t('components.participantSelector.searchOrgPlaceholder')"
      clearable
      size="small"
    />
    <el-radio-group v-if="enableOrgLeaderMode" v-model="orgMode" size="small">
      <!-- 按全员 -->
      <el-radio-button value="MEMBERS">{{ t('components.participantSelector.orgModeByMembers') }}</el-radio-button>
      <!-- 按负责人 -->
      <el-radio-button value="LEADER">{{ t('components.participantSelector.orgModeByLeader') }}</el-radio-button>
    </el-radio-group>
  </div>
  <div v-loading="loading" class="tab-scroll-list">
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
        <div class="org-tree-row" @click.stop="emit('toggle', data)">
          <el-checkbox
            :model-value="isOrgSelected(data.id, orgMode)"
            @click.stop
            @change="emit('toggle', data)"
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
      v-if="!loading && orgTree.length === 0"
      :description="t('components.participantSelector.emptyOrg')"
      :image-size="48"
    />
  </div>
</template>

<style scoped>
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

.pick-icon {
  flex-shrink: 0;
}

.pick-icon--org {
  color: #059669;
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
