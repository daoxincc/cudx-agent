<script setup lang="ts">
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
</script>

<template>
  <div class="strategy-panel">
    <div class="strategy-scroll">
      <section class="strategy-section">
        <div class="strategy-section__head">
          <h4 class="strategy-section__title">模型绑定</h4>
          <span class="strategy-section__hint">
            未指定时自动沿用租户默认向量模型；精排模型用于多路召回后的相关性重排
          </span>
        </div>
        <div class="strategy-grid">
          <div class="strategy-field">
            <label class="strategy-label">默认向量模型</label>
            <el-select v-model="config.embeddingModelId" clearable placeholder="使用租户默认向量模型">
              <el-option v-for="m in embeddingModels" :key="m.id" :label="m.display_name" :value="m.id" />
            </el-select>
          </div>
          <div class="strategy-field">
            <label class="strategy-label">默认精排模型</label>
            <el-select v-model="config.rerankModelId" clearable placeholder="未绑定（按需在检索时指定）">
              <el-option v-for="m in rerankModels" :key="m.id" :label="m.display_name" :value="m.id" />
            </el-select>
          </div>
        </div>
      </section>

      <section class="strategy-section">
        <div class="strategy-section__head">
          <h4 class="strategy-section__title">文档解析与切块策略</h4>
          <span class="strategy-section__hint">
            作为该知识库后续新上传文档的默认解析与切块参数（不影响已入库历史切片）
          </span>
        </div>
        <div class="strategy-grid strategy-grid--3">
          <div class="strategy-field">
            <label class="strategy-label">切块方案</label>
            <BizDictSelect v-model="config.chunkStrategy" code="kb_chunk_strategy" :clearable="false" />
          </div>
          <div class="strategy-field">
            <label class="strategy-label">目标切块长度（字符）</label>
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
            <label class="strategy-label">相邻切片重叠（字符）</label>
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
          <label class="strategy-label">自定义分段分隔符</label>
          <el-input v-model="config.chunkDelimiter" placeholder="留空默认按空行分段" />
        </div>

        <div class="strategy-switches">
          <el-checkbox v-model="config.enableContextPrefix">上下文锚点增强</el-checkbox>
          <el-checkbox v-model="config.preserveTableHeader">表格表头复写保护</el-checkbox>
          <el-checkbox v-model="config.stripPdfHeaderFooter">PDF 页眉页脚去噪</el-checkbox>
        </div>
      </section>

      <section class="strategy-section">
        <div class="strategy-section__head">
          <h4 class="strategy-section__title">默认混合检索策略</h4>
          <span class="strategy-section__hint">
            应用于智能体知识库问答及检索调试台的默认召回权重与过滤参数
          </span>
        </div>

        <div class="strategy-weight-row">
          <div class="strategy-weight-header">
            <span class="strategy-label">语义向量与词法检索权重配比</span>
            <span class="strategy-weight-value">
              语义 {{ Math.round(config.vectorWeight * 100) }}% / 词法
              {{ Math.round((1 - config.vectorWeight) * 100) }}%
            </span>
          </div>
          <el-slider v-model="config.vectorWeight" :min="0" :max="1" :step="0.05" />
        </div>

        <div class="strategy-grid strategy-grid--3">
          <div class="strategy-field">
            <label class="strategy-label">最低相关性得分阈值</label>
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
            <label class="strategy-label">邻接上下文扩展窗口</label>
            <el-select v-model="config.adjacentWindow">
              <el-option :value="0" label="关闭" />
              <el-option :value="1" label="前后各扩展 1 块" />
              <el-option :value="2" label="前后各扩展 2 块" />
            </el-select>
          </div>
          <div class="strategy-field strategy-field--switch">
            <label class="strategy-label">默认开启精排</label>
            <el-switch v-model="config.defaultEnableRerank" active-text="开启" inactive-text="关闭" />
          </div>
        </div>

        <div class="strategy-grid strategy-grid--3">
          <div class="strategy-field">
            <label class="strategy-label">默认返回条数（Top-K）</label>
            <el-input-number
              v-model="config.defaultTopK"
              :min="1"
              :max="20"
              :step="1"
              controls-position="right"
              style="width: 100%"
            />
            <span class="strategy-field__tip">未显式传参时生效（1~20）</span>
          </div>
          <div class="strategy-field">
            <label class="strategy-label">精排候选池（Top-N）</label>
            <el-input-number
              v-model="config.rerankTopN"
              :min="0"
              :max="50"
              :step="5"
              controls-position="right"
              style="width: 100%"
            />
            <span class="strategy-field__tip">0 表示按 Top-K 自动计算，最大 50</span>
          </div>
          <div class="strategy-field">
            <label class="strategy-label">单文档主切片配额</label>
            <el-input-number
              v-model="config.maxChunksPerDoc"
              :min="0"
              :max="10"
              :step="1"
              controls-position="right"
              style="width: 100%"
            />
            <span class="strategy-field__tip">0 表示不限；多文档库建议设 1 提升多样性</span>
          </div>
        </div>
      </section>
    </div>

    <div class="strategy-footer">
      <AuthPermission perm="kb:manage">
        <el-button type="primary" :icon="Check" :loading="saving" @click="emit('save')">
          保存默认配置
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
  background: #f8fafc;
  border: 1px solid #e2e8f0;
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
  color: #0f172a;
}

.strategy-section__hint {
  font-size: 12px;
  color: #64748b;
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
  color: #334155;
}

.strategy-field__tip {
  font-size: 11.5px;
  color: #94a3b8;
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
