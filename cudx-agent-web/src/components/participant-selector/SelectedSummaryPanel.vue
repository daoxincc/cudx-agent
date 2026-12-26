<script setup lang="ts">
import { computed } from 'vue'
import { Avatar, Close, Delete, Document, OfficeBuilding, User, UserFilled } from '@element-plus/icons-vue'
import { i18n } from '@/locales'
import {
  formatParticipantLabel,
  participantItemKey,
  type OrgResolveMode,
  type ParticipantItem
} from './types'

const props = defineProps<{
  draftList: ParticipantItem[]
  enableOrgLeaderMode: boolean
}>()

const emit = defineEmits<{
  clear: []
  remove: [item: ParticipantItem]
  'update-org-mode': [item: ParticipantItem, mode: OrgResolveMode]
  'toggle-starter-escalate': [item: ParticipantItem, val: boolean]
}>()

const t = i18n.global.t

const grouped = computed(() => ({
  users: props.draftList.filter((i) => i.type === 'USER'),
  roles: props.draftList.filter((i) => i.type === 'ROLE'),
  orgs: props.draftList.filter((i) => i.type === 'ORG'),
  starters: props.draftList.filter((i) => i.type === 'STARTER'),
  formUsers: props.draftList.filter((i) => i.type === 'FORM_USER')
}))
</script>

<template>
  <div class="selector-right">
    <div class="selector-right__header">
      <!-- 已选对象（{count}） -->
      <span>{{ t('components.participantSelector.selectedHeader', { count: draftList.length }) }}</span>
      <el-button
        v-if="draftList.length > 0"
        link
        type="danger"
        size="small"
        :icon="Delete"
        @click="emit('clear')"
      >
        <!-- 清空 -->
        {{ t('components.participantSelector.clearAll') }}
      </el-button>
    </div>

    <div class="selector-right__body">
      <template v-if="draftList.length > 0">
        <div v-if="grouped.users.length > 0" class="selected-group">
          <div class="selected-group__title">
            <!-- 人员（{count}） -->
            {{ t('components.participantSelector.groupUsers', { count: grouped.users.length }) }}
          </div>
          <div v-for="item in grouped.users" :key="participantItemKey(item)" class="selected-row">
            <el-icon class="pick-icon pick-icon--user"><User /></el-icon>
            <span class="selected-row__name">{{ item.name }}</span>
            <el-button link size="small" :icon="Close" @click="emit('remove', item)" />
          </div>
        </div>

        <div v-if="grouped.roles.length > 0" class="selected-group">
          <div class="selected-group__title">
            <!-- 角色（{count}） -->
            {{ t('components.participantSelector.groupRoles', { count: grouped.roles.length }) }}
          </div>
          <div v-for="item in grouped.roles" :key="participantItemKey(item)" class="selected-row">
            <el-icon class="pick-icon pick-icon--role"><UserFilled /></el-icon>
            <span class="selected-row__name">{{ item.name }}</span>
            <el-button link size="small" :icon="Close" @click="emit('remove', item)" />
          </div>
        </div>

        <div v-if="grouped.orgs.length > 0" class="selected-group">
          <div class="selected-group__title">
            <!-- 组织机构（{count}） -->
            {{ t('components.participantSelector.groupOrgs', { count: grouped.orgs.length }) }}
          </div>
          <div v-for="item in grouped.orgs" :key="participantItemKey(item)" class="selected-row">
            <el-icon class="pick-icon pick-icon--org"><OfficeBuilding /></el-icon>
            <span class="selected-row__name" :title="item.name">{{ item.name }}</span>
            <el-select
              v-if="enableOrgLeaderMode"
              :model-value="item.extra?.orgMode || 'MEMBERS'"
              size="small"
              style="width: 82px; flex-shrink: 0"
              @update:model-value="(val: OrgResolveMode) => emit('update-org-mode', item, val)"
            >
              <!-- 全员 -->
              <el-option :label="t('components.participantSelector.orgOptionMembers')" value="MEMBERS" />
              <!-- 负责人 -->
              <el-option :label="t('components.participantSelector.orgOptionLeader')" value="LEADER" />
            </el-select>
            <el-button link size="small" :icon="Close" @click="emit('remove', item)" />
          </div>
        </div>

        <div v-if="grouped.starters.length > 0" class="selected-group">
          <div class="selected-group__title">
            <!-- 发起人相关（{count}） -->
            {{ t('components.participantSelector.groupStarters', { count: grouped.starters.length }) }}
          </div>
          <div
            v-for="item in grouped.starters"
            :key="participantItemKey(item)"
            class="selected-row selected-row--starter"
          >
            <div class="selected-row__main">
              <el-icon class="pick-icon pick-icon--starter"><Avatar /></el-icon>
              <span class="selected-row__name" :title="formatParticipantLabel(item)">
                {{ formatParticipantLabel(item) }}
              </span>
              <el-button link size="small" :icon="Close" @click="emit('remove', item)" />
            </div>
            <div
              v-if="item.id === 'DEPT_LEADER' || item.id === 'UPPER_LEADER'"
              class="selected-row__subopt"
            >
              <el-checkbox
                :model-value="Boolean(item.extra?.escalateIfStarter)"
                size="small"
                @change="(val: string | number | boolean) => emit('toggle-starter-escalate', item, Boolean(val))"
              >
                <!-- 本人负责时向上顺延 -->
                {{ t('components.participantSelector.escalateShort') }}
              </el-checkbox>
            </div>
          </div>
        </div>

        <div v-if="grouped.formUsers.length > 0" class="selected-group">
          <div class="selected-group__title">
            <!-- 表单人员（{count}） -->
            {{ t('components.participantSelector.groupFormUsers', { count: grouped.formUsers.length }) }}
          </div>
          <div v-for="item in grouped.formUsers" :key="participantItemKey(item)" class="selected-row">
            <el-icon class="pick-icon pick-icon--form"><Document /></el-icon>
            <span class="selected-row__name" :title="item.name">{{ item.name }}</span>
            <el-button link size="small" :icon="Close" @click="emit('remove', item)" />
          </div>
        </div>
      </template>
      <!-- 请从左侧选择参与对象 -->
      <el-empty v-else :description="t('components.participantSelector.emptySelected')" :image-size="52" />
    </div>
  </div>
</template>

<style scoped>
.selector-right {
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
  background: var(--cudx-bg-surface);
}

.selector-right__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  background: var(--cudx-bg-subtle);
  border-bottom: 1px solid var(--cudx-border-color);
  font-size: 13px;
  font-weight: 600;
  color: var(--cudx-text-regular);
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
  color: var(--cudx-text-muted);
  margin-bottom: 6px;
}

.selected-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border-radius: 6px;
  background: var(--cudx-bg-subtle);
  margin-bottom: 5px;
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

.selected-row__name {
  flex: 1;
  min-width: 0;
  font-size: 12.5px;
  color: var(--cudx-text-heading);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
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
</style>
