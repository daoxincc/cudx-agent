<script setup lang="ts">
import { Avatar } from '@element-plus/icons-vue'
import type { ParticipantItem, StarterRuleType } from './types'

const props = defineProps<{
  draftList: ParticipantItem[]
}>()

const deptLeaderEscalate = defineModel<boolean>('deptLeaderEscalate', { required: true })
const upperLeaderLevel = defineModel<number>('upperLeaderLevel', { required: true })
const upperLeaderEscalate = defineModel<boolean>('upperLeaderEscalate', { required: true })

const emit = defineEmits<{
  toggle: [ruleType: StarterRuleType]
  'sync-dept-escalate': [val: boolean]
  'sync-upper-escalate': [val: boolean]
}>()

function isSelected(ruleType: StarterRuleType, level?: number): boolean {
  if (ruleType === 'UPPER_LEADER') {
    const lv = level ?? upperLeaderLevel.value
    return props.draftList.some(
      (i) => i.type === 'STARTER' && i.id === 'UPPER_LEADER' && (i.extra?.level || 1) === lv
    )
  }
  return props.draftList.some((i) => i.type === 'STARTER' && i.id === ruleType)
}
</script>

<template>
  <div class="tab-scroll-list starter-rule-list">
    <div
      class="starter-card"
      :class="{ 'is-checked': isSelected('SELF') }"
      @click="emit('toggle', 'SELF')"
    >
      <div class="starter-card__top">
        <el-checkbox
          :model-value="isSelected('SELF')"
          @click.stop
          @change="emit('toggle', 'SELF')"
        />
        <el-icon class="pick-icon--starter"><Avatar /></el-icon>
        <span class="starter-card__title">发起人本人</span>
      </div>
      <div class="starter-card__desc">将当前流程提交人作为参与对象，常用于确认、销假或抄送本人</div>
    </div>

    <div
      class="starter-card"
      :class="{ 'is-checked': isSelected('DEPT_LEADER') }"
      @click="emit('toggle', 'DEPT_LEADER')"
    >
      <div class="starter-card__top">
        <el-checkbox
          :model-value="isSelected('DEPT_LEADER')"
          @click.stop
          @change="emit('toggle', 'DEPT_LEADER')"
        />
        <el-icon class="pick-icon--starter"><Avatar /></el-icon>
        <span class="starter-card__title">发起人所属部门负责人</span>
      </div>
      <div class="starter-card__desc">按发起人所在组织的负责人实时解析（优先发起组织，其次主岗组织）</div>
      <div class="starter-card__opts" @click.stop>
        <el-checkbox
          v-model="deptLeaderEscalate"
          size="small"
          @change="(val: string | number | boolean) => emit('sync-dept-escalate', Boolean(val))"
        >
          负责人为发起人本人时向上顺延
        </el-checkbox>
      </div>
    </div>

    <div
      class="starter-card"
      :class="{ 'is-checked': isSelected('UPPER_LEADER', upperLeaderLevel) }"
    >
      <div class="starter-card__top">
        <el-icon class="pick-icon--starter"><Avatar /></el-icon>
        <span class="starter-card__title">发起人上级部门负责人</span>
        <el-button
          size="small"
          :type="isSelected('UPPER_LEADER', upperLeaderLevel) ? 'danger' : 'primary'"
          plain
          style="margin-left: auto"
          @click="emit('toggle', 'UPPER_LEADER')"
        >
          {{
            isSelected('UPPER_LEADER', upperLeaderLevel)
              ? `移除第 ${upperLeaderLevel} 级`
              : `添加第 ${upperLeaderLevel} 级`
          }}
        </el-button>
      </div>
      <div class="starter-card__desc">沿组织树向上查找第 N 级父级部门负责人（可叠加添加多个层级）</div>
      <div class="starter-card__opts">
        <span class="starter-opt-label">向上级数：</span>
        <el-input-number v-model="upperLeaderLevel" :min="1" :max="5" size="small" style="width: 96px" />
        <el-checkbox
          v-model="upperLeaderEscalate"
          size="small"
          @change="(val: string | number | boolean) => emit('sync-upper-escalate', Boolean(val))"
        >
          负责人为发起人本人时向上顺延
        </el-checkbox>
      </div>
    </div>

    <div
      class="starter-card"
      :class="{ 'is-checked': isSelected('DEPT_MEMBERS') }"
      @click="emit('toggle', 'DEPT_MEMBERS')"
    >
      <div class="starter-card__top">
        <el-checkbox
          :model-value="isSelected('DEPT_MEMBERS')"
          @click.stop
          @change="emit('toggle', 'DEPT_MEMBERS')"
        />
        <el-icon class="pick-icon--starter"><Avatar /></el-icon>
        <span class="starter-card__title">发起人同部门成员</span>
      </div>
      <div class="starter-card__desc">实时展开与发起人同属一个组织机构的全部在职成员</div>
    </div>
  </div>
</template>

<style scoped>
.tab-scroll-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px 10px;
}

.starter-rule-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.starter-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  background: #ffffff;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.starter-card:hover {
  border-color: #93c5fd;
  background: #f8fafc;
}

.starter-card.is-checked {
  border-color: #3b82f6;
  background: #eff6ff;
}

.starter-card__top {
  display: flex;
  align-items: center;
  gap: 8px;
}

.starter-card__title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.starter-card__desc {
  margin-top: 4px;
  font-size: 11.5px;
  color: #64748b;
  line-height: 1.45;
}

.starter-card__opts {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed #e2e8f0;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.starter-opt-label {
  font-size: 12px;
  color: #475569;
}

.pick-icon--starter {
  flex-shrink: 0;
  color: #e11d48;
}
</style>
