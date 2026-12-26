<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { Check } from '@element-plus/icons-vue'
import type { ModelDefinition } from '@/api/model'
import AuthPermission from '@/components/AuthPermission.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'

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
  defaultTopK: number
  rerankTopN: number
  maxChunksPerDoc: number
}

defineProps<{
  config: KbChunkConfigState
  embeddingModels: ModelDefinition[]
  rerankModels: ModelDefinition[]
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
          <h4 class="strategy-section__title">{{ t('knowledge.base.sectionModelBinding') }}</h4>
          <span class="strategy-section__hint">
            {{ t('knowledge.base.sectionModelBindingHint') }}
          </span>
        </div>
        <div class="strategy-grid">
          <div class="strategy-field">
            <label class="strategy-label">{{ t('knowledge.base.defaultEmbeddingModelLabel') }}</label>
            <el-select
              v-model="config.embeddingModelId"
              clearable
              :placeholder="t('knowledge.base.useTenantDefaultEmbedding')"
            >
              <el-option v-for="m in embeddingModels" :key="m.id" :label="m.display_name" :value="m.id" />
            </el-select>
          </div>
          <div class="strategy-field">
            <label class="strategy-label">{{ t('knowledge.base.defaultRerankModelLabel') }}</label>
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
          <h4 class="strategy-section__title">{{ t('knowledge.base.sectionParseChunk') }}</h4>
          <span class="strategy-section__hint">
            {{ t('knowledge.base.sectionParseChunkHint') }}
          </span>
        </div>
        <div class="strategy-grid strategy-grid--3">
          <div class="strategy-field">
            <label class="strategy-label">{{ t('knowledge.base.chunkStrategyLabel') }}</label>
            <BizDictSelect v-model="config.chunkStrategy" code="kb_chunk_strategy" :clearable="false" />
          </div>
          <div class="strategy-field">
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

        <div v-if="config.chunkStrategy === 'PARAGRAPH'" class="strategy-field strategy-field--narrow">
          <label class="strategy-label">{{ t('knowledge.base.customParagraphDelimiterLabel') }}</label>
          <el-input
            v-model="config.chunkDelimiter"
            :placeholder="t('knowledge.base.customParagraphDelimiterPlaceholder')"
          />
        </div>

        <div class="strategy-switches">
          <el-checkbox v-model="config.enableContextPrefix">{{ t('knowledge.base.enableContextPrefix') }}</el-checkbox>
          <el-checkbox v-model="config.preserveTableHeader">{{ t('knowledge.base.preserveTableHeader') }}</el-checkbox>
          <el-checkbox v-model="config.stripPdfHeaderFooter">{{ t('knowledge.base.stripPdfHeaderFooter') }}</el-checkbox>
        </div>
      </section>

      <section class="strategy-section">
        <div class="strategy-section__head">
          <h4 class="strategy-section__title">{{ t('knowledge.base.sectionHybridRetrieval') }}</h4>
          <span class="strategy-section__hint">
            {{ t('knowledge.base.sectionHybridRetrievalHint') }}
          </span>
        </div>

        <div class="strategy-weight-row">
          <div class="strategy-weight-header">
            <span class="strategy-label">{{ t('knowledge.base.hybridWeightFullLabel') }}</span>
            <span class="strategy-weight-value">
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
            <label class="strategy-label">{{ t('knowledge.base.adjacentExpandWindowLabel') }}</label>
            <el-select v-model="config.adjacentWindow">
              <el-option :value="0" :label="t('knowledge.base.windowOff')" />
              <el-option :value="1" :label="t('knowledge.base.windowExpand1')" />
              <el-option :value="2" :label="t('knowledge.base.windowExpand2')" />
            </el-select>
          </div>
          <div class="strategy-field strategy-field--switch">
            <label class="strategy-label">{{ t('knowledge.base.defaultEnableRerankLabel') }}</label>
            <el-switch
              v-model="config.defaultEnableRerank"
              :active-text="t('knowledge.base.switchOn')"
              :inactive-text="t('knowledge.base.switchOff')"
            />
          </div>
        </div>

        <div class="strategy-grid strategy-grid--3">
          <div class="strategy-field">
            <label class="strategy-label">{{ t('knowledge.base.defaultTopKLabel') }}</label>
            <el-input-number
              v-model="config.defaultTopK"
              :min="1"
              :max="20"
              :step="1"
              controls-position="right"
              style="width: 100%"
            />
            <span class="strategy-field__tip">{{ t('knowledge.base.defaultTopKTip') }}</span>
          </div>
          <div class="strategy-field">
            <label class="strategy-label">{{ t('knowledge.base.rerankTopNLabel') }}</label>
            <el-input-number
              v-model="config.rerankTopN"
              :min="0"
              :max="50"
              :step="5"
              controls-position="right"
              style="width: 100%"
            />
            <span class="strategy-field__tip">{{ t('knowledge.base.rerankTopNTip') }}</span>
          </div>
          <div class="strategy-field">
            <label class="strategy-label">{{ t('knowledge.base.maxChunksPerDocLabel') }}</label>
            <el-input-number
              v-model="config.maxChunksPerDoc"
              :min="0"
              :max="10"
              :step="1"
              controls-position="right"
              style="width: 100%"
            />
            <span class="strategy-field__tip">{{ t('knowledge.base.maxChunksPerDocTip') }}</span>
          </div>
        </div>
      </section>
    </div>

    <div class="strategy-footer">
      <AuthPermission perm="kb:manage">
        <el-button type="primary" :icon="Check" :loading="saving" @click="emit('save')">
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
  border-top: 1px solid #f1f5f9;
  flex-shrink: 0;
}

@media (max-width: 1100px) {
  .strategy-grid--3 {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
