<script setup lang="ts">
import { computed, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { Delete, Document, Search } from '@element-plus/icons-vue'
import type { KnowledgeBase } from '@/api/kb'
import { useDict } from '@/composables/useDict'
import AuthPermission from '@/components/AuthPermission.vue'

const props = defineProps<{
  knowledgeBases: KnowledgeBase[]
  loading?: boolean
  activeKbId: string | null
}>()

const { t } = useI18n()
const { getLabel } = useDict('kb_chunk_strategy')

const emit = defineEmits<{
  select: [id: string]
  delete: [id: string]
}>()

const keyword = shallowRef('')

const filteredKbs = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return props.knowledgeBases
  return props.knowledgeBases.filter(
    (kb) =>
      kb.name.toLowerCase().includes(kw) ||
      (kb.description && kb.description.toLowerCase().includes(kw))
  )
})
</script>

<template>
  <aside class="kb-sidebar">
    <div class="kb-sidebar__header">
      <div class="kb-sidebar__title-row">
        <!-- 知识库列表 -->
        <span class="kb-sidebar__title">{{ t('knowledge.base.sidebarTitle') }}</span>
        <el-tag size="small" effect="plain" type="info">{{ knowledgeBases.length }}</el-tag>
      </div>
      <!-- 搜索知识库名称或描述 -->
      <el-input
        v-model="keyword"
        :placeholder="t('knowledge.base.searchKbPlaceholder')"
        :prefix-icon="Search"
        clearable
        size="small"
      />
    </div>

    <div v-loading="loading" class="kb-sidebar__list">
      <div
        v-for="kb in filteredKbs"
        :key="kb.id"
        class="kb-card"
        :class="{ 'is-active': kb.id === activeKbId }"
        @click="emit('select', kb.id)"
      >
        <div class="kb-card__top">
          <strong class="kb-card__name" :title="kb.name">{{ kb.name }}</strong>
          <el-tag size="small" effect="plain" :type="kb.id === activeKbId ? 'primary' : 'info'">
            <!-- {count} 文档 -->
            {{ t('knowledge.base.docCountLabel', { count: kb.doc_count }) }}
          </el-tag>
        </div>

        <p v-if="kb.description" class="kb-card__desc" :title="kb.description">
          {{ kb.description }}
        </p>

        <div class="kb-card__meta">
          <span class="kb-card__stat">
            <el-icon><Document /></el-icon>
            <!-- {count} 切片 -->
            {{ t('knowledge.base.chunkCountLabel', { count: kb.total_chunks }) }}
          </span>
          <span class="kb-card__dot">·</span>
          <span>
            <!-- 语义分块 -->
            {{ getLabel('kb_chunk_strategy', kb.chunk_strategy || 'RECURSIVE', t('knowledge.base.defaultChunkStrategyLabel')) }}
          </span>
          <template v-if="kb.embedding_dim">
            <span class="kb-card__dot">·</span>
            <span>{{ kb.embedding_dim }}d</span>
          </template>
        </div>

        <div class="kb-card__actions" @click.stop>
          <AuthPermission :perm="['kb:delete', 'kb:manage']">
            <el-button
              size="small"
              type="danger"
              link
              :icon="Delete"
              @click="emit('delete', kb.id)"
            >
              <!-- 删除 -->
              {{ t('common.delete') }}
            </el-button>
          </AuthPermission>
        </div>
      </div>

      <!-- 未找到匹配的知识库 / 暂无知识库，请点击右上角新建 -->
      <el-empty
        v-if="!loading && filteredKbs.length === 0"
        :description="keyword.trim() ? t('knowledge.base.noMatchedKb') : t('knowledge.base.noKbYet')"
        :image-size="60"
      />
    </div>
  </aside>
</template>

<style scoped>
.kb-sidebar {
  width: 288px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--cudx-border-color);
  border-radius: 10px;
  background: var(--cudx-bg-surface);
  overflow: hidden;
  min-height: 0;
}

.kb-sidebar__header {
  padding: 12px;
  border-bottom: 1px solid var(--cudx-border-lighter);
  display: flex;
  flex-direction: column;
  gap: 8px;
  flex-shrink: 0;
}

.kb-sidebar__title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.kb-sidebar__title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cudx-text-primary);
}

.kb-sidebar__list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.kb-card {
  padding: 10px 12px;
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  cursor: pointer;
  background: var(--cudx-bg-surface);
  transition: border-color 0.15s ease, background-color 0.15s ease, box-shadow 0.15s ease;
}

.kb-card:hover {
  border-color: var(--cudx-accent-border);
  background: var(--cudx-bg-subtle);
}

.kb-card.is-active {
  border-color: #2563eb;
  background: var(--cudx-accent-bg);
  box-shadow: 0 1px 4px rgba(37, 99, 235, 0.08);
}

.kb-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.kb-card__name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--cudx-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.kb-card__desc {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--cudx-text-muted);
  line-height: 1.45;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.kb-card__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 6px;
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.kb-card__stat {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}

.kb-card__dot {
  color: #cbd5e1;
}

.kb-card__actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px dashed var(--cudx-border-color);
}
</style>
