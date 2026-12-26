<script setup lang="ts">
import { ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ChatDotRound, FolderOpened } from '@element-plus/icons-vue'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxCopyText from '@/components/CudxCopyText.vue'
import CudxDrawer from '@/components/CudxDrawer.vue'
import { skillsApi, type SkillDetail } from '@/api/skills'
import { showApiError } from '@/utils/http'

const emit = defineEmits<{
  'use-in-chat': [name: string]
}>()

const { t } = useI18n()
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
    // 读取技能详情失败
    showApiError(err, t('agent.skills.loadDetailFailed'))
  } finally {
    loading.value = false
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
  <!-- 技能规范 · {name} / 技能规范 -->
  <CudxDrawer
    v-model="visible"
    :title="currentName ? t('agent.skills.drawerTitleWithName', { name: currentName }) : t('agent.skills.drawerTitle')"
    size="54%"
  >
    <div v-if="loading" class="detail-skeleton">
      <el-skeleton :rows="10" animated />
    </div>

    <div v-else-if="detail" class="skill-detail">
      <div class="detail-meta-card">
        <div class="detail-meta-row">
          <!-- 技能标识 -->
          <span class="detail-meta-label">{{ t('agent.skills.skillIdentifier') }}</span>
          <!-- 技能标识 -->
          <CudxCopyText :text="detail.name" :label="t('agent.skills.skillIdentifier')" code-badge show-button-text />
        </div>

        <div v-if="detail.resourceFiles.length > 0" class="detail-meta-row detail-meta-row--files">
          <span class="detail-meta-label">
            <el-icon><FolderOpened /></el-icon>
            <!-- 附带资源（{count}） -->
            {{ t('agent.skills.attachedResources', { count: detail.resourceFiles.length }) }}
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

      <!-- 技能说明文档 / 技能规范全文 / 暂无规范文档内容 -->
      <CudxCodeBlock
        :title="t('agent.skills.docTitle')"
        :copy-label="t('agent.skills.docCopyLabel')"
        :content="detail.skillMdContent"
        :empty-text="t('agent.skills.docEmptyText')"
        max-height="calc(100vh - 300px)"
      />
    </div>

    <!-- 未能加载技能规范内容 -->
    <el-empty v-else :description="t('agent.skills.emptyDetail')" :image-size="68" />

    <template #footer>
      <!-- 关闭 -->
      <el-button @click="visible = false">{{ t('common.close') }}</el-button>
      <el-button
        v-if="detail"
        type="primary"
        :icon="ChatDotRound"
        @click="handleUseInChat"
      >
        <!-- 在对话中使用 -->
        {{ t('agent.skills.useInChat') }}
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
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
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
  color: var(--cudx-text-secondary);
}

.detail-meta-value {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.skill-code {
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--cudx-accent-bg);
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
  color: var(--cudx-text-primary);
}

.skill-md-preview {
  margin: 0;
  padding: 14px 16px;
  border-radius: 8px;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 13px;
  line-height: 1.7;
  color: var(--cudx-text-heading);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
</style>
