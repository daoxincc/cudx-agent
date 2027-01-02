<script setup lang="ts">
import { Document, Search, User, UserFilled } from '@element-plus/icons-vue'

export interface SimplePickRow {
  id: string
  name: string
  sub?: string
}

defineProps<{
  items: SimplePickRow[]
  selectedIds: Set<string>
  loading?: boolean
  searchPlaceholder: string
  emptyDescription: string
  iconKind: 'user' | 'role' | 'form'
}>()

const keyword = defineModel<string>('keyword', { default: '' })

const emit = defineEmits<{
  toggle: [id: string]
}>()
</script>

<template>
  <div class="tab-search">
    <el-input
      v-model="keyword"
      :prefix-icon="Search"
      :placeholder="searchPlaceholder"
      clearable
      size="small"
    />
  </div>
  <div v-loading="Boolean(loading)" class="tab-scroll-list">
    <div
      v-for="item in items"
      :key="item.id"
      class="pick-row"
      :class="{ 'is-checked': selectedIds.has(item.id) }"
      @click="emit('toggle', item.id)"
    >
      <el-checkbox
        :model-value="selectedIds.has(item.id)"
        @click.stop
        @change="emit('toggle', item.id)"
      />
      <el-icon class="pick-icon" :class="`pick-icon--${iconKind}`">
        <User v-if="iconKind === 'user'" />
        <UserFilled v-else-if="iconKind === 'role'" />
        <Document v-else />
      </el-icon>
      <div class="pick-row__text">
        <span class="pick-row__name">{{ item.name }}</span>
        <span v-if="item.sub" class="pick-row__sub">{{ item.sub }}</span>
      </div>
    </div>
    <el-empty
      v-if="!loading && items.length === 0"
      :description="emptyDescription"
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
</style>
