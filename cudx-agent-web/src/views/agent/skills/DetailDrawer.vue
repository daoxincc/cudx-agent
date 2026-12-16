<script setup lang="ts">
import { ref } from 'vue'
import CudxDrawer from '../../../components/CudxDrawer.vue'
import { skillsApi, type SkillDetail } from '../../../api/skills'
import { showApiError } from '../../../utils/http'

const visible = ref(false)
const loading = ref(false)
const detail = ref<SkillDetail | null>(null)

async function open(name: string) {
  visible.value = true
  loading.value = true
  detail.value = null
  try {
    detail.value = await skillsApi.getSkillDetail(name)
  } catch (err: any) {
    showApiError(err, '读取技能详情失败')
  } finally {
    loading.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDrawer
    v-model="visible"
    :title="detail ? `技能详情: ${detail.name}` : '技能详情'"
    size="50%"
  >
    <div v-if="loading" style="color: #64748b">正在加载技能规范...</div>
    <template v-else-if="detail">
      <div v-if="detail.resourceFiles.length > 0" style="margin-bottom: 12px">
        <strong>附带资源文件：</strong>
        <span v-for="f in detail.resourceFiles" :key="f" class="score-pill" style="margin-right: 6px">{{ f }}</span>
      </div>
      <pre class="skill-md-preview">{{ detail.skillMdContent }}</pre>
    </template>
    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </CudxDrawer>
</template>

<style scoped>
.score-pill {
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 11.5px;
  background: #f1f5f9;
  color: #475569;
}

.skill-md-preview {
  margin: 0;
  padding: 14px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 13px;
  line-height: 1.65;
  color: #1e293b;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
</style>
