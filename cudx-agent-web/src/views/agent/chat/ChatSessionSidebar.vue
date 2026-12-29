<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { AgentAppItem } from '@/api/agentApp'
import type { ChatSession } from '@/api/chat'

const { t } = useI18n()

const props = defineProps<{
  sessions: ChatSession[]
  currentSessionId: string | null
  workspaceApps?: AgentAppItem[]
  embedded?: boolean
}>()

const appNameMap = computed(() => {
  const map = new Map<string, string>()
  for (const app of props.workspaceApps || []) {
    map.set(app.id, app.name)
  }
  return map
})

function resolveSessionAgentName(session: ChatSession): string | null {
  if (!session.agent_app_id) return null
  return appNameMap.value.get(session.agent_app_id) || null
}

const emit = defineEmits<{
  create: []
  select: [sessionId: string]
  action: [command: 'pin' | 'rename' | 'delete', session: ChatSession]
}>()
</script>

<template>
  <aside class="session-panel" :class="{ 'is-embedded': embedded }">
    <!-- 新建对话 -->
    <el-button type="primary" class="new-session-btn" @click="emit('create')">+ {{ t('pages.agent.chatNewSession') }}</el-button>
    <div
      v-for="s in sessions"
      :key="s.id"
      class="session-item"
      :class="{ active: s.id === currentSessionId, pinned: s.is_pinned }"
      @click="emit('select', s.id)"
    >
      <div class="session-main">
        <span class="session-title" :title="s.title">
          <!-- 已置顶 -->
          <span v-if="s.is_pinned" class="pin-mark" :title="t('pages.agent.chatPinnedMark')">📌</span>
          {{ s.title }}
        </span>
        <span
          v-if="resolveSessionAgentName(s)"
          class="session-agent-badge"
          :title="resolveSessionAgentName(s) || ''"
        >
          {{ resolveSessionAgentName(s) }}
        </span>
      </div>
      <el-dropdown trigger="click" @command="(cmd: 'pin' | 'rename' | 'delete') => emit('action', cmd, s)">
        <span class="session-more" @click.stop>⋯</span>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="pin">
              <!-- 取消置顶 / 置顶会话 -->
              {{ s.is_pinned ? t('pages.agent.chatUnpinSession') : t('pages.agent.chatPinSession') }}
            </el-dropdown-item>
            <!-- 重命名 -->
            <el-dropdown-item command="rename">{{ t('pages.agent.chatRenameSession') }}</el-dropdown-item>
            <el-dropdown-item command="delete" divided style="color: #ef4444">
              <!-- 删除会话 -->
              {{ t('pages.agent.chatDeleteSession') }}
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
  </aside>
</template>

<style scoped>
.session-panel {
  width: 256px;
  height: 100%;
  max-height: 100%;
  border-right: 1px solid var(--cudx-border-light);
  padding: 12px;
  overflow-y: auto;
  flex-shrink: 0;
}

.session-panel.is-embedded {
  width: 224px;
}

.new-session-btn {
  width: 100%;
  margin-bottom: 12px;
}

.session-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 9px 10px;
  border-radius: 8px;
  cursor: pointer;
  margin-bottom: 6px;
  font-size: 14px;
}

.session-item:hover {
  background: var(--cudx-bg-muted);
}

.session-item.pinned {
  background: var(--cudx-bg-subtle);
}

.session-item.active {
  background: var(--cudx-accent-bg-hover);
  color: var(--el-color-primary);
  font-weight: 500;
}

.session-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.session-title {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.session-agent-badge {
  align-self: flex-start;
  max-width: 100%;
  font-size: 11px;
  line-height: 1.3;
  padding: 1px 6px;
  border-radius: 4px;
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.pin-mark {
  margin-right: 4px;
  font-size: 12px;
}

.session-more {
  flex-shrink: 0;
  width: 22px;
  height: 22px;
  line-height: 20px;
  text-align: center;
  border-radius: 4px;
  color: var(--cudx-text-muted);
  opacity: 0.45;
  transition: opacity 0.15s, background 0.15s;
}

.session-item:hover .session-more,
.session-item.active .session-more {
  opacity: 1;
}

.session-more:hover {
  background: rgba(0, 0, 0, 0.08);
  color: var(--cudx-text-primary);
}
</style>
