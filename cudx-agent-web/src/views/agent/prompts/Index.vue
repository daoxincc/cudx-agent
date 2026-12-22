<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Check, Delete, Plus, Refresh, View } from '@element-plus/icons-vue'
import { promptApi, type PromptTemplateItem, type PromptVersionItem } from '../../../api/prompt'
import { showApiError } from '../../../utils/http'
import { formatDateTime } from '../../../utils/date'
import AuthPermission from '../../../components/AuthPermission.vue'
import CudxPage from '../../../components/CudxPage.vue'
import CudxDialog from '../../../components/CudxDialog.vue'
import BizDictSelect from '../../../components/BizDictSelect.vue'
import { useDict } from '../../../composables/useDict'

defineOptions({ name: 'PromptsView' })

const { getLabel: getDictLabel } = useDict('ai_prompt_category')

const loading = ref(false)
const keyword = ref('')
const templates = ref<PromptTemplateItem[]>([])
const activeTemplateId = ref<string | null>(null)
const versions = ref<PromptVersionItem[]>([])
const versionsLoading = ref(false)
const savingVersion = ref(false)

const createVisible = ref(false)
const createForm = reactive({
  code: '',
  name: '',
  category: 'GENERAL',
  description: ''
})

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
const previewResult = ref<{ variables: string[]; renderedSystemPrompt: string; renderedUserPrompt: string } | null>(null)

const activeTemplate = computed(() => templates.value.find((t) => t.id === activeTemplateId.value) || null)

async function loadTemplates() {
  loading.value = true
  try {
    templates.value = await promptApi.listTemplates(keyword.value.trim() || undefined)
    if (!activeTemplateId.value && templates.value.length > 0) {
      await selectTemplate(templates.value[0].id)
    }
  } catch (err: any) {
    showApiError(err, '加载 Prompt 模板失败')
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
    if (published) {
      loadVersionToEditor(published)
    }
  } catch (err: any) {
    showApiError(err, '加载版本历史失败')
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

function openCreateDialog() {
  createForm.code = ''
  createForm.name = ''
  createForm.category = 'GENERAL'
  createForm.description = ''
  createVisible.value = true
}

async function handleCreateTemplate() {
  if (!createForm.code.trim() || !createForm.name.trim()) {
    return ElMessage.warning('请填写模板编码和名称')
  }
  try {
    const res = await promptApi.createTemplate({ ...createForm })
    createVisible.value = false
    ElMessage.success('Prompt 模板已创建')
    await loadTemplates()
    await selectTemplate(res.id)
  } catch (err: any) {
    showApiError(err, '创建模板失败')
  }
}

async function handleDeleteTemplate(tpl: PromptTemplateItem) {
  try {
    await ElMessageBox.confirm(`确认删除模板「${tpl.name}」及其全部版本历史吗？`, '删除确认', { type: 'warning' })
    await promptApi.deleteTemplate(tpl.id)
    if (activeTemplateId.value === tpl.id) {
      activeTemplateId.value = null
      versions.value = []
    }
    ElMessage.success('模板已删除')
    await loadTemplates()
  } catch (err: any) {
    if (err !== 'cancel') showApiError(err, '删除模板失败')
  }
}

async function handleSaveNewVersion() {
  if (!activeTemplateId.value) return
  savingVersion.value = true
  try {
    const modelParams: Record<string, any> = {}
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
      changeLog: editorForm.changeLog || '更新提示词内容',
      publishImmediately: editorForm.publishImmediately
    })
    ElMessage.success(editorForm.publishImmediately ? '新版本已保存并发布' : '新版本已保存')
    await Promise.all([loadTemplates(), selectTemplate(activeTemplateId.value)])
  } catch (err: any) {
    showApiError(err, '保存新版本失败')
  } finally {
    savingVersion.value = false
  }
}

async function handlePublishVersion(v: PromptVersionItem) {
  if (!activeTemplateId.value) return
  try {
    await promptApi.publishVersion(activeTemplateId.value, v.id)
    ElMessage.success(`已切换线上生效版本为 v${v.versionNo}`)
    await Promise.all([loadTemplates(), selectTemplate(activeTemplateId.value)])
  } catch (err: any) {
    showApiError(err, '发布版本失败')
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
      if (!(v in previewVars)) {
        previewVars[v] = ''
      }
    }
  } catch (err: any) {
    showApiError(err, '变量渲染预览失败')
  }
}

onMounted(loadTemplates)
</script>

<template>
  <CudxPage title="Prompt 工坊">
    <template #actions>
      <el-input
        v-model="keyword"
        placeholder="搜索模板名称或编码"
        clearable
        style="width: 220px"
        @keyup.enter="loadTemplates"
        @clear="loadTemplates"
      />
      <el-button :icon="Refresh" :loading="loading" @click="loadTemplates">刷新</el-button>
      <AuthPermission perm="prompt:manage">
        <el-button type="primary" :icon="Plus" @click="openCreateDialog">新建模板</el-button>
      </AuthPermission>
    </template>

    <div class="prompt-layout">
      <div class="prompt-sidebar">
        <div
          v-for="tpl in templates"
          :key="tpl.id"
          class="prompt-card"
          :class="{ active: tpl.id === activeTemplateId }"
          @click="selectTemplate(tpl.id)"
        >
          <div class="prompt-card-top">
            <span class="prompt-name">{{ tpl.name }}</span>
            <el-tag size="small" type="success" v-if="tpl.publishedVersionNo">v{{ tpl.publishedVersionNo }}</el-tag>
          </div>
          <div class="prompt-meta">
            {{ tpl.code }} · {{ getDictLabel('ai_prompt_category', tpl.category, tpl.category) }} · {{ tpl.versionCount }} 版本
          </div>
          <div class="prompt-actions">
            <AuthPermission perm="prompt:manage">
              <el-button size="small" type="danger" link :icon="Delete" @click.stop="handleDeleteTemplate(tpl)">
                删除
              </el-button>
            </AuthPermission>
          </div>
        </div>
        <el-empty v-if="!loading && templates.length === 0" description="暂无 Prompt 模板" :image-size="60" />
      </div>

      <div class="prompt-editor-pane" v-if="activeTemplate">
        <div class="editor-header">
          <div>
            <h3 style="margin: 0">{{ activeTemplate.name }}</h3>
            <span class="sub-text">{{ activeTemplate.description || activeTemplate.code }}</span>
          </div>
          <div style="display: flex; gap: 8px; align-items: center">
            <el-button :icon="View" @click="handlePreview">变量渲染预览</el-button>
            <AuthPermission perm="prompt:manage">
              <el-checkbox v-model="editorForm.publishImmediately">保存后立即发布</el-checkbox>
              <el-button type="primary" :icon="Check" :loading="savingVersion" @click="handleSaveNewVersion">
                提交新版本
              </el-button>
            </AuthPermission>
          </div>
        </div>

        <el-form label-position="top" class="editor-form">
          <el-form-item label="系统提示词 (System Prompt，支持 {{variable}} 变量占位符)">
            <el-input v-model="editorForm.systemPrompt" type="textarea" :rows="7" placeholder="定义智能体角色、职责、约束与输出风格..." />
          </el-form-item>
          <el-form-item label="用户提示词模板 (可选，支持 {{variable}} 或 {{input}} 占位符)">
            <el-input v-model="editorForm.userPromptTemplate" type="textarea" :rows="3" placeholder="可选，定义结构化输入模板，例如：请针对 {{topic}} 输出分析报告" />
          </el-form-item>
          <el-form-item label="推荐推理参数 (可选，留空继承模型默认参数)">
            <div class="model-params-row">
              <div class="param-item">
                <span class="param-label">Temperature</span>
                <el-input-number v-model="editorForm.temperature" :min="0" :max="2" :step="0.1" :precision="2" placeholder="默认" size="small" />
              </div>
              <div class="param-item">
                <span class="param-label">Top-P</span>
                <el-input-number v-model="editorForm.topP" :min="0" :max="1" :step="0.05" :precision="2" placeholder="默认" size="small" />
              </div>
              <div class="param-item">
                <span class="param-label">Max Tokens</span>
                <el-input-number v-model="editorForm.maxTokens" :min="64" :max="128000" :step="256" placeholder="默认" size="small" />
              </div>
            </div>
          </el-form-item>
          <el-form-item label="版本变更说明">
            <el-input v-model="editorForm.changeLog" placeholder="简要记录本次调整动机与变更点" />
          </el-form-item>
        </el-form>

        <div v-if="previewResult" class="preview-box">
          <div class="preview-title">变量测试与渲染结果</div>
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
          <div class="preview-sub-label">System Prompt 渲染结果</div>
          <pre class="preview-code">{{ previewResult.renderedSystemPrompt }}</pre>
          <template v-if="previewResult.renderedUserPrompt">
            <div class="preview-sub-label" style="margin-top: 8px">User Prompt 渲染结果</div>
            <pre class="preview-code">{{ previewResult.renderedUserPrompt }}</pre>
          </template>
        </div>

        <div class="versions-section">
          <h4 style="margin: 0 0 8px">不可变版本历史</h4>
          <el-table :data="versions" v-loading="versionsLoading" size="small" border>
            <el-table-column label="版本" width="90">
              <template #default="{ row }">
                <el-tag :type="row.isPublished ? 'success' : 'info'" size="small">
                  v{{ row.versionNo }}{{ row.isPublished ? ' · 线上' : '' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="changeLog" label="变更说明" min-width="180" show-overflow-tooltip />
            <el-table-column label="创建时间" width="165">
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="180">
              <template #default="{ row }">
                <el-button size="small" type="primary" link :icon="View" @click="loadVersionToEditor(row)">
                  载入编辑
                </el-button>
                <AuthPermission perm="prompt:manage">
                  <el-button
                    v-if="!row.isPublished"
                    size="small"
                    type="success"
                    link
                    :icon="Check"
                    @click="handlePublishVersion(row)"
                  >
                    发布/回滚
                  </el-button>
                </AuthPermission>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>

      <div class="prompt-empty" v-else>
        <el-empty description="请选择或新建一个 Prompt 模板" />
      </div>
    </div>

    <CudxDialog v-model="createVisible" title="新建 Prompt 模板" width="480px">
      <el-form :model="createForm" label-width="92px">
        <el-form-item label="模板编码" required>
          <el-input v-model="createForm.code" placeholder="如 customer-support-v1" />
        </el-form-item>
        <el-form-item label="模板名称" required>
          <el-input v-model="createForm.name" placeholder="如 客服工单分析专家" />
        </el-form-item>
        <el-form-item label="分类">
          <BizDictSelect v-model="createForm.category" code="ai_prompt_category" :clearable="false" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="createForm.description" type="textarea" :rows="2" placeholder="可选描述" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" @click="handleCreateTemplate">确定</el-button>
      </template>
    </CudxDialog>
  </CudxPage>
</template>

<style scoped>
.prompt-layout {
  display: flex;
  gap: 16px;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}
.prompt-sidebar {
  width: 280px;
  flex-shrink: 0;
  overflow-y: auto;
  border-right: 1px solid var(--el-border-color-lighter);
  padding-right: 12px;
}
.prompt-card {
  padding: 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  margin-bottom: 10px;
  cursor: pointer;
  transition: border-color 0.2s;
}
.prompt-card:hover,
.prompt-card.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.prompt-card-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 4px;
}
.prompt-name {
  font-weight: 600;
  font-size: 14px;
}
.prompt-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.prompt-actions {
  margin-top: 6px;
  text-align: right;
}
.prompt-editor-pane {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  padding-right: 4px;
}
.editor-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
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
.preview-code {
  margin: 0;
  white-space: pre-wrap;
  font-size: 13px;
}
.preview-sub-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin-bottom: 4px;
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
.versions-section {
  margin-top: 12px;
}
.prompt-empty {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>
