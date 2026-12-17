<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus, Refresh } from '@element-plus/icons-vue'
import { memoryApi, type LongTermMemoryItem } from '../../../api/memory'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import CudxDialog from '../../../components/CudxDialog.vue'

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
    showApiError(err, '加载长期记忆失败')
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
    return ElMessage.warning('请输入记忆内容')
  }
  try {
    if (editingId.value) {
      await memoryApi.updateMemory(editingId.value, { ...form })
      ElMessage.success('记忆已更新')
    } else {
      await memoryApi.createMemory({ ...form })
      ElMessage.success('记忆已添加')
    }
    editVisible.value = false
    await loadMemories()
  } catch (err: any) {
    showApiError(err, '保存记忆失败')
  }
}

async function handleDelete(row: LongTermMemoryItem) {
  try {
    await ElMessageBox.confirm('确认遗忘并删除这条长期记忆吗？', '删除确认', { type: 'warning' })
    await memoryApi.deleteMemory(row.id)
    ElMessage.success('记忆已删除')
    await loadMemories()
  } catch (err: any) {
    if (err !== 'cancel') showApiError(err, '删除记忆失败')
  }
}

function categoryLabel(cat: string) {
  if (cat === 'PROFILE') return '个人偏好'
  if (cat === 'EPISODIC') return '关键事件'
  return '业务事实'
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer v-model="visible" title="我的长期记忆（透明可控）" size="560px">
    <div class="memory-toolbar">
      <el-select v-model="categoryFilter" clearable placeholder="全部类别" size="small" style="width: 120px" @change="loadMemories">
        <el-option label="个人偏好" value="PROFILE" />
        <el-option label="业务事实" value="FACT" />
        <el-option label="关键事件" value="EPISODIC" />
      </el-select>
      <el-input
        v-model="keyword"
        size="small"
        clearable
        placeholder="搜索记忆内容"
        style="flex: 1"
        @keyup.enter="loadMemories"
        @clear="loadMemories"
      />
      <el-button size="small" :icon="Refresh" :loading="loading" @click="loadMemories" />
      <el-button size="small" type="primary" :icon="Plus" @click="openCreate">新增记忆</el-button>
    </div>

    <div v-loading="loading" class="memory-list">
      <div v-for="m in memories" :key="m.id" class="memory-card">
        <div class="memory-card-head">
          <el-tag size="small" :type="m.category === 'PROFILE' ? 'success' : 'primary'">
            {{ categoryLabel(m.category) }}
          </el-tag>
          <span class="memory-meta">召回 {{ m.accessCount || 0 }} 次 · {{ formatDateTime(m.updatedAt) }}</span>
          <div class="memory-ops">
            <el-button size="small" type="primary" link :icon="Edit" @click="openEdit(m)">编辑</el-button>
            <el-button size="small" type="danger" link :icon="Delete" @click="handleDelete(m)">遗忘</el-button>
          </div>
        </div>
        <div class="memory-content">{{ m.content }}</div>
      </div>
      <el-empty v-if="!loading && memories.length === 0" description="暂无长期记忆，可在对话中告知偏好或点击上方手动添加" />
    </div>

    <CudxDialog v-model="editVisible" :title="editingId ? '编辑长期记忆' : '新增长期记忆'" width="460px">
      <el-form :model="form" label-width="82px">
        <el-form-item label="类别">
          <el-select v-model="form.category" style="width: 100%">
            <el-option label="个人偏好 (PROFILE)" value="PROFILE" />
            <el-option label="业务事实 (FACT)" value="FACT" />
            <el-option label="关键事件 (EPISODIC)" value="EPISODIC" />
          </el-select>
        </el-form-item>
        <el-form-item label="记忆内容" required>
          <el-input v-model="form.content" type="textarea" :rows="4" placeholder="如：回答技术方案时请优先使用 Java 21 与表格对比" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" @click="handleSave">确定</el-button>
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
