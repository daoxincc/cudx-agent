<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Refresh } from '@element-plus/icons-vue'
import { memoryApi, type LongTermMemoryItem } from '@/api/memory'
import { showApiError } from '@/utils/http'
import { formatDateTime } from '@/utils/date'
import CudxDrawer from '@/components/CudxDrawer.vue'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictTag from '@/components/BizDictTag.vue'

const { t } = useI18n()
const visible = ref(false)
const loading = ref(false)
const categoryFilter = ref('')
const keyword = ref('')
const memories = ref<LongTermMemoryItem[]>([])

const editVisible = ref(false)
const editingId = ref<string | null>(null)
const form = reactive({
  category: 'PROFILE',
  content: '',
  importance: 0.7
})

async function loadMemories() {
  loading.value = true
  try {
    memories.value = await memoryApi.listMyMemories(categoryFilter.value || undefined, keyword.value.trim() || undefined)
  } catch (err: any) {
    showApiError(err, t('agent.chat.memoryLoadFailed'))
  } finally {
    loading.value = false
  }
}

function open() {
  visible.value = true
  loadMemories()
}

function openCreate() {
  editingId.value = null
  form.category = 'PROFILE'
  form.content = ''
  form.importance = 0.8
  editVisible.value = true
}

function openEdit(row: LongTermMemoryItem) {
  editingId.value = row.id
  form.category = row.category || 'FACT'
  form.content = row.content
  form.importance = row.importance || 0.7
  editVisible.value = true
}

async function handleSave() {
  if (!form.content.trim()) {
    return ElMessage.warning(t('agent.chat.memoryContentRequired'))
  }
  try {
    if (editingId.value) {
      await memoryApi.updateMemory(editingId.value, { ...form })
      ElMessage.success(t('agent.chat.memoryUpdatedSuccess'))
    } else {
      await memoryApi.createMemory({ ...form })
      ElMessage.success(t('agent.chat.memoryCreatedSuccess'))
    }
    editVisible.value = false
    await loadMemories()
  } catch (err: any) {
    showApiError(err, t('agent.chat.memorySaveFailed'))
  }
}

async function handleDelete(row: LongTermMemoryItem) {
  try {
    await ElMessageBox.confirm(t('agent.chat.memoryDeleteConfirm'), t('agent.chat.memoryDeleteTitle'), { type: 'warning' })
    await memoryApi.deleteMemory(row.id)
    ElMessage.success(t('agent.chat.memoryDeletedSuccess'))
    await loadMemories()
  } catch (err: any) {
    if (err !== 'cancel') showApiError(err, t('agent.chat.memoryDeleteFailed'))
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" :title="t('agent.chat.memoryDrawerTitle')" size="560px">
    <div class="memory-toolbar">
      <BizDictSelect
        v-model="categoryFilter"
        code="ai_memory_type"
        :placeholder="t('agent.chat.allCategories')"
        size="small"
        style="width: 120px"
        @change="loadMemories"
      />
      <el-input
        v-model="keyword"
        clearable
        :placeholder="t('agent.chat.searchMemoryPlaceholder')"
        style="flex: 1"
        @keyup.enter="loadMemories"
        @clear="loadMemories"
      />
      <el-button :icon="Refresh" :loading="loading" @click="loadMemories" />
      <el-button type="primary" :icon="Plus" @click="openCreate">{{ t('agent.chat.addMemory') }}</el-button>
    </div>

    <div v-loading="loading" class="memory-list">
      <div v-for="m in memories" :key="m.id" class="memory-card">
        <div class="memory-card-head">
          <BizDictTag code="ai_memory_type" :value="m.category" />
          <span class="memory-meta">{{ t('agent.chat.memoryRecallMeta', { count: m.accessCount || 0, time: formatDateTime(m.updatedAt) }) }}</span>
          <div class="memory-ops">
            <el-button size="small" type="primary" link :icon="Edit" @click="openEdit(m)">{{ t('common.edit') }}</el-button>
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(m)">{{ t('agent.chat.forgetMemory') }}</el-button>
          </div>
        </div>
        <div class="memory-content">{{ m.content }}</div>
      </div>
      <el-empty v-if="!loading && memories.length === 0" :description="t('agent.chat.emptyMemory')" />
    </div>

    <CudxDialog v-model="editVisible" :title="editingId ? t('agent.chat.editMemoryTitle') : t('agent.chat.createMemoryTitle')" width="460px">
      <el-form :model="form" label-width="100px">
        <el-form-item :label="t('agent.chat.memoryCategory')">
          <BizDictSelect v-model="form.category" code="ai_memory_type" :clearable="false" />
        </el-form-item>
        <el-form-item :label="t('agent.chat.memoryContent')" required>
          <el-input v-model="form.content" type="textarea" :rows="4" :placeholder="t('agent.chat.memoryContentPlaceholder')" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">{{ t('common.cancel') }}</el-button>
        <el-button type="primary" @click="handleSave">{{ t('common.confirm') }}</el-button>
      </template>
    </CudxDialog>
  </CudxDrawer>
</template>

<style scoped>
.memory-toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}
.memory-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.memory-card {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 10px 12px;
}
.memory-card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}
.memory-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.memory-ops {
  margin-left: auto;
}
.memory-content {
  font-size: 13px;
  line-height: 1.5;
  white-space: pre-wrap;
}
</style>
