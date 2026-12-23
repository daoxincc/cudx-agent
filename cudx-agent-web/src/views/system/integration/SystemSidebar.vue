<script setup lang="ts">
import { computed, shallowRef } from 'vue'
import { Connection, Delete, Edit, Search } from '@element-plus/icons-vue'
import type { IntegrationAuthType, IntegrationSystem } from '../../../api/integration'
import BizDictTag from '../../../components/BizDictTag.vue'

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

const systemKeyword = shallowRef('')

const AUTH_LABEL: Record<IntegrationAuthType, string> = {
  NONE: '无鉴权',
  API_KEY: 'API Key',
  BEARER: 'Bearer',
  BASIC: 'Basic',
  OAUTH2_CLIENT: 'OAuth2'
}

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
      <el-input
        v-model="systemKeyword"
        placeholder="搜索外部系统名称 / 编码"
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
          <strong>全部外部系统</strong>
          <el-tag size="small" effect="plain" type="info">{{ systems.length }}</el-tag>
        </div>
        <div class="system-item__meta">查看所有已登记系统的外部接口</div>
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
            :type="sys.status === 'ENABLED' ? 'success' : 'info'"
            effect="plain"
          >
            {{ sys.endpointCount }} 接口
          </el-tag>
        </div>
        <div class="system-item__code">{{ sys.systemCode }}</div>
        <div class="system-item__tags">
          <el-tag size="small" effect="plain">{{ AUTH_LABEL[sys.authType] || sys.authType }}</el-tag>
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
              测试
            </el-button>
            <el-button size="small" type="primary" link :icon="Edit" @click="emit('edit', sys)">
              编辑
            </el-button>
            <el-button size="small" type="danger" link :icon="Delete" @click="emit('delete', sys)">
              删除
            </el-button>
          </AuthPermission>
        </div>
      </div>

      <el-empty v-if="!loading && filteredSystems.length === 0" description="暂无外部系统" :image-size="56" />
    </div>
  </aside>
</template>

<style scoped>
.system-panel {
  width: 290px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #ffffff;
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
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  cursor: pointer;
  transition: all 0.15s ease;
  background: #ffffff;
}

.system-item:hover {
  border-color: #93c5fd;
  background: #f8fafc;
}

.system-item.is-active {
  border-color: #2563eb;
  background: #eff6ff;
}

.system-item__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.system-item__name {
  font-size: 13.5px;
  color: #0f172a;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.system-item__code {
  font-size: 12px;
  color: #64748b;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  margin-top: 2px;
}

.system-item__meta {
  font-size: 12px;
  color: #64748b;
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
  border-top: 1px dashed #e2e8f0;
}
</style>
