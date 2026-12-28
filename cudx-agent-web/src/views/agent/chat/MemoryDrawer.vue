<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Refresh, Search } from '@element-plus/icons-vue'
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
  } catch (err: unknown) {
    // 加载长期记忆失败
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
    // 请输入记忆内容
    return ElMessage.warning(t('agent.chat.memoryContentRequired'))
  }
  try {
    if (editingId.value) {
      await memoryApi.updateMemory(editingId.value, { ...form })
      // 记忆已更新
      ElMessage.success(t('agent.chat.memoryUpdatedSuccess'))
    } else {
      await memoryApi.createMemory({ ...form })
      // 记忆已添加
      ElMessage.success(t('agent.chat.memoryCreatedSuccess'))
    }
    editVisible.value = false
    await loadMemories()
  } catch (err: unknown) {
    // 保存记忆失败
    showApiError(err, t('agent.chat.memorySaveFailed'))
  }
}

async function handleDelete(row: LongTermMemoryItem) {
  try {
    // 确认遗忘并删除这条长期记忆吗？ / 删除确认
    await ElMessageBox.confirm(t('agent.chat.memoryDeleteConfirm'), t('agent.chat.memoryDeleteTitle'), { type: 'warning' })
    await memoryApi.deleteMemory(row.id)
    // 记忆已删除
    ElMessage.success(t('agent.chat.memoryDeletedSuccess'))
    await loadMemories()
  } catch (err: unknown) {
    // 删除记忆失败
    if (err !== 'cancel') showApiError(err, t('agent.chat.memoryDeleteFailed'))
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 我的长期记忆（透明可控） -->
  <CudxDrawer v-model="visible" :title="t('agent.chat.memoryDrawerTitle')" size="560px" append-to-body>
    <div class="memory-toolbar">
      <!-- 全部类别 -->
      <BizDictSelect
        v-model="categoryFilter"
        code="ai_memory_type"
        :placeholder="t('agent.chat.allCategories')"
        class="memory-category-select"
        @change="loadMemories"
      />
      <!-- 搜索记忆内容 -->
      <el-input
        v-model="keyword"
        clearable
        :prefix-icon="Search"
        :placeholder="t('agent.chat.searchMemoryPlaceholder')"
        class="memory-search-input"
        @keyup.enter="loadMemories"
        @clear="loadMemories"
      />
      <el-button :icon="Refresh" :loading="loading" @click="loadMemories" />
      <!-- 新增记忆 -->
      <el-button type="primary" :icon="Plus" @click="openCreate">{{ t('agent.chat.addMemory') }}</el-button>
    </div>

    <div v-loading="loading" class="memory-list">
      <div v-for="m in memories" :key="m.id" class="memory-card">
        <div class="memory-card-head">
          <BizDictTag code="ai_memory_type" :value="m.category" />
          <!-- 召回 {count} 次 · {time} -->
          <span class="memory-meta">{{ t('agent.chat.memoryRecallMeta', { count: m.accessCount || 0, time: formatDateTime(m.updatedAt) }) }}</span>
          <div class="memory-ops">
            <!-- 编辑 -->
            <el-button size="small" type="primary" link :icon="Edit" @click="openEdit(m)">{{ t('common.edit') }}</el-button>
            <!-- 遗忘 -->
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(m)">{{ t('agent.chat.forgetMemory') }}</el-button>
          </div>
        </div>
        <div class="memory-content">{{ m.content }}</div>
      </div>
      <!-- 暂无长期记忆，可在对话中告知偏好或点击上方手动添加 -->
      <el-empty v-if="!loading && memories.length === 0" :description="t('agent.chat.emptyMemory')" />
    </div>

    <!-- 编辑长期记忆 / 新增长期记忆 -->
    <CudxDialog
      v-model="editVisible"
      :title="editingId ? t('agent.chat.editMemoryTitle') : t('agent.chat.createMemoryTitle')"
      width="460px"
      append-to-body
    >
      <el-form :model="form" label-width="100px">
        <!-- 类别 -->
        <el-form-item :label="t('agent.chat.memoryCategory')">
          <BizDictSelect
            v-model="form.category"
            code="ai_memory_type"
            :clearable="false"
            style="width: 100%"
          />
        </el-form-item>
        <!-- 记忆内容 -->
        <el-form-item :label="t('agent.chat.memoryContent')" required>
          <!-- 如：回答技术方案时请优先使用 Java 21 与表格对比 -->
          <el-input v-model="form.content" type="textarea" :rows="4" :placeholder="t('agent.chat.memoryContentPlaceholder')" />
        </el-form-item>
      </el-form>
      <template #footer>
        <!-- 取消 -->
        <el-button @click="editVisible = false">{{ t('common.cancel') }}</el-button>
        <!-- 确认 -->
        <el-button type="primary" @click="handleSave">{{ t('common.confirm') }}</el-button>
      </template>
    </CudxDialog>
  </CudxDrawer>
</template>

<style scoped>
.memory-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.memory-category-select {
  flex: 0 0 132px;
}
.memory-search-input {
  flex: 1;
  min-width: 0;
}
.memory-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.memory-card {
  background: var(--el-bg-color-overlay);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 12px 14px;
  transition: border-color 0.2s ease;
}
.memory-card:hover {
  border-color: var(--el-border-color);
}
.memory-card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.memory-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.memory-ops {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}
.memory-content {
  font-size: 13px;
  line-height: 1.6;
  color: var(--el-text-color-primary);
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
