<script setup lang="ts">
import { Delete } from '@element-plus/icons-vue'
import type { PromptTemplateItem } from '../../../api/prompt'
import { useDict } from '../../../composables/useDict'
import AuthPermission from '../../../components/AuthPermission.vue'

defineProps<{
  templates: PromptTemplateItem[]
  activeTemplateId: string | null
  loading: boolean
}>()

const emit = defineEmits<{
  select: [id: string]
  delete: [tpl: PromptTemplateItem]
}>()

const { getLabel: getDictLabel } = useDict('ai_prompt_category')
</script>

<template>
  <div class="prompt-sidebar">
    <div
      v-for="tpl in templates"
      :key="tpl.id"
      class="prompt-card"
      :class="{ active: tpl.id === activeTemplateId }"
      @click="emit('select', tpl.id)"
    >
      <div class="prompt-card-top">
        <span class="prompt-name">{{ tpl.name }}</span>
        <el-tag v-if="tpl.publishedVersionNo" size="small" type="success">
          v{{ tpl.publishedVersionNo }}
        </el-tag>
      </div>
      <div class="prompt-meta">
        {{ tpl.code }} · {{ getDictLabel('ai_prompt_category', tpl.category, tpl.category) }} ·
        {{ tpl.versionCount }} 版本
      </div>
      <div class="prompt-actions">
        <AuthPermission perm="prompt:manage">
          <el-button size="small" type="danger" link :icon="Delete" @click.stop="emit('delete', tpl)">
            删除
          </el-button>
        </AuthPermission>
      </div>
    </div>
    <el-empty v-if="!loading && templates.length === 0" description="暂无 Prompt 模板" :image-size="60" />
  </div>
</template>

<style scoped>
.prompt-sidebar {
  width: 280px;
  flex-shrink: 0;
  overflow-y: auto;
  border-right: 1px solid var(--el-border-color-lighter);
  padding-right: 12px;
}

.prompt-card {
  padding: 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  margin-bottom: 10px;
  cursor: pointer;
  transition: border-color 0.2s;
}

.prompt-card:hover,
.prompt-card.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.prompt-card-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 4px;
}

.prompt-name {
  font-weight: 600;
  font-size: 14px;
}

.prompt-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.prompt-actions {
  margin-top: 6px;
  text-align: right;
}
</style>
