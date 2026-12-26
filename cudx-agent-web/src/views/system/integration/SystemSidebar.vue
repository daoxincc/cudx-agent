<script setup lang="ts">
import { computed, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { Connection, Delete, Edit, Search } from '@element-plus/icons-vue'
import type { IntegrationSystem } from '@/api/integration'
import { useDict } from '@/composables/useDict'
import BizDictTag from '@/components/BizDictTag.vue'

const props = defineProps<{
  systems: IntegrationSystem[]
  loading: boolean
  selectedSystemId: string
  testingSystemId: string | null
}>()

const emit = defineEmits<{
  select: [systemId: string]
  test: [system: IntegrationSystem]
  edit: [system: IntegrationSystem]
  delete: [system: IntegrationSystem]
}>()

const { t } = useI18n()
const { getTagType } = useDict('integration_status')
const systemKeyword = shallowRef('')

const filteredSystems = computed(() => {
  const kw = systemKeyword.value.trim().toLowerCase()
  if (!kw) return props.systems
  return props.systems.filter(
    (s) =>
      s.systemName.toLowerCase().includes(kw) ||
      s.systemCode.toLowerCase().includes(kw) ||
      s.baseUrl.toLowerCase().includes(kw)
  )
})
</script>

<template>
  <aside class="system-panel">
    <div class="system-panel__header">
      <!-- 搜索外部系统名称 / 编码 -->
      <el-input
        v-model="systemKeyword"
        :placeholder="t('system.integration.searchSystemPlaceholder')"
        :prefix-icon="Search"
        clearable
        size="small"
      />
    </div>

    <div v-loading="loading" class="system-list">
      <div
        class="system-item"
        :class="{ 'is-active': selectedSystemId === '' }"
        @click="emit('select', '')"
      >
        <div class="system-item__top">
          <!-- 全部外部系统 -->
          <strong>{{ t('system.integration.allSystems') }}</strong>
          <el-tag size="small" effect="plain" type="info">{{ systems.length }}</el-tag>
        </div>
        <!-- 查看所有已登记系统的外部接口 -->
        <div class="system-item__meta">{{ t('system.integration.allSystemsMeta') }}</div>
      </div>

      <div
        v-for="sys in filteredSystems"
        :key="sys.id"
        class="system-item"
        :class="{ 'is-active': selectedSystemId === sys.id }"
        @click="emit('select', sys.id)"
      >
        <div class="system-item__top">
          <strong class="system-item__name">{{ sys.systemName }}</strong>
          <el-tag
            size="small"
            :type="getTagType('integration_status', sys.status) || 'info'"
            effect="plain"
          >
            <!-- {count} 接口 -->
            {{ t('system.integration.endpointCount', { count: sys.endpointCount }) }}
          </el-tag>
        </div>
        <div class="system-item__code">{{ sys.systemCode }}</div>
        <div class="system-item__tags">
          <BizDictTag code="integration_auth_type" :value="sys.authType" effect="plain" />
          <BizDictTag code="integration_protocol" :value="sys.defaultProtocol" effect="plain" />
        </div>
        <div class="system-item__actions" @click.stop>
          <AuthPermission perm="integration:system:manage">
            <el-button
              size="small"
              type="primary"
              link
              :icon="Connection"
              :loading="testingSystemId === sys.id"
              @click="emit('test', sys)"
            >
              <!-- 测试 -->
              {{ t('system.integration.test') }}
            </el-button>
            <el-button size="small" type="primary" link :icon="Edit" @click="emit('edit', sys)">
              <!-- 编辑 -->
              {{ t('common.edit') }}
            </el-button>
            <el-button size="small" type="danger" link :icon="Delete" @click="emit('delete', sys)">
              <!-- 删除 -->
              {{ t('common.delete') }}
            </el-button>
          </AuthPermission>
        </div>
      </div>

      <!-- 暂无外部系统 -->
      <el-empty v-if="!loading && filteredSystems.length === 0" :description="t('system.integration.emptySystems')" :image-size="56" />
    </div>
  </aside>
</template>

<style scoped>
.system-panel {
  width: 290px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--cudx-border-color);
  border-radius: 10px;
  background: var(--cudx-bg-surface);
  overflow: hidden;
}

.system-panel__header {
  padding: 12px;
  border-bottom: 1px solid #f1f5f9;
}

.system-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.system-item {
  padding: 10px 12px;
  border: 1px solid var(--cudx-border-color);
  border-radius: 8px;
  cursor: pointer;
  transition: all 0.15s ease;
  background: var(--cudx-bg-surface);
}

.system-item:hover {
  border-color: var(--cudx-accent-border);
  background: var(--cudx-bg-subtle);
}

.system-item.is-active {
  border-color: #2563eb;
  background: var(--cudx-accent-bg);
}

.system-item__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.system-item__name {
  font-size: 13.5px;
  color: var(--cudx-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.system-item__code {
  font-size: 12px;
  color: var(--cudx-text-muted);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  margin-top: 2px;
}

.system-item__meta {
  font-size: 12px;
  color: var(--cudx-text-muted);
  margin-top: 4px;
}

.system-item__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
}

.system-item__actions {
  display: flex;
  gap: 8px;
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px dashed var(--cudx-border-color);
}
</style>
