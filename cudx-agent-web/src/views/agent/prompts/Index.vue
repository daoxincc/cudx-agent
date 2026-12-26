<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Check, Plus, Refresh, View } from '@element-plus/icons-vue'
import { promptApi, type PromptTemplateItem, type PromptVersionItem } from '@/api/prompt'
import { showApiError } from '@/utils/http'
import AuthPermission from '@/components/AuthPermission.vue'
import CudxCodeBlock from '@/components/CudxCodeBlock.vue'
import CudxPage from '@/components/CudxPage.vue'
import CudxSplitLayout from '@/components/CudxSplitLayout.vue'
import PromptTemplateSidebar from './PromptTemplateSidebar.vue'
import PromptCreateDialog from './PromptCreateDialog.vue'
import PromptVersionTable from './PromptVersionTable.vue'

defineOptions({ name: 'PromptsView' })

const loading = shallowRef(false)
const keyword = shallowRef('')
const templates = ref<PromptTemplateItem[]>([])
const activeTemplateId = shallowRef<string | null>(null)
const versions = ref<PromptVersionItem[]>([])
const versionsLoading = shallowRef(false)
const savingVersion = shallowRef(false)
const createDialogRef = ref<InstanceType<typeof PromptCreateDialog> | null>(null)

const editorForm = reactive({
  systemPrompt: '',
  userPromptTemplate: '',
  temperature: undefined as number | undefined,
  topP: undefined as number | undefined,
  maxTokens: undefined as number | undefined,
  changeLog: '',
  publishImmediately: true
})

const previewVars = reactive<Record<string, string>>({})
const previewResult = ref<{
  variables: string[]
  renderedSystemPrompt: string
  renderedUserPrompt: string
} | null>(null)

const activeTemplate = computed(
  () => templates.value.find((t) => t.id === activeTemplateId.value) || null
)

async function loadTemplates() {
  loading.value = true
  try {
    templates.value = await promptApi.listTemplates(keyword.value.trim() || undefined)
    if (!activeTemplateId.value && templates.value.length > 0) {
      await selectTemplate(templates.value[0].id)
    }
  } catch (err: unknown) {
    // 加载 Prompt 模板失败
    showApiError(err, t('agent.prompts.loadFailed'))
  } finally {
    loading.value = false
  }
}

async function selectTemplate(id: string) {
  activeTemplateId.value = id
  versionsLoading.value = true
  previewResult.value = null
  try {
    versions.value = await promptApi.listVersions(id)
    const published = versions.value.find((v) => v.isPublished) || versions.value[0]
    if (published) loadVersionToEditor(published)
  } catch (err: unknown) {
    // 加载版本历史失败
    showApiError(err, t('agent.prompts.loadVersionsFailed'))
  } finally {
    versionsLoading.value = false
  }
}

function loadVersionToEditor(v: PromptVersionItem) {
  editorForm.systemPrompt = v.systemPrompt || ''
  editorForm.userPromptTemplate = v.userPromptTemplate || ''
  const mp = v.modelParams || {}
  editorForm.temperature = typeof mp.temperature === 'number' ? mp.temperature : undefined
  editorForm.topP = typeof mp.topP === 'number' ? mp.topP : undefined
  editorForm.maxTokens = typeof mp.maxTokens === 'number' ? mp.maxTokens : undefined
  editorForm.changeLog = ''
}

async function handleTemplateCreated(id: string) {
  await loadTemplates()
  await selectTemplate(id)
}

async function handleDeleteTemplate(tpl: PromptTemplateItem) {
  try {
    // 确认删除模板「{name}」及其全部版本历史吗？ / 删除确认
    await ElMessageBox.confirm(t('agent.prompts.deleteConfirm', { name: tpl.name }), t('agent.prompts.deleteTitle'), {
      type: 'warning'
    })
    await promptApi.deleteTemplate(tpl.id)
    if (activeTemplateId.value === tpl.id) {
      activeTemplateId.value = null
      versions.value = []
    }
    // 模板已删除
    ElMessage.success(t('agent.prompts.deletedSuccess'))
    await loadTemplates()
  } catch (err: unknown) {
    // 删除模板失败
    if (err !== 'cancel') showApiError(err, t('agent.prompts.deleteFailed'))
  }
}

async function handleSaveNewVersion() {
  if (!activeTemplateId.value) return
  savingVersion.value = true
  try {
    const modelParams: Record<string, unknown> = {}
    if (typeof editorForm.temperature === 'number' && !Number.isNaN(editorForm.temperature)) {
      modelParams.temperature = editorForm.temperature
    }
    if (typeof editorForm.topP === 'number' && !Number.isNaN(editorForm.topP)) {
      modelParams.topP = editorForm.topP
    }
    if (typeof editorForm.maxTokens === 'number' && editorForm.maxTokens > 0) {
      modelParams.maxTokens = editorForm.maxTokens
    }
    await promptApi.createVersion(activeTemplateId.value, {
      systemPrompt: editorForm.systemPrompt,
      userPromptTemplate: editorForm.userPromptTemplate,
      modelParams,
      // 更新提示词内容
      changeLog: editorForm.changeLog || t('agent.prompts.defaultChangeLog'),
      publishImmediately: editorForm.publishImmediately
    })
    // 新版本已保存并发布 / 新版本已保存
    ElMessage.success(editorForm.publishImmediately ? t('agent.prompts.versionSavedPublished') : t('agent.prompts.versionSaved'))
    await Promise.all([loadTemplates(), selectTemplate(activeTemplateId.value)])
  } catch (err: unknown) {
    // 保存新版本失败
    showApiError(err, t('agent.prompts.saveVersionFailed'))
  } finally {
    savingVersion.value = false
  }
}

async function handlePublishVersion(v: PromptVersionItem) {
  if (!activeTemplateId.value) return
  try {
    await promptApi.publishVersion(activeTemplateId.value, v.id)
    // 已切换线上生效版本为 v{version}
    ElMessage.success(t('agent.prompts.switchedOnlineVersion', { version: v.versionNo }))
    await Promise.all([loadTemplates(), selectTemplate(activeTemplateId.value)])
  } catch (err: unknown) {
    // 发布版本失败
    showApiError(err, t('agent.prompts.publishVersionFailed'))
  }
}

async function handlePreview() {
  try {
    const res = await promptApi.preview({
      systemPrompt: editorForm.systemPrompt,
      userPromptTemplate: editorForm.userPromptTemplate,
      variables: { ...previewVars }
    })
    previewResult.value = res
    for (const v of res.variables) {
      if (!(v in previewVars)) previewVars[v] = ''
    }
  } catch (err: unknown) {
    // 变量渲染预览失败
    showApiError(err, t('agent.prompts.previewFailed'))
  }
}

onMounted(() => {
  void loadTemplates()
})
const { t } = useI18n()
</script>

<template>
  <!-- Prompt 工坊 / 集中管理提示词模板、变量渲染与历史版本回滚 -->
  <CudxPage :title="t('pages.agent.promptsTitle')" :subtitle="t('pages.agent.promptsSubtitle')">
    <template #actions>
      <!-- 查询 -->
      <el-input
        v-model="keyword"
        :placeholder="t('common.search')"
        clearable
        style="width: 220px"
        @keyup.enter="loadTemplates"
        @clear="loadTemplates"
      />
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="loading" @click="loadTemplates">{{ t('common.refresh') }}</el-button>
      <AuthPermission perm="prompt:manage">
        <!-- 新增 -->
        <el-button type="primary" :icon="Plus" @click="createDialogRef?.open()">{{ t('common.create') }}</el-button>
      </AuthPermission>
    </template>

    <CudxSplitLayout
      gap="16px"
      :main-scrollable="Boolean(activeTemplate)"
      :main-empty="!activeTemplate"
    >
      <template #aside>
        <PromptTemplateSidebar
          :templates="templates"
          :active-template-id="activeTemplateId"
          :loading="loading"
          @select="selectTemplate"
          @delete="handleDeleteTemplate"
        />
      </template>

      <template v-if="activeTemplate">
        <div class="editor-header">
          <div>
            <h3 class="editor-title">{{ activeTemplate.name }}</h3>
            <span class="sub-text">{{ activeTemplate.description || activeTemplate.code }}</span>
          </div>
          <div class="editor-actions">
            <!-- 变量渲染预览 -->
            <el-button :icon="View" @click="handlePreview">{{ t('agent.prompts.previewRender') }}</el-button>
            <AuthPermission perm="prompt:manage">
              <!-- 保存后立即发布 -->
              <el-checkbox v-model="editorForm.publishImmediately">{{ t('agent.prompts.publishAfterSave') }}</el-checkbox>
              <el-button type="primary" :icon="Check" :loading="savingVersion" @click="handleSaveNewVersion">
                <!-- 提交新版本 -->
                {{ t('agent.prompts.submitNewVersion') }}
              </el-button>
            </AuthPermission>
          </div>
        </div>

        <el-form label-position="top">
          <!-- 系统提示词 (System Prompt，支持 {'{{variable}}'} 变量占位符) -->
          <el-form-item :label="t('agent.prompts.systemPromptLabel')">
            <!-- 定义智能体角色、职责、约束与输出风格... -->
            <el-input
              v-model="editorForm.systemPrompt"
              type="textarea"
              :rows="7"
              :placeholder="t('agent.prompts.systemPromptPlaceholder')"
            />
          </el-form-item>
          <!-- 用户提示词模板 (可选，支持 {'{{variable}}'} 或 {'{{input}}'} 占位符) -->
          <el-form-item :label="t('agent.prompts.userPromptLabel')">
            <!-- 可选，定义结构化输入模板，例如：请针对 {'{{topic}}'} 输出分析报告 -->
            <el-input
              v-model="editorForm.userPromptTemplate"
              type="textarea"
              :rows="3"
              :placeholder="t('agent.prompts.userPromptPlaceholder')"
            />
          </el-form-item>
          <!-- 推荐推理参数 (可选，留空继承模型默认参数) -->
          <el-form-item :label="t('agent.prompts.modelParamsLabel')">
            <div class="model-params-row">
              <div class="param-item">
                <span class="param-label">Temperature</span>
                <!-- 默认 -->
                <el-input-number v-model="editorForm.temperature" :min="0" :max="2" :step="0.1" :precision="2" :placeholder="t('agent.prompts.defaultPlaceholder')" />
              </div>
              <div class="param-item">
                <span class="param-label">Top-P</span>
                <!-- 默认 -->
                <el-input-number v-model="editorForm.topP" :min="0" :max="1" :step="0.05" :precision="2" :placeholder="t('agent.prompts.defaultPlaceholder')" />
              </div>
              <div class="param-item">
                <span class="param-label">Max Tokens</span>
                <!-- 默认 -->
                <el-input-number v-model="editorForm.maxTokens" :min="64" :max="128000" :step="256" :placeholder="t('agent.prompts.defaultPlaceholder')" />
              </div>
            </div>
          </el-form-item>
          <!-- 版本变更说明 -->
          <el-form-item :label="t('agent.prompts.changeLogLabel')">
            <!-- 简要记录本次调整动机与变更点 -->
            <el-input v-model="editorForm.changeLog" :placeholder="t('agent.prompts.changeLogPlaceholder')" />
          </el-form-item>
        </el-form>

        <div v-if="previewResult" class="preview-box">
          <!-- 变量测试与渲染结果 -->
          <div class="preview-title">{{ t('agent.prompts.previewBoxTitle') }}</div>
          <div v-if="previewResult.variables.length > 0" class="var-inputs">
            <el-input
              v-for="v in previewResult.variables"
              :key="v"
              v-model="previewVars[v]"
              size="small"
              style="width: 200px"
              @change="handlePreview"
            >
              <template #prepend>{{ v }}</template>
            </el-input>
          </div>
          <!-- System Prompt 渲染结果 -->
          <CudxCodeBlock
            :title="t('agent.prompts.systemPromptRendered')"
            :content="previewResult.renderedSystemPrompt"
            max-height="220px"
          />
          <!-- User Prompt 渲染结果 -->
          <CudxCodeBlock
            v-if="previewResult.renderedUserPrompt"
            :title="t('agent.prompts.userPromptRendered')"
            :content="previewResult.renderedUserPrompt"
            max-height="220px"
            style="margin-top: 10px"
          />
        </div>

        <PromptVersionTable
          :versions="versions"
          :loading="versionsLoading"
          @load="loadVersionToEditor"
          @publish="handlePublishVersion"
        />
      </template>

      <!-- 请选择或新建一个 Prompt 模板 -->
      <el-empty v-else :description="t('agent.prompts.emptySelection')" />
    </CudxSplitLayout>

    <PromptCreateDialog ref="createDialogRef" @created="handleTemplateCreated" />
  </CudxPage>
</template>

<style scoped>
.editor-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.editor-title {
  margin: 0;
}

.editor-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}

.sub-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.preview-box {
  background: var(--el-fill-color-light);
  border-radius: 8px;
  padding: 12px;
  margin-bottom: 16px;
}

.preview-title {
  font-weight: 600;
  margin-bottom: 8px;
}

.var-inputs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
}

.model-params-row {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  align-items: center;
}

.param-item {
  display: flex;
  align-items: center;
  gap: 8px;
}

.param-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
