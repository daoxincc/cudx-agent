<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Promotion, Refresh } from '@element-plus/icons-vue'
import { workflowApi, type WorkflowDefinition } from '../../../api/workflow'
import { showApiError } from '../../../utils/http'
import CudxPage from '../../../components/CudxPage.vue'
import StartDialog from './StartDialog.vue'

const router = useRouter()
const loading = ref(false)
const definitions = ref<WorkflowDefinition[]>([])
const startDialogRef = ref<InstanceType<typeof StartDialog> | null>(null)

const CATEGORY_LABEL: Record<string, string> = {
  APPROVAL: '业务审批',
  AI_PIPELINE: 'AI 编排',
  HYBRID: '智能混合流'
}

async function loadPublished() {
  loading.value = true
  try {
    definitions.value = await workflowApi.listPublishedDefinitions()
  } catch (err: any) {
    showApiError(err, '加载已发布流程失败')
  } finally {
    loading.value = false
  }
}

function handleStarted() {
  router.push('/workflow/tasks')
}

onMounted(loadPublished)
</script>

<template>
  <CudxPage
    scrollable
    title="发起流程"
    subtitle="选择已发布的企业审批流或 AI 智能编排流程，填写表单后一键提交运行"
  >
    <template #actions>
      <el-button :icon="Refresh" :loading="loading" @click="loadPublished">刷新</el-button>
    </template>

    <div v-loading="loading" class="flow-card-grid">
      <el-card v-for="def in definitions" :key="def.id" shadow="hover" class="flow-card">
        <div class="flow-card__header">
          <div class="flow-card__title">{{ def.flowName }}</div>
          <el-tag size="small" effect="plain">{{ CATEGORY_LABEL[def.category] || def.category }}</el-tag>
        </div>
        <div class="flow-card__code">{{ def.flowCode }} · v{{ def.currentVersion }}</div>
        <div class="flow-card__desc">{{ def.description || '暂无流程描述' }}</div>
        <div class="flow-card__footer">
          <AuthPermission perm="wf:instance:start">
            <el-button type="primary" size="small" :icon="Promotion" @click="startDialogRef?.open(def)">
              立即发起
            </el-button>
          </AuthPermission>
        </div>
      </el-card>
    </div>

    <el-empty v-if="!loading && definitions.length === 0" description="暂无已发布的工作流，请先在「流程设计」中发布流程" />

    <StartDialog ref="startDialogRef" @started="handleStarted" />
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
  color: #0f172a;
}

.flow-card__code {
  margin-top: 6px;
  font-size: 12px;
  color: #64748b;
}

.flow-card__desc {
  margin-top: 10px;
  font-size: 13px;
  color: #475569;
  min-height: 40px;
  line-height: 1.5;
}

.flow-card__footer {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
}
</style>
