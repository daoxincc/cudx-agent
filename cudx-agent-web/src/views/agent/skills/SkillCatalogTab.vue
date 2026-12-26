<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ChatDotRound, Clock, Cpu, Grid, Key, List, Search, View } from '@element-plus/icons-vue'
import type { SkillSummary } from '@/api/skills'
import { formatDateTime } from '@/utils/date'
import AuthPermission from '@/components/AuthPermission.vue'
import CudxTable from '@/components/CudxTable.vue'

const props = defineProps<{
  skills: SkillSummary[]
  loading: boolean
}>()

const emit = defineEmits<{
  'view-detail': [name: string]
  'use-in-chat': [name: string]
  'go-grant': []
}>()

const { t } = useI18n()
const keyword = shallowRef('')
const sortBy = shallowRef<'name' | 'updated'>('name')
const viewMode = shallowRef<'card' | 'table'>('card')
const pageNum = shallowRef(1)
const pageSize = shallowRef(12)

const filteredSkills = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const base = kw
    ? props.skills.filter(
        (s) =>
          s.name.toLowerCase().includes(kw) ||
          (s.description && s.description.toLowerCase().includes(kw))
      )
    : props.skills
  return [...base].sort((a, b) => {
    if (sortBy.value === 'updated') {
      return (b.updateTime || 0) - (a.updateTime || 0) || a.name.localeCompare(b.name)
    }
    return a.name.localeCompare(b.name)
  })
})

const pagedSkills = computed(() => {
  const start = (pageNum.value - 1) * pageSize.value
  return filteredSkills.value.slice(start, start + pageSize.value)
})

const pageSizes = computed(() => (viewMode.value === 'card' ? [12, 24, 48] : [10, 20, 50, 100]))

watch([keyword, sortBy], () => {
  pageNum.value = 1
})

watch(viewMode, (mode) => {
  pageNum.value = 1
  pageSize.value = mode === 'card' ? 12 : 10
})

watch(
  () => filteredSkills.value.length,
  (total) => {
    const maxPage = Math.max(1, Math.ceil(total / pageSize.value))
    if (pageNum.value > maxPage) {
      pageNum.value = maxPage
    }
  }
)

function handleReset() {
  keyword.value = ''
  sortBy.value = 'name'
  pageNum.value = 1
}

function formatSkillTime(ts?: number | null): string {
  if (!ts) return ''
  return formatDateTime(ts)
}
</script>

<template>
  <div class="skill-catalog">
    <div class="skill-search-bar">
      <div class="skill-search-fields">
        <!-- 搜索技能名称或能力描述 -->
        <el-input
          v-model="keyword"
          :placeholder="t('agent.skills.searchPlaceholder')"
          :prefix-icon="Search"
          clearable
          style="width: 280px"
        />
        <el-select v-model="sortBy" style="width: 150px">
          <!-- 按名称排序 -->
          <el-option value="name" :label="t('agent.skills.sortByName')" />
          <!-- 按最近更新排序 -->
          <el-option value="updated" :label="t('agent.skills.sortByUpdated')" />
        </el-select>
        <!-- 重置 -->
        <el-button v-if="keyword || sortBy !== 'name'" @click="handleReset">{{ t('common.reset') }}</el-button>
      </div>

      <div class="skill-search-right">
        <!-- 共 {count} 项技能 -->
        <span class="skill-count-hint">{{ t('agent.skills.totalCount', { count: filteredSkills.length }) }}</span>
        <el-radio-group v-model="viewMode" size="small">
          <el-radio-button value="card">
            <!-- 卡片 -->
            <span class="view-toggle-item"><el-icon><Grid /></el-icon>{{ t('agent.skills.viewCard') }}</span>
          </el-radio-button>
          <el-radio-button value="table">
            <!-- 列表 -->
            <span class="view-toggle-item"><el-icon><List /></el-icon>{{ t('agent.skills.viewTable') }}</span>
          </el-radio-button>
        </el-radio-group>
      </div>
    </div>

    <template v-if="viewMode === 'card'">
      <div v-loading="loading" class="skill-card-scroll">
        <div v-if="pagedSkills.length > 0" class="skill-card-grid">
          <article v-for="skill in pagedSkills" :key="skill.name" class="skill-card">
            <div class="skill-card__head">
              <div class="skill-card__icon">
                <el-icon><Cpu /></el-icon>
              </div>
              <div class="skill-card__title-wrap">
                <h4 class="skill-card__name" :title="skill.name">{{ skill.name }}</h4>
                <div v-if="skill.updateTime" class="skill-card__time">
                  <el-icon><Clock /></el-icon>
                  <span>{{ formatSkillTime(skill.updateTime) }}</span>
                </div>
              </div>
            </div>

            <!-- 暂无能力描述 -->
            <p class="skill-card__desc" :title="skill.description || t('agent.skills.noDescTitle')">
              <!-- 暂无能力描述，点击「查看规范」阅读详细使用说明。 -->
              {{ skill.description || t('agent.skills.noDescFallback') }}
            </p>

            <div class="skill-card__footer">
              <el-button
                size="small"
                type="primary"
                link
                :icon="View"
                @click="emit('view-detail', skill.name)"
              >
                <!-- 查看规范 -->
                {{ t('agent.skills.viewSpec') }}
              </el-button>
              <el-button
                size="small"
                type="success"
                link
                :icon="ChatDotRound"
                @click="emit('use-in-chat', skill.name)"
              >
                <!-- 对话中使用 -->
                {{ t('agent.skills.useInChatShort') }}
              </el-button>
            </div>
          </article>
        </div>

        <div v-else-if="!loading" class="skill-empty-wrap">
          <!-- 未找到匹配的已授权技能 / 当前账号所属角色暂未获授权任何技能，请联系管理员赋权 -->
          <el-empty
            :description="
              keyword.trim()
                ? t('agent.skills.emptySearch')
                : t('agent.skills.emptyUnauthorized')
            "
            :image-size="72"
          >
            <!-- 清空搜索条件 -->
            <el-button v-if="keyword.trim()" @click="handleReset">{{ t('agent.skills.clearSearch') }}</el-button>
            <AuthPermission v-else :perm="['menu:system:roles', 'sys:skill:grant']">
              <!-- 前往角色授权 -->
              <el-button type="primary" :icon="Key" @click="emit('go-grant')">{{ t('agent.skills.goGrant') }}</el-button>
            </AuthPermission>
          </el-empty>
        </div>
      </div>

      <div v-if="filteredSkills.length > 0" class="skill-pagination">
        <el-pagination
          v-model:current-page="pageNum"
          v-model:page-size="pageSize"
          :total="filteredSkills.length"
          :page-sizes="pageSizes"
          background
          layout="total, sizes, prev, pager, next, jumper"
        />
      </div>
    </template>

    <div v-else class="skill-table-wrap">
      <CudxTable
        :data="pagedSkills"
        :loading="loading"
        :total="filteredSkills.length"
        v-model:page-num="pageNum"
        v-model:page-size="pageSize"
        :page-sizes="pageSizes"
        :show-search-actions="false"
        row-key="name"
      >
        <!-- 技能名称 -->
        <el-table-column prop="name" :label="t('agent.skills.colSkillName')" width="240" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="skill-name-mono">{{ row.name }}</span>
          </template>
        </el-table-column>
        <!-- 能力描述 -->
        <el-table-column prop="description" :label="t('agent.skills.colDescription')" min-width="280" show-overflow-tooltip />
        <!-- 最近更新 -->
        <el-table-column :label="t('agent.skills.colLastUpdated')" width="170">
          <template #default="{ row }">{{ formatSkillTime(row.updateTime) || '-' }}</template>
        </el-table-column>
        <!-- 操作 -->
        <el-table-column :label="t('common.actions')" width="210" fixed="right">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              link
              :icon="View"
              @click="emit('view-detail', row.name)"
            >
              <!-- 查看规范 -->
              {{ t('agent.skills.viewSpec') }}
            </el-button>
            <el-button
              size="small"
              type="success"
              link
              :icon="ChatDotRound"
              @click="emit('use-in-chat', row.name)"
            >
              <!-- 对话中使用 -->
              {{ t('agent.skills.useInChatShort') }}
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <!-- 未找到匹配的已授权技能 / 当前账号所属角色暂未获授权任何技能，请联系管理员赋权 -->
          <el-empty
            :description="
              keyword.trim()
                ? t('agent.skills.emptySearch')
                : t('agent.skills.emptyUnauthorized')
            "
            :image-size="68"
          />
        </template>
      </CudxTable>
    </div>
  </div>
</template>

<style scoped>
.skill-catalog {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.skill-search-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
  padding: 12px 14px;
  background: var(--cudx-bg-subtle);
  border: 1px solid var(--cudx-border-color);
  border-radius: 6px;
  flex-shrink: 0;
}

.skill-search-fields {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.skill-search-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.skill-count-hint {
  font-size: 12.5px;
  color: var(--cudx-text-muted);
}

.view-toggle-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.skill-card-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding-right: 4px;
}

.skill-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 14px;
}

.skill-card {
  display: flex;
  flex-direction: column;
  padding: 16px;
  border-radius: 10px;
  border: 1px solid var(--cudx-border-color);
  background: var(--cudx-bg-surface);
  transition: border-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease;
}

.skill-card:hover {
  border-color: var(--cudx-accent-border);
  box-shadow: 0 4px 12px rgba(37, 99, 235, 0.08);
  transform: translateY(-1px);
}

.skill-card__head {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}

.skill-card__icon {
  width: 36px;
  height: 36px;
  border-radius: 8px;
  background: var(--cudx-accent-bg);
  color: #2563eb;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
  flex-shrink: 0;
}

.skill-card__title-wrap {
  flex: 1;
  min-width: 0;
}

.skill-card__name {
  margin: 0;
  font-size: 14.5px;
  font-weight: 600;
  color: var(--cudx-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.skill-card__time {
  margin-top: 3px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  color: var(--cudx-text-placeholder);
}

.skill-card__desc {
  margin: 10px 0 12px;
  flex: 1;
  font-size: 13px;
  line-height: 1.55;
  color: var(--cudx-text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
  word-break: break-word;
}

.skill-card__footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding-top: 10px;
  border-top: 1px solid #f1f5f9;
}

.skill-empty-wrap {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.skill-pagination {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
  flex-shrink: 0;
}

.skill-table-wrap {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.skill-name-mono {
  font-weight: 600;
  color: var(--cudx-text-primary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
</style>
