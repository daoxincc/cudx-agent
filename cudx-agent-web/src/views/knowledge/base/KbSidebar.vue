<script setup lang="ts">
import { Delete } from '@element-plus/icons-vue'
import type { KnowledgeBase } from '../../../api/kb'
import AuthPermission from '../../../components/AuthPermission.vue'

defineProps<{
  knowledgeBases: KnowledgeBase[]
  activeKbId: string | null
}>()

const emit = defineEmits<{
  select: [id: string]
  delete: [id: string]
}>()
</script>

<template>
  <div class="kb-sidebar">
    <div
      v-for="kb in knowledgeBases"
      :key="kb.id"
      class="kb-item"
      :class="{ active: kb.id === activeKbId }"
      @click="emit('select', kb.id)"
    >
      <div>
        <div class="kb-name">{{ kb.name }}</div>
        <div class="kb-meta">
          {{ kb.chunk_strategy || 'RECURSIVE' }} · {{ kb.doc_count }} 文档 · {{ kb.total_chunks }} 切片
          <span v-if="kb.embedding_dim"> · {{ kb.embedding_dim }}d</span>
        </div>
      </div>
      <AuthPermission :perm="['kb:delete', 'kb:manage']">
        <el-button size="small" type="danger" link :icon="Delete" @click.stop="emit('delete', kb.id)">
          删除
        </el-button>
      </AuthPermission>
    </div>
    <div v-if="knowledgeBases.length === 0" class="kb-empty">
      暂无知识库，请先新建或确认检索服务已启动
    </div>
  </div>
</template>

<style scoped>
.kb-sidebar {
  width: 260px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.kb-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid #e5e7eb;
  cursor: pointer;
  background: #ffffff;
}

.kb-item.active {
  border-color: #409eff;
  background: #ecf5ff;
}

.kb-name {
  font-weight: 600;
  font-size: 14px;
  color: #111827;
}

.kb-meta {
  font-size: 12px;
  color: #6b7280;
  margin-top: 2px;
}

.kb-empty {
  font-size: 13px;
  color: #9ca3af;
  padding: 16px 0;
}
</style>
