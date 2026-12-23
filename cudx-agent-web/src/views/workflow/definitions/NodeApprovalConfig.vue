<script setup lang="ts">
import type { WorkflowNodeType } from '../../../api/workflow'
import BizParticipantSelector, {
  type FormUserFieldOption,
  type ParticipantType
} from '../../../components/BizParticipantSelector.vue'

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
</script>

<template>
  <el-form-item label="审批方式">
    <el-radio-group v-model="config.approvalMode">
      <el-radio value="ANY">或签 / 单签</el-radio>
      <el-radio value="ALL">会签（全票）</el-radio>
      <el-radio value="SEQUENTIAL">依次审批</el-radio>
    </el-radio-group>
  </el-form-item>
  <el-form-item v-if="config.approvalMode === 'ALL'" label="会签通过比例（%，默认 100 全票通过）">
    <el-input-number v-model="config.passRatio" :min="1" :max="100" />
  </el-form-item>
  <el-form-item label="审批对象（人员 / 角色 / 组织 / 发起人 / 表单人员可并列）">
    <BizParticipantSelector
      v-model="config.assignees"
      :allowed-types="allowedParticipantTypes"
      :form-user-fields="formUserFields"
      title="选择审批对象（人员 / 角色 / 组织 / 发起人 / 表单人员）"
      placeholder="点击选择审批人、角色、组织、发起人相关或表单人员"
    />
  </el-form-item>
  <el-form-item label="驳回策略">
    <el-select v-model="config.rejectStrategy" style="width: 100%">
      <el-option label="驳回上一级" value="PREVIOUS" />
      <el-option label="驳回到起始节点（发起人修改重提）" value="START" />
      <el-option label="驳回到指定节点" value="SPECIFIC" />
      <el-option label="用户自选" value="USER_SELECT" />
    </el-select>
  </el-form-item>
  <el-form-item
    v-if="config.rejectStrategy === 'SPECIFIC'"
    label="指定驳回目标节点（仅限上游节点）"
  >
    <el-select
      v-model="config.rejectTargetNodeId"
      placeholder="请选择上游驳回目标节点"
      no-data-text="请先在画布中连接上游节点"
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
    label="允许驳回范围（仅限上游节点，留空表示不限）"
  >
    <el-select
      v-model="config.rejectSelectableNodeIds"
      multiple
      clearable
      collapse-tags
      collapse-tags-tooltip
      placeholder="不限（默认允许驳回至全部已走过的上游节点）"
      no-data-text="请先在画布中连接上游节点"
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
  <el-form-item label="超时时长（小时，0 表示不限）">
    <el-input-number v-model="config.timeoutHours" :min="0" :max="720" />
  </el-form-item>
  <el-form-item v-if="config.timeoutHours > 0" label="超时自动动作">
    <el-select v-model="config.timeoutAction" style="width: 100%">
      <el-option label="发送催办站内信" value="REMIND" />
      <el-option label="超时自动通过" value="AUTO_APPROVE" />
      <el-option label="超时自动驳回" value="AUTO_REJECT" />
    </el-select>
  </el-form-item>
</template>
