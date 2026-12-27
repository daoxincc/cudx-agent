<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { Check } from '@element-plus/icons-vue'
import type { ModelDefinition } from '@/api/model'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

export interface KbChunkConfigState {
  embeddingModelId: string
  rerankModelId: string
  parseMode: string
  visionModelId: string
  visionMaxPages?: number
  visionRenderDpi?: number
  maxTableRowsPerChunk?: number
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
  defaultTopK: number
  rerankTopN: number
  maxChunksPerDoc: number
}

defineProps<{
  config: KbChunkConfigState
  embeddingModels: ModelDefinition[]
  rerankModels: ModelDefinition[]
  chatModels: ModelDefinition[]
  saving?: boolean
}>()

const emit = defineEmits<{
  save: []
}>()

const { t } = useI18n()
</script>

<template>
  <div class="strategy-panel">
    <div class="strategy-scroll">
      <section class="strategy-section">
        <div class="strategy-section__head">
          <!-- 模型绑定 -->
          <h4 class="strategy-section__title">{{ t('knowledge.base.sectionModelBinding') }}</h4>
          <span class="strategy-section__hint">
            <!-- 未指定时自动沿用租户默认向量模型；精排模型用于多路召回后的相关性重排 -->
            {{ t('knowledge.base.sectionModelBindingHint') }}
          </span>
        </div>
        <div class="strategy-grid">
          <div class="strategy-field">
            <!-- 默认向量模型 -->
            <label class="strategy-label">{{ t('knowledge.base.defaultEmbeddingModelLabel') }}</label>
            <!-- 使用租户默认向量模型 -->
            <el-select
              v-model="config.embeddingModelId"
              clearable
              :placeholder="t('knowledge.base.useTenantDefaultEmbedding')"
            >
              <el-option v-for="m in embeddingModels" :key="m.id" :label="m.display_name" :value="m.id" />
            </el-select>
          </div>
          <div class="strategy-field">
            <!-- 默认精排模型 -->
            <label class="strategy-label">{{ t('knowledge.base.defaultRerankModelLabel') }}</label>
            <!-- 未绑定（按需在检索时指定） -->
            <el-select
              v-model="config.rerankModelId"
              clearable
              :placeholder="t('knowledge.base.rerankUnboundPlaceholder')"
            >
              <el-option v-for="m in rerankModels" :key="m.id" :label="m.display_name" :value="m.id" />
            </el-select>
          </div>
        </div>
      </section>

      <section class="strategy-section">
        <div class="strategy-section__head">
          <!-- 文档解析与切块策略 -->
          <h4 class="strategy-section__title">{{ t('knowledge.base.sectionParseChunk') }}</h4>
          <span class="strategy-section__hint">
            <!-- 作为该知识库后续新上传文档的默认解析与切块参数（不影响已入库历史切片） -->
            {{ t('knowledge.base.sectionParseChunkHint') }}
          </span>
        </div>
        <div class="strategy-grid">
          <div class="strategy-field">
            <!-- 文档解析模式 -->
            <label class="strategy-label">{{ t('knowledge.base.parseModeLabel') }}</label>
            <BizDictSelect v-model="config.parseMode" code="kb_parse_mode" :clearable="false" />
            <!-- 标准模式零额外成本；智能多模态仅对含图表/扫描件的复杂 PDF 页调用视觉模型 -->
            <span class="strategy-field__tip">{{ t('knowledge.base.parseModeTip') }}</span>
          </div>
          <div v-if="config.parseMode !== 'STANDARD'" class="strategy-field">
            <!-- 视觉解析模型 -->
            <label class="strategy-label">{{ t('knowledge.base.visionModelLabel') }}</label>
            <!-- 默认使用租户默认多模态对话模型 -->
            <el-select
              v-model="config.visionModelId"
              clearable
              :placeholder="t('knowledge.base.visionModelPlaceholder')"
            >
              <el-option v-for="m in chatModels" :key="m.id" :label="m.display_name" :value="m.id" />
            </el-select>
            <!-- 请选择支持图像输入的多模态模型（如 Qwen-VL / GPT-4o / Gemini），不可用时自动降级本地解析 -->
            <span class="strategy-field__tip">{{ t('knowledge.base.visionModelTip') }}</span>
          </div>
        </div>

        <div v-if="config.parseMode !== 'STANDARD'" class="strategy-grid">
          <div class="strategy-field">
            <!-- 单文档最大视觉页数 -->
            <label class="strategy-label">{{ t('knowledge.base.visionMaxPagesLabel') }}</label>
            <el-input-number
              v-model="config.visionMaxPages"
              :min="1"
              :max="200"
              :step="5"
              :value-on-clear="null"
              placeholder="30"
              controls-position="right"
              style="width: 100%"
            />
            <!-- 留空默认 30 页（范围 1~200），防超大 PDF 失控消耗 -->
            <span class="strategy-field__tip">{{ t('knowledge.base.visionMaxPagesTip') }}</span>
          </div>
          <div class="strategy-field">
            <!-- 视觉渲染清晰度 (DPI) -->
            <label class="strategy-label">{{ t('knowledge.base.visionRenderDpiLabel') }}</label>
            <el-input-number
              v-model="config.visionRenderDpi"
              :min="72"
              :max="300"
              :step="10"
              :value-on-clear="null"
              placeholder="150"
              controls-position="right"
              style="width: 100%"
            />
            <!-- 留空默认 150 DPI（范围 72~300），小字/密集图表可调高至 200 -->
            <span class="strategy-field__tip">{{ t('knowledge.base.visionRenderDpiTip') }}</span>
          </div>
        </div>

        <div class="strategy-grid strategy-grid--3">
          <div class="strategy-field">
            <!-- 切块方案 -->
            <label class="strategy-label">{{ t('knowledge.base.chunkStrategyLabel') }}</label>
            <BizDictSelect v-model="config.chunkStrategy" code="kb_chunk_strategy" :clearable="false" />
          </div>
          <div class="strategy-field">
            <!-- 目标切块长度（字符） -->
            <label class="strategy-label">{{ t('knowledge.base.targetChunkSizeLabel') }}</label>
            <el-input-number
              v-model="config.chunkSize"
              :min="150"
              :max="4000"
              :step="100"
              controls-position="right"
              style="width: 100%"
            />
          </div>
          <div class="strategy-field">
            <!-- 相邻切片重叠（字符） -->
            <label class="strategy-label">{{ t('knowledge.base.chunkOverlapLabel') }}</label>
            <el-input-number
              v-model="config.chunkOverlap"
              :min="0"
              :max="800"
              :step="20"
              controls-position="right"
              style="width: 100%"
            />
          </div>
        </div>

        <div class="strategy-grid">
          <div v-if="config.chunkStrategy === 'PARAGRAPH'" class="strategy-field">
            <!-- 自定义分段分隔符 -->
            <label class="strategy-label">{{ t('knowledge.base.customParagraphDelimiterLabel') }}</label>
            <!-- 留空默认按空行分段 -->
            <el-input
              v-model="config.chunkDelimiter"
              :placeholder="t('knowledge.base.customParagraphDelimiterPlaceholder')"
            />
          </div>
          <div class="strategy-field">
            <!-- 单切片最大表格行数 -->
            <label class="strategy-label">{{ t('knowledge.base.maxTableRowsPerChunkLabel') }}</label>
            <el-input-number
              v-model="config.maxTableRowsPerChunk"
              :min="5"
              :max="200"
              :step="5"
              :value-on-clear="null"
              placeholder="25"
              controls-position="right"
              style="width: 100%"
            />
            <!-- 留空默认 25 行（范围 5~200），按行数拆分长表格并自动复写表头 -->
            <span class="strategy-field__tip">{{ t('knowledge.base.maxTableRowsPerChunkTip') }}</span>
          </div>
        </div>

        <div class="strategy-switches">
          <!-- 上下文锚点增强 -->
          <el-checkbox v-model="config.enableContextPrefix">{{ t('knowledge.base.enableContextPrefix') }}</el-checkbox>
          <!-- 表格表头复写保护 -->
          <el-checkbox v-model="config.preserveTableHeader">{{ t('knowledge.base.preserveTableHeader') }}</el-checkbox>
          <!-- PDF 页眉页脚去噪 -->
          <el-checkbox v-model="config.stripPdfHeaderFooter">{{ t('knowledge.base.stripPdfHeaderFooter') }}</el-checkbox>
        </div>
      </section>

      <section class="strategy-section">
        <div class="strategy-section__head">
          <!-- 默认混合检索策略 -->
          <h4 class="strategy-section__title">{{ t('knowledge.base.sectionHybridRetrieval') }}</h4>
          <span class="strategy-section__hint">
            <!-- 应用于智能体知识库问答及检索调试台的默认召回权重与过滤参数 -->
            {{ t('knowledge.base.sectionHybridRetrievalHint') }}
          </span>
        </div>

        <div class="strategy-weight-row">
          <div class="strategy-weight-header">
            <!-- 语义向量与词法检索权重配比 -->
            <span class="strategy-label">{{ t('knowledge.base.hybridWeightFullLabel') }}</span>
            <span class="strategy-weight-value">
              <!-- 语义 {semantic}% / 词法 {lexical}% -->
              {{
                t('knowledge.base.weightRatioText', {
                  semantic: Math.round(config.vectorWeight * 100),
                  lexical: Math.round((1 - config.vectorWeight) * 100)
                })
              }}
            </span>
          </div>
          <el-slider v-model="config.vectorWeight" :min="0" :max="1" :step="0.05" />
        </div>

        <div class="strategy-grid strategy-grid--3">
          <div class="strategy-field">
            <!-- 最低相关性得分阈值 -->
            <label class="strategy-label">{{ t('knowledge.base.minScoreThresholdLabel') }}</label>
            <el-input-number
              v-model="config.minScoreThreshold"
              :min="0"
              :max="1"
              :step="0.05"
              :precision="2"
              controls-position="right"
              style="width: 100%"
            />
          </div>
          <div class="strategy-field">
            <!-- 邻接上下文扩展窗口 -->
            <label class="strategy-label">{{ t('knowledge.base.adjacentExpandWindowLabel') }}</label>
            <el-select v-model="config.adjacentWindow">
              <!-- 关闭 -->
              <el-option :value="0" :label="t('knowledge.base.windowOff')" />
              <!-- 前后各扩展 1 块 -->
              <el-option :value="1" :label="t('knowledge.base.windowExpand1')" />
              <!-- 前后各扩展 2 块 -->
              <el-option :value="2" :label="t('knowledge.base.windowExpand2')" />
            </el-select>
          </div>
          <div class="strategy-field strategy-field--switch">
            <!-- 默认开启精排 -->
            <label class="strategy-label">{{ t('knowledge.base.defaultEnableRerankLabel') }}</label>
            <!-- 开启 / 关闭 -->
            <el-switch
              v-model="config.defaultEnableRerank"
              :active-text="t('knowledge.base.switchOn')"
              :inactive-text="t('knowledge.base.switchOff')"
            />
          </div>
        </div>

        <div class="strategy-grid strategy-grid--3">
          <div class="strategy-field">
            <!-- 默认返回条数（Top-K） -->
            <label class="strategy-label">{{ t('knowledge.base.defaultTopKLabel') }}</label>
            <el-input-number
              v-model="config.defaultTopK"
              :min="1"
              :max="20"
              :step="1"
              controls-position="right"
              style="width: 100%"
            />
            <!-- 未显式传参时生效（1~20） -->
            <span class="strategy-field__tip">{{ t('knowledge.base.defaultTopKTip') }}</span>
          </div>
          <div class="strategy-field">
            <!-- 精排候选池（Top-N） -->
            <label class="strategy-label">{{ t('knowledge.base.rerankTopNLabel') }}</label>
            <el-input-number
              v-model="config.rerankTopN"
              :min="0"
              :max="50"
              :step="5"
              controls-position="right"
              style="width: 100%"
            />
            <!-- 0 表示按 Top-K 自动计算，最大 50 -->
            <span class="strategy-field__tip">{{ t('knowledge.base.rerankTopNTip') }}</span>
          </div>
          <div class="strategy-field">
            <!-- 单文档主切片配额 -->
            <label class="strategy-label">{{ t('knowledge.base.maxChunksPerDocLabel') }}</label>
            <el-input-number
              v-model="config.maxChunksPerDoc"
              :min="0"
              :max="10"
              :step="1"
              controls-position="right"
              style="width: 100%"
            />
            <!-- 0 表示不限；多文档库建议设 1 提升多样性 -->
            <span class="strategy-field__tip">{{ t('knowledge.base.maxChunksPerDocTip') }}</span>
          </div>
        </div>
      </section>
    </div>

    <div class="strategy-footer">
      <AuthPermission perm="kb:manage">
        <el-button type="primary" :icon="Check" :loading="saving" @click="emit('save')">
          <!-- 保存默认配置 -->
          {{ t('knowledge.base.saveDefaultConfigBtn') }}
        </el-button>
      </AuthPermission>
    </div>
  </div>
</template>

<style scoped>
.strategy-panel {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.strategy-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding-right: 4px;
}

.strategy-section {
  padding: 16px 18px;
  border-radius: 8px;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.strategy-section__head {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.strategy-section__title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--cudx-text-primary);
}

.strategy-section__hint {
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.strategy-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.strategy-grid--3 {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.strategy-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.strategy-field--narrow {
  max-width: 320px;
}

.strategy-field--switch {
  justify-content: flex-start;
}

.strategy-label {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--cudx-text-regular);
}

.strategy-field__tip {
  font-size: 11.5px;
  color: var(--cudx-text-placeholder);
  line-height: 1.4;
}

.strategy-switches {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  padding-top: 4px;
}

.strategy-weight-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-width: 460px;
}

.strategy-weight-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.strategy-weight-value {
  font-size: 12px;
  font-weight: 600;
  color: #2563eb;
}

.strategy-footer {
  display: flex;
  justify-content: flex-end;
  padding-top: 12px;
  border-top: 1px solid var(--cudx-border-lighter);
  flex-shrink: 0;
}

@media (max-width: 1100px) {
  .strategy-grid--3 {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
