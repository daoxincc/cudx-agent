<script setup lang="ts">
import { ref, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import { ChatDotRound, CopyDocument, Document, FolderOpened } from '@element-plus/icons-vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import { skillsApi, type SkillDetail } from '@/api/skills'
import { showApiError } from '@/utils/http'

const emit = defineEmits<{
  'use-in-chat': [name: string]
}>()

const visible = shallowRef(false)
const loading = shallowRef(false)
const currentName = shallowRef('')
const detail = ref<SkillDetail | null>(null)

async function open(name: string) {
  currentName.value = name
  visible.value = true
  loading.value = true
  detail.value = null
  try {
    detail.value = await skillsApi.getSkillDetail(name)
  } catch (err: unknown) {
    showApiError(err, '读取技能详情失败')
  } finally {
    loading.value = false
  }
}

async function copyText(text: string, label: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.warning('当前浏览器不支持自动复制，请手动选择复制')
  }
}

function handleUseInChat() {
  const target = detail.value?.name || currentName.value
  if (!target) return
  visible.value = false
  emit('use-in-chat', target)
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="currentName ? `技能规范 · ${currentName}` : '技能规范'"
    size="54%"
  >
    <div v-if="loading" class="detail-skeleton">
      <el-skeleton :rows="10" animated />
    </div>

    <div v-else-if="detail" class="skill-detail">
      <div class="detail-meta-card">
        <div class="detail-meta-row">
          <span class="detail-meta-label">技能标识</span>
          <div class="detail-meta-value">
            <code class="skill-code">{{ detail.name }}</code>
            <el-button
              size="small"
              type="primary"
              link
              :icon="CopyDocument"
              @click="copyText(detail.name, '技能标识')"
            >
              复制
            </el-button>
          </div>
        </div>

        <div v-if="detail.resourceFiles.length > 0" class="detail-meta-row detail-meta-row--files">
          <span class="detail-meta-label">
            <el-icon><FolderOpened /></el-icon>
            附带资源（{{ detail.resourceFiles.length }}）
          </span>
          <div class="resource-tags">
            <el-tag
              v-for="file in detail.resourceFiles"
              :key="file"
              size="small"
              effect="plain"
              type="info"
            >
              {{ file }}
            </el-tag>
          </div>
        </div>
      </div>

      <div class="detail-doc-section">
        <div class="detail-doc-header">
          <span class="detail-doc-title">
            <el-icon><Document /></el-icon>
            技能说明文档
          </span>
          <el-button
            size="small"
            type="primary"
            link
            :icon="CopyDocument"
            @click="copyText(detail.skillMdContent || '', '技能规范全文')"
          >
            复制全文
          </el-button>
        </div>
        <pre class="skill-md-preview">{{ detail.skillMdContent || '暂无规范文档内容' }}</pre>
      </div>
    </div>

    <el-empty v-else description="未能加载技能规范内容" :image-size="68" />

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button
        v-if="detail"
        type="primary"
        :icon="ChatDotRound"
        @click="handleUseInChat"
      >
        在对话中使用
      </el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.detail-skeleton {
  padding: 8px 4px;
}

.skill-detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.detail-meta-card {
  padding: 12px 14px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.detail-meta-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.detail-meta-row--files {
  align-items: flex-start;
  flex-direction: column;
  gap: 6px;
}

.detail-meta-label {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12.5px;
  font-weight: 600;
  color: #475569;
}

.detail-meta-value {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.skill-code {
  padding: 2px 8px;
  border-radius: 4px;
  background: #eff6ff;
  color: #1d4ed8;
  font-size: 13px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.resource-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.detail-doc-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.detail-doc-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.detail-doc-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13.5px;
  font-weight: 600;
  color: #0f172a;
}

.skill-md-preview {
  margin: 0;
  padding: 14px 16px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 13px;
  line-height: 1.7;
  color: #1e293b;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
</style>
