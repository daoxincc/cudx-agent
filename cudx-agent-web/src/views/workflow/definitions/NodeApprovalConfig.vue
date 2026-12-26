<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { WorkflowNodeType } from '@/api/workflow'
import BizDictRadio from '@/components/BizDictRadio.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizParticipantSelector, {
  type FormUserFieldOption,
  type ParticipantType
} from '@/components/BizParticipantSelector.vue'

export interface RejectCandidateNode {
  id: string
  nodeType: WorkflowNodeType
  label: string
}

defineProps<{
  config: Record<string, any>
  allowedParticipantTypes: ParticipantType[]
  formUserFields: FormUserFieldOption[]
  rejectCandidateNodes: RejectCandidateNode[]
}>()

const { t } = useI18n()
</script>

<template>
  <!-- 审批方式 -->
  <el-form-item :label="t('workflow.nodeConfig.approval.modeLabel')">
    <BizDictRadio v-model="config.approvalMode" code="wf_approval_mode" />
  </el-form-item>
  <!-- 会签通过比例（%，默认 100 全票通过） -->
  <el-form-item v-if="config.approvalMode === 'ALL'" :label="t('workflow.nodeConfig.approval.passRatioLabel')">
    <el-input-number v-model="config.passRatio" :min="1" :max="100" />
  </el-form-item>
  <!-- 审批对象（人员 / 角色 / 组织 / 发起人 / 表单人员可并列） -->
  <el-form-item :label="t('workflow.nodeConfig.approval.assigneesLabel')">
    <!-- 选择审批对象（人员 / 角色 / 组织 / 发起人 / 表单人员） / 点击选择审批人、角色、组织、发起人相关或表单人员 -->
    <BizParticipantSelector
      v-model="config.assignees"
      :allowed-types="allowedParticipantTypes"
      :form-user-fields="formUserFields"
      :title="t('workflow.nodeConfig.approval.assigneesTitle')"
      :placeholder="t('workflow.nodeConfig.approval.assigneesPlaceholder')"
    />
  </el-form-item>
  <!-- 驳回策略 -->
  <el-form-item :label="t('workflow.nodeConfig.approval.rejectStrategyLabel')">
    <BizDictSelect
      v-model="config.rejectStrategy"
      code="wf_reject_strategy"
      :clearable="false"
    />
  </el-form-item>
  <!-- 指定驳回目标节点（仅限上游节点） -->
  <el-form-item
    v-if="config.rejectStrategy === 'SPECIFIC'"
    :label="t('workflow.nodeConfig.approval.rejectTargetLabel')"
  >
    <!-- 请选择上游驳回目标节点 / 请先在画布中连接上游节点 -->
    <el-select
      v-model="config.rejectTargetNodeId"
      :placeholder="t('workflow.nodeConfig.approval.rejectTargetPlaceholder')"
      :no-data-text="t('workflow.nodeConfig.approval.noUpstreamNodes')"
      style="width: 100%"
    >
      <el-option
        v-for="item in rejectCandidateNodes"
        :key="item.id"
        :label="item.label"
        :value="item.id"
      />
    </el-select>
  </el-form-item>
  <!-- 允许驳回范围（仅限上游节点，留空表示不限） -->
  <el-form-item
    v-if="config.rejectStrategy === 'USER_SELECT'"
    :label="t('workflow.nodeConfig.approval.rejectSelectableLabel')"
  >
    <!-- 不限（默认允许驳回至全部已走过的上游节点） / 请先在画布中连接上游节点 -->
    <el-select
      v-model="config.rejectSelectableNodeIds"
      multiple
      clearable
      collapse-tags
      collapse-tags-tooltip
      :placeholder="t('workflow.nodeConfig.approval.rejectSelectablePlaceholder')"
      :no-data-text="t('workflow.nodeConfig.approval.noUpstreamNodes')"
      style="width: 100%"
    >
      <el-option
        v-for="item in rejectCandidateNodes"
        :key="item.id"
        :label="item.label"
        :value="item.id"
      />
    </el-select>
  </el-form-item>
  <!-- 超时时长（小时，0 表示不限） -->
  <el-form-item :label="t('workflow.nodeConfig.approval.timeoutHoursLabel')">
    <el-input-number v-model="config.timeoutHours" :min="0" :max="720" />
  </el-form-item>
  <!-- 超时自动动作 -->
  <el-form-item v-if="config.timeoutHours > 0" :label="t('workflow.nodeConfig.approval.timeoutActionLabel')">
    <el-select v-model="config.timeoutAction" style="width: 100%">
      <!-- 发送催办站内信 -->
      <el-option :label="t('workflow.nodeConfig.approval.timeoutRemind')" value="REMIND" />
      <!-- 超时自动通过 -->
      <el-option :label="t('workflow.nodeConfig.approval.timeoutAutoApprove')" value="AUTO_APPROVE" />
      <!-- 超时自动驳回 -->
      <el-option :label="t('workflow.nodeConfig.approval.timeoutAutoReject')" value="AUTO_REJECT" />
    </el-select>
  </el-form-item>
</template>
