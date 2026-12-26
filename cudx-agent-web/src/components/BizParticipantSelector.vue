<script setup lang="ts">
import { computed, ref } from 'vue'
import { Avatar, Document, OfficeBuilding, Plus, User, UserFilled } from '@element-plus/icons-vue'
import { i18n } from '@/locales'
import ParticipantPickerDialog from './participant-selector/ParticipantPickerDialog.vue'
import {
  formatParticipantLabel,
  participantItemKey,
  participantTagType,
  type FormUserFieldOption,
  type OrgResolveMode,
  type ParticipantItem,
  type ParticipantType,
  type StarterRuleType
} from './participant-selector/types'

export type {
  ParticipantType,
  OrgResolveMode,
  StarterRuleType,
  FormUserFieldOption,
  ParticipantItem
}

defineOptions({
  name: 'BizParticipantSelector'
})

const props = withDefaults(
  defineProps<{
    modelValue?: ParticipantItem[]
    allowedTypes?: ParticipantType[]
    enableOrgLeaderMode?: boolean
    formUserFields?: FormUserFieldOption[]
    title?: string
    placeholder?: string
    disabled?: boolean
    maxCount?: number
  }>(),
  {
    modelValue: () => [],
    allowedTypes: () => ['USER', 'ROLE', 'ORG'],
    enableOrgLeaderMode: true,
    formUserFields: () => [],
    title: '',
    placeholder: '',
    disabled: false,
    maxCount: 0
  }
)

const t = i18n.global.t

// 选择参与对象（人员 / 角色 / 组织）
const resolvedTitle = computed(() => props.title || t('components.participantSelector.defaultTitle'))
const resolvedPlaceholder = computed(
  // 点击选择人员、角色或组织机构
  () => props.placeholder || t('components.participantSelector.defaultPlaceholder')
)

const emit = defineEmits<{
  'update:modelValue': [value: ParticipantItem[]]
  change: [value: ParticipantItem[]]
}>()

const pickerDialogRef = ref<InstanceType<typeof ParticipantPickerDialog> | null>(null)

const safeValue = computed<ParticipantItem[]>(() =>
  Array.isArray(props.modelValue) ? props.modelValue : []
)

function openDialog() {
  if (props.disabled) return
  void pickerDialogRef.value?.open(safeValue.value)
}

function removeInlineItem(target: ParticipantItem) {
  if (props.disabled) return
  const key = participantItemKey(target)
  const next = safeValue.value.filter((i) => participantItemKey(i) !== key)
  emit('update:modelValue', next)
  emit('change', next)
}

function handleConfirm(next: ParticipantItem[]) {
  emit('update:modelValue', next)
  emit('change', next)
}
</script>

<template>
  <div class="biz-participant-selector" :class="{ 'is-disabled': disabled }">
    <div class="selector-box" @click="openDialog">
      <div v-if="safeValue.length > 0" class="selector-tags" @click.stop>
        <el-tag
          v-for="item in safeValue"
          :key="participantItemKey(item)"
          :type="participantTagType(item.type)"
          size="small"
          effect="light"
          :closable="!disabled"
          @close="removeInlineItem(item)"
        >
          <span class="tag-inner">
            <el-icon :size="12">
              <User v-if="item.type === 'USER'" />
              <UserFilled v-else-if="item.type === 'ROLE'" />
              <OfficeBuilding v-else-if="item.type === 'ORG'" />
              <Avatar v-else-if="item.type === 'STARTER'" />
              <Document v-else />
            </el-icon>
            <span>{{ formatParticipantLabel(item) }}</span>
          </span>
        </el-tag>
      </div>
      <div v-else class="selector-placeholder">{{ resolvedPlaceholder }}</div>

      <div v-if="!disabled" class="selector-footer" @click.stop>
        <!-- 已选 {count} 项 -->
        <span class="selector-count">{{
          t('components.participantSelector.selectedCount', { count: safeValue.length })
        }}</span>
        <el-button type="primary" link size="small" :icon="Plus" @click="openDialog">
          <!-- 选择参与对象 -->
          {{ t('components.participantSelector.selectAction') }}
        </el-button>
      </div>
    </div>

    <ParticipantPickerDialog
      ref="pickerDialogRef"
      :title="resolvedTitle"
      :allowed-types="allowedTypes"
      :enable-org-leader-mode="enableOrgLeaderMode"
      :form-user-fields="formUserFields"
      :max-count="maxCount"
      @confirm="handleConfirm"
    />
  </div>
</template>

<style scoped>
.biz-participant-selector {
  width: 100%;
}

.selector-box {
  border: 1px solid #dcdfe6;
  border-radius: 6px;
  background: var(--cudx-bg-surface);
  padding: 8px 10px;
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.selector-box:hover {
  border-color: #3b82f6;
}

.biz-participant-selector.is-disabled .selector-box {
  background: var(--cudx-bg-muted);
  cursor: not-allowed;
}

.selector-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 6px;
}

.tag-inner {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.selector-placeholder {
  font-size: 12px;
  color: var(--cudx-text-placeholder);
  padding: 2px 0 6px;
}

.selector-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-top: 1px dashed var(--cudx-border-color);
  padding-top: 6px;
}

.selector-count {
  font-size: 11.5px;
  color: var(--cudx-text-muted);
}
</style>
