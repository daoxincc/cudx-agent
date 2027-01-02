<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Promotion, Refresh } from '@element-plus/icons-vue'
import { workflowApi, type WorkflowDefinition } from '@/api/workflow'
import { showApiError } from '@/utils/http'
import { useDict } from '@/composables/useDict'
import CudxPage from '@/components/CudxPage.vue'
import BizDictTag from '@/components/BizDictTag.vue'
import StartDialog from './StartDialog.vue'

defineOptions({ name: 'WorkflowStartView' })

const { t } = useI18n()
useDict('wf_category')
const router = useRouter()
const loading = ref(false)
const definitions = ref<WorkflowDefinition[]>([])
const startDialogRef = ref<InstanceType<typeof StartDialog> | null>(null)

async function loadPublished() {
  loading.value = true
  try {
    definitions.value = await workflowApi.listPublishedDefinitions()
  } catch (err: any) {
    // 加载已发布流程失败
    showApiError(err, t('workflow.start.loadFailed'))
  } finally {
    loading.value = false
  }
}

function handleStarted() {
  router.push('/workflow/tasks')
}

function handleCheckStarted() {
  router.push({ path: '/workflow/tasks', query: { tab: 'STARTED' } })
}

onMounted(loadPublished)
</script>

<template>
  <!-- 发起流程 / 选择已发布的企业审批流或 AI 智能编排流程，填写表单后一键提交运行 -->
  <CudxPage
    scrollable
    :title="t('pages.workflow.startTitle')"
    :subtitle="t('workflow.start.subtitle')"
  >
    <template #actions>
      <!-- 刷新 -->
      <el-button :icon="Refresh" :loading="loading" @click="loadPublished">{{ t('common.refresh') }}</el-button>
    </template>

    <div v-loading="loading" class="flow-card-grid">
      <el-card v-for="def in definitions" :key="def.id" shadow="hover" class="flow-card">
        <div class="flow-card__header">
          <div class="flow-card__title">{{ def.flowName }}</div>
          <BizDictTag code="wf_category" :value="def.category" effect="plain" />
        </div>
        <div class="flow-card__code">{{ def.flowCode }} · v{{ def.currentVersion }}</div>
        <!-- 暂无流程描述 -->
        <div class="flow-card__desc">{{ def.description || t('workflow.start.noDescription') }}</div>
        <div class="flow-card__footer">
          <AuthPermission perm="wf:instance:start">
            <el-button type="primary" :icon="Promotion" @click="startDialogRef?.open(def)">
              <!-- 立即发起 -->
              {{ t('workflow.start.startNow') }}
            </el-button>
          </AuthPermission>
        </div>
      </el-card>
    </div>

    <!-- 暂无已发布的工作流，请先在「流程设计」中发布流程 -->
    <el-empty v-if="!loading && definitions.length === 0" :description="t('workflow.start.emptyPublished')" />

    <StartDialog ref="startDialogRef" @started="handleStarted" @check-started="handleCheckStarted" />
  </CudxPage>
</template>

<style scoped>
.flow-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 16px;
}

.flow-card {
  border-radius: 10px;
}

.flow-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.flow-card__title {
  font-size: 15px;
  font-weight: 600;
  color: var(--cudx-text-primary);
}

.flow-card__code {
  margin-top: 6px;
  font-size: 12px;
  color: var(--cudx-text-muted);
}

.flow-card__desc {
  margin-top: 10px;
  font-size: 13px;
  color: var(--cudx-text-secondary);
  min-height: 40px;
  line-height: 1.5;
}

.flow-card__footer {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
}
</style>
