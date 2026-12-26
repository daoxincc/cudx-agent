<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { CollectionTag, Expand, Fold } from '@element-plus/icons-vue'
import type { AgentAppItem } from '@/api/agentApp'
import type { ModelDefinition } from '@/api/model'

const { t } = useI18n()

defineProps<{
  embedded?: boolean
  sessionPanelVisible: boolean
  workspaceApps: AgentAppItem[]
  selectedAgentAppId: string | null
  chatModels: ModelDefinition[]
  selectedModelId: string | null
}>()

const emit = defineEmits<{
  'toggle-sidebar': []
  'change-app': [appId: string | null]
  'change-model': [modelId: string | null]
  'open-memory': []
}>()
</script>

<template>
  <header class="chat-header" :class="{ 'is-embedded': embedded }">
    <div class="chat-header-left">
      <!-- 收起历史会话 / 展开历史会话 -->
      <el-tooltip
        v-if="embedded"
        :content="sessionPanelVisible ? t('pages.agent.chatCollapseHistory') : t('pages.agent.chatExpandHistory')"
        placement="bottom"
      >
        <el-button
          text
          circle
          :icon="sessionPanelVisible ? Fold : Expand"
          @click="emit('toggle-sidebar')"
        />
      </el-tooltip>
      <!-- 当前对话 / 通用自主 Agent 工作台 -->
      <span>{{ embedded ? t('pages.agent.chatCurrentDialog') : t('pages.agent.chatWorkbenchTitle') }}</span>
    </div>
    <div class="chat-header-right">
      <!-- 通用助手（可切换应用） -->
      <el-select
        v-if="workspaceApps.length > 0"
        :model-value="selectedAgentAppId"
        clearable
        :placeholder="t('pages.agent.chatGeneralApp')"
        style="width: 210px"
        @update:model-value="(val: string | null) => emit('change-app', val)"
      >
        <el-option v-for="app in workspaceApps" :key="app.id" :label="app.name" :value="app.id" />
      </el-select>
      <!-- 选择对话模型 -->
      <el-select
        :model-value="selectedModelId"
        :placeholder="t('pages.agent.chatSelectModel')"
        style="width: 240px"
        @update:model-value="(val: string | null) => emit('change-model', val)"
      >
        <el-option
          v-for="m in chatModels"
          :key="m.id"
          :label="`${m.display_name} [${m.provider_type}]`"
          :value="m.id"
        />
      </el-select>
      <!-- 我的记忆 -->
      <el-button :icon="CollectionTag" @click="emit('open-memory')">{{ t('pages.agent.chatMyMemory') }}</el-button>
    </div>
  </header>
</template>

<style scoped>
.chat-header {
  height: 52px;
  flex-shrink: 0;
  border-bottom: 1px solid var(--cudx-border-light);
  padding: 0 20px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-weight: 600;
  color: var(--cudx-text-heading);
}

.chat-header.is-embedded {
  height: 48px;
  padding: 0 14px;
}

.chat-header-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.chat-header-right {
  display: flex;
  align-items: center;
  gap: 10px;
}
</style>
