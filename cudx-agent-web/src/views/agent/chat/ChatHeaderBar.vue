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
      <span>{{ embedded ? t('pages.agent.chatCurrentDialog') : t('pages.agent.chatWorkbenchTitle') }}</span>
    </div>
    <div class="chat-header-right">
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
