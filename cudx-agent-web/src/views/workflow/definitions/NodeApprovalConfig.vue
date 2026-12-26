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
  <el-form-item :label="t('workflow.nodeConfig.approval.modeLabel')">
    <BizDictRadio v-model="config.approvalMode" code="wf_approval_mode" />
  </el-form-item>
  <el-form-item v-if="config.approvalMode === 'ALL'" :label="t('workflow.nodeConfig.approval.passRatioLabel')">
    <el-input-number v-model="config.passRatio" :min="1" :max="100" />
  </el-form-item>
  <el-form-item :label="t('workflow.nodeConfig.approval.assigneesLabel')">
    <BizParticipantSelector
      v-model="config.assignees"
      :allowed-types="allowedParticipantTypes"
      :form-user-fields="formUserFields"
      :title="t('workflow.nodeConfig.approval.assigneesTitle')"
      :placeholder="t('workflow.nodeConfig.approval.assigneesPlaceholder')"
    />
  </el-form-item>
  <el-form-item :label="t('workflow.nodeConfig.approval.rejectStrategyLabel')">
    <BizDictSelect
      v-model="config.rejectStrategy"
      code="wf_reject_strategy"
      :clearable="false"
    />
  </el-form-item>
  <el-form-item
    v-if="config.rejectStrategy === 'SPECIFIC'"
    :label="t('workflow.nodeConfig.approval.rejectTargetLabel')"
  >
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
  <el-form-item
    v-if="config.rejectStrategy === 'USER_SELECT'"
    :label="t('workflow.nodeConfig.approval.rejectSelectableLabel')"
  >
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
  <el-form-item :label="t('workflow.nodeConfig.approval.timeoutHoursLabel')">
    <el-input-number v-model="config.timeoutHours" :min="0" :max="720" />
  </el-form-item>
  <el-form-item v-if="config.timeoutHours > 0" :label="t('workflow.nodeConfig.approval.timeoutActionLabel')">
    <el-select v-model="config.timeoutAction" style="width: 100%">
      <el-option :label="t('workflow.nodeConfig.approval.timeoutRemind')" value="REMIND" />
      <el-option :label="t('workflow.nodeConfig.approval.timeoutAutoApprove')" value="AUTO_APPROVE" />
      <el-option :label="t('workflow.nodeConfig.approval.timeoutAutoReject')" value="AUTO_REJECT" />
    </el-select>
  </el-form-item>
</template>
