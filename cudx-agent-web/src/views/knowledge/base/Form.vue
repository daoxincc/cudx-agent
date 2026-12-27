<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { kbApi } from '@/api/kb'
import type { ModelDefinition } from '@/api/model'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

const props = defineProps<{
  embeddingModels: ModelDefinition[]
  rerankModels: ModelDefinition[]
  chatModels: ModelDefinition[]
}>()

const emit = defineEmits<{
  (e: 'created', id: string): void
}>()

const { t } = useI18n()

const visible = ref(false)
const submitting = ref(false)

const form = reactive({
  name: '',
  description: '',
  embeddingModelId: '',
  rerankModelId: '',
  parseMode: 'STANDARD',
  visionModelId: '',
  chunkStrategy: 'RECURSIVE',
  chunkDelimiter: '',
  chunkSize: 800,
  chunkOverlap: 120,
  enableContextPrefix: true,
  preserveTableHeader: true,
  stripPdfHeaderFooter: true,
  vectorWeight: 0.65,
  minScoreThreshold: 0,
  adjacentWindow: 0,
  enableRerank: false
})

function openCreate() {
  form.name = ''
  form.description = ''
  form.embeddingModelId = ''
  form.rerankModelId = ''
  form.parseMode = 'STANDARD'
  form.visionModelId = ''
  form.chunkStrategy = 'RECURSIVE'
  form.chunkDelimiter = ''
  form.chunkSize = 800
  form.chunkOverlap = 120
  form.enableContextPrefix = true
  form.preserveTableHeader = true
  form.stripPdfHeaderFooter = true
  form.vectorWeight = 0.65
  form.minScoreThreshold = 0
  form.adjacentWindow = 0
  form.enableRerank = false
  visible.value = true
}

async function handleSubmit() {
  if (!form.name.trim()) {
    // 请输入知识库名称
    return ElMessage.warning(t('knowledge.base.kbNameRequired'))
  }
  submitting.value = true
  try {
    const vectorWeight = Number(form.vectorWeight.toFixed(2))
    const keywordWeight = Number((1 - vectorWeight).toFixed(2))
    const created = await kbApi.createKb({
      name: form.name.trim(),
      description: form.description.trim(),
      embeddingModelId: form.embeddingModelId || null,
      rerankModelId: form.rerankModelId || null,
      chunkStrategy: form.chunkStrategy,
      chunkDelimiter: form.chunkDelimiter,
      chunkSize: form.chunkSize,
      chunkOverlap: form.chunkOverlap,
      ingestionConfig: {
        parseMode: form.parseMode,
        enableContextPrefix: form.enableContextPrefix,
        preserveTableHeader: form.preserveTableHeader,
        stripPdfHeaderFooter: form.stripPdfHeaderFooter,
        visionModelId: form.parseMode !== 'STANDARD' ? form.visionModelId || null : null
      },
      retrievalConfig: {
        vectorWeight,
        keywordWeight,
        minScoreThreshold: form.minScoreThreshold,
        adjacentWindow: form.adjacentWindow,
        enableRerank: form.enableRerank
      }
    })
    visible.value = false
    // 知识库已创建
    ElMessage.success(t('knowledge.base.kbCreated'))
    emit('created', created.id)
  } catch (err: any) {
    // 创建失败
    showApiError(err, t('knowledge.base.createFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate })
</script>

<template>
  <!-- 新建知识库 -->
  <CudxDialog v-model="visible" :title="t('knowledge.base.createKbTitle')" width="580px">
    <el-form :model="form" label-width="130px">
      <!-- 知识库名称 -->
      <el-form-item :label="t('knowledge.base.kbNameLabel')" required>
        <!-- 如 产品文档 / 技术规范 -->
        <el-input v-model="form.name" :placeholder="t('knowledge.base.kbNamePlaceholder')" />
      </el-form-item>
      <!-- 描述 -->
      <el-form-item :label="t('knowledge.base.kbDescLabel')">
        <!-- 可选，简要说明知识库用途 -->
        <el-input v-model="form.description" :placeholder="t('knowledge.base.kbDescPlaceholder')" />
      </el-form-item>
      <!-- 向量模型 -->
      <el-form-item :label="t('knowledge.base.embeddingModelLabel')">
        <!-- 默认使用租户默认向量模型 -->
        <el-select
          v-model="form.embeddingModelId"
          clearable
          :placeholder="t('knowledge.base.embeddingModelPlaceholder')"
          style="width: 100%"
        >
          <el-option v-for="m in props.embeddingModels" :key="m.id" :label="m.display_name" :value="m.id" />
        </el-select>
      </el-form-item>
      <!-- 精排模型 -->
      <el-form-item :label="t('knowledge.base.rerankModelLabel')">
        <!-- 可选，检索精排模型 -->
        <el-select
          v-model="form.rerankModelId"
          clearable
          :placeholder="t('knowledge.base.rerankModelPlaceholder')"
          style="width: 100%"
        >
          <el-option v-for="m in props.rerankModels" :key="m.id" :label="m.display_name" :value="m.id" />
        </el-select>
      </el-form-item>
      <!-- 切块方案 -->
      <el-form-item :label="t('knowledge.base.chunkStrategyLabel')">
        <BizDictSelect v-model="form.chunkStrategy" code="kb_chunk_strategy" :clearable="false" />
      </el-form-item>
      <!-- 块大小 / 重叠 -->
      <el-form-item :label="t('knowledge.base.chunkSizeOverlapLabel')">
        <div style="display: flex; gap: 10px; align-items: center">
          <el-input-number v-model="form.chunkSize" :min="150" :max="4000" :step="100" style="width: 145px" />
          <!-- 字 / 重叠 -->
          <span style="font-size: 12px; color: #64748b">{{ t('knowledge.base.chunkSizeOverlapUnit') }}</span>
          <el-input-number v-model="form.chunkOverlap" :min="0" :max="800" :step="20" style="width: 130px" />
        </div>
      </el-form-item>
      <!-- 自定义分隔符 -->
      <el-form-item v-if="form.chunkStrategy === 'PARAGRAPH'" :label="t('knowledge.base.customDelimiterLabel')">
        <!-- 默认空行，如 — -->
        <el-input v-model="form.chunkDelimiter" :placeholder="t('knowledge.base.customDelimiterPlaceholder')" />
      </el-form-item>
      <!-- 解析与召回增强 -->
      <el-divider content-position="left">{{ t('knowledge.base.parseAndRecallDivider') }}</el-divider>
      <!-- 文档解析模式 -->
      <el-form-item :label="t('knowledge.base.parseModeLabel')">
        <BizDictSelect v-model="form.parseMode" code="kb_parse_mode" :clearable="false" style="width: 100%" />
      </el-form-item>
      <!-- 视觉解析模型 -->
      <el-form-item v-if="form.parseMode !== 'STANDARD'" :label="t('knowledge.base.visionModelLabel')">
        <!-- 默认使用租户默认多模态对话模型 -->
        <el-select
          v-model="form.visionModelId"
          clearable
          :placeholder="t('knowledge.base.visionModelPlaceholder')"
          style="width: 100%"
        >
          <el-option v-for="m in props.chatModels" :key="m.id" :label="m.display_name" :value="m.id" />
        </el-select>
      </el-form-item>
      <!-- 文档解析增强 -->
      <el-form-item :label="t('knowledge.base.docParseEnhanceLabel')">
        <div style="display: flex; flex-wrap: wrap; gap: 14px">
          <!-- 上下文锚点增强 -->
          <el-checkbox v-model="form.enableContextPrefix">{{ t('knowledge.base.enableContextPrefix') }}</el-checkbox>
          <!-- 表格表头复写保护 -->
          <el-checkbox v-model="form.preserveTableHeader">{{ t('knowledge.base.preserveTableHeader') }}</el-checkbox>
          <!-- PDF 页眉页脚去噪 -->
          <el-checkbox v-model="form.stripPdfHeaderFooter">{{ t('knowledge.base.stripPdfHeaderFooter') }}</el-checkbox>
        </div>
      </el-form-item>
      <!-- 语义/词法权重 -->
      <el-form-item :label="t('knowledge.base.hybridWeightLabel')">
        <div style="width: 100%; display: flex; align-items: center; gap: 12px">
          <el-slider v-model="form.vectorWeight" :min="0" :max="1" :step="0.05" style="flex: 1" />
          <span style="font-size: 12px; color: #475569; min-width: 125px">
            <!-- 语义 {semantic}% / 词法 {lexical}% -->
            {{
              t('knowledge.base.weightRatioText', {
                semantic: Math.round(form.vectorWeight * 100),
                lexical: Math.round((1 - form.vectorWeight) * 100)
              })
            }}
          </span>
        </div>
      </el-form-item>
      <!-- 相关性阈值 -->
      <el-form-item :label="t('knowledge.base.scoreThresholdLabel')">
        <div style="display: flex; gap: 12px; align-items: center">
          <el-input-number v-model="form.minScoreThreshold" :min="0" :max="1" :step="0.05" :precision="2" style="width: 130px" />
          <!-- 邻接窗口 -->
          <span style="font-size: 12px; color: #64748b">{{ t('knowledge.base.adjacentWindowLabel') }}</span>
          <el-select v-model="form.adjacentWindow" style="width: 110px">
            <!-- 关闭 -->
            <el-option :value="0" :label="t('knowledge.base.windowOff')" />
            <!-- 前后各 1 块 -->
            <el-option :value="1" :label="t('knowledge.base.window1')" />
            <!-- 前后各 2 块 -->
            <el-option :value="2" :label="t('knowledge.base.window2')" />
          </el-select>
        </div>
      </el-form-item>
      <!-- 默认开启精排 -->
      <el-form-item :label="t('knowledge.base.defaultEnableRerankLabel')">
        <el-switch v-model="form.enableRerank" />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 创建 -->
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('knowledge.base.createBtn') }}</el-button>
    </template>
  </CudxDialog>
</template>
