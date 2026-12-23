<script setup lang="ts">
import { ref, shallowRef } from 'vue'
import { Refresh, Setting, Upload } from '@element-plus/icons-vue'
import type { ModelDefinition } from '../../../api/model'
import AuthPermission from '../../../components/AuthPermission.vue'

export interface KbChunkConfigState {
  embeddingModelId: string
  rerankModelId: string
  chunkStrategy: string
  chunkDelimiter: string
  chunkSize: number
  chunkOverlap: number
  enableContextPrefix: boolean
  preserveTableHeader: boolean
  stripPdfHeaderFooter: boolean
  vectorWeight: number
  minScoreThreshold: number
  adjacentWindow: number
  defaultEnableRerank: boolean
}

defineProps<{
  config: KbChunkConfigState
  chunkStrategyOptions: Array<{ label: string; value: string }>
  embeddingModels: ModelDefinition[]
  rerankModels: ModelDefinition[]
  uploading: boolean
}>()

const emit = defineEmits<{
  save: []
  refresh: []
  'upload-file': [file: File]
}>()

const showAdvancedConfig = shallowRef(false)
const fileInputRef = ref<HTMLInputElement | null>(null)

function handleFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (file) {
    emit('upload-file', file)
  }
  input.value = ''
}
</script>

<template>
  <div class="chunk-config-card">
    <div class="chunk-config-bar">
      <span class="chunk-config-title">切块方案：</span>
      <el-select v-model="config.chunkStrategy" size="small" style="width: 185px">
        <el-option
          v-for="opt in chunkStrategyOptions"
          :key="opt.value"
          :label="opt.label"
          :value="opt.value"
        />
      </el-select>
      <el-input-number
        v-model="config.chunkSize"
        size="small"
        :min="150"
        :max="4000"
        :step="100"
        style="width: 108px"
      />
      <span class="chunk-config-unit">字 / 重叠</span>
      <el-input-number
        v-model="config.chunkOverlap"
        size="small"
        :min="0"
        :max="800"
        :step="20"
        style="width: 92px"
      />
      <el-input
        v-if="config.chunkStrategy === 'PARAGRAPH'"
        v-model="config.chunkDelimiter"
        size="small"
        placeholder="分隔符(默认空行)"
        style="width: 126px"
      />
      <el-select
        v-model="config.embeddingModelId"
        size="small"
        clearable
        placeholder="默认向量模型"
        style="width: 145px"
      >
        <el-option v-for="m in embeddingModels" :key="m.id" :label="m.display_name" :value="m.id" />
      </el-select>
      <el-select
        v-model="config.rerankModelId"
        size="small"
        clearable
        placeholder="默认精排模型"
        style="width: 145px"
      >
        <el-option v-for="m in rerankModels" :key="m.id" :label="m.display_name" :value="m.id" />
      </el-select>
      <el-button size="small" :icon="Setting" @click="showAdvancedConfig = !showAdvancedConfig">
        {{ showAdvancedConfig ? '收起策略' : '高级策略' }}
      </el-button>
      <AuthPermission perm="kb:manage">
        <el-button size="small" @click="emit('save')">保存默认</el-button>
      </AuthPermission>
      <div class="chunk-config-actions">
        <el-button size="small" :icon="Refresh" @click="emit('refresh')">刷新</el-button>
        <AuthPermission :perm="['kb:manage', 'kb:create']">
          <input
            ref="fileInputRef"
            type="file"
            accept=".pdf,.docx,.xlsx,.pptx,.md,.txt,.html,.json,.csv,.yaml,.yml,.java,.py,.ts"
            style="display: none"
            @change="handleFileChange"
          />
          <el-button
            size="small"
            type="primary"
            :icon="Upload"
            :loading="uploading"
            @click="fileInputRef?.click()"
          >
            上传文档并索引
          </el-button>
        </AuthPermission>
      </div>
    </div>

    <div v-if="showAdvancedConfig" class="advanced-config-panel">
      <div class="advanced-row">
        <span class="advanced-label">解析与切片增强：</span>
        <el-checkbox v-model="config.enableContextPrefix" size="small">上下文锚点增强</el-checkbox>
        <el-checkbox v-model="config.preserveTableHeader" size="small">表格表头复写保护</el-checkbox>
        <el-checkbox v-model="config.stripPdfHeaderFooter" size="small">PDF 页眉页脚去噪</el-checkbox>
      </div>
      <div class="advanced-row">
        <span class="advanced-label">默认检索策略：</span>
        <span class="chunk-config-unit">
          语义 {{ Math.round(config.vectorWeight * 100) }}% / 词法
          {{ Math.round((1 - config.vectorWeight) * 100) }}%
        </span>
        <el-slider v-model="config.vectorWeight" :min="0" :max="1" :step="0.05" style="width: 130px" />
        <span class="chunk-config-unit">最低分阈值</span>
        <el-input-number
          v-model="config.minScoreThreshold"
          size="small"
          :min="0"
          :max="1"
          :step="0.05"
          :precision="2"
          style="width: 96px"
        />
        <span class="chunk-config-unit">邻接窗口</span>
        <el-select v-model="config.adjacentWindow" size="small" style="width: 105px">
          <el-option :value="0" label="关闭" />
          <el-option :value="1" label="前后各 1 块" />
          <el-option :value="2" label="前后各 2 块" />
        </el-select>
        <el-switch v-model="config.defaultEnableRerank" size="small" active-text="默认精排" />
      </div>
    </div>
  </div>
</template>

<style scoped>
.chunk-config-card {
  margin-bottom: 12px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
}

.chunk-config-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 12px;
}

.chunk-config-actions {
  margin-left: auto;
  display: flex;
  gap: 6px;
  align-items: center;
}

.advanced-config-panel {
  padding: 10px 12px;
  border-top: 1px dashed #cbd5e1;
  display: flex;
  flex-direction: column;
  gap: 8px;
  background: #f1f5f9;
  border-radius: 0 0 8px 8px;
}

.advanced-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.advanced-label {
  font-size: 12.5px;
  font-weight: 600;
  color: #334155;
}

.chunk-config-title {
  font-size: 13px;
  font-weight: 600;
  color: #334155;
}

.chunk-config-unit {
  font-size: 12px;
  color: #64748b;
}
</style>
