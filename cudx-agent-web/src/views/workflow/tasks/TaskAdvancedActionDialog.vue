<script setup lang="ts">
import { computed, reactive, ref, shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { workflowApi, type WorkflowTask } from '@/api/workflow'
import { showApiError } from '@/utils/http'
import { useDict } from '@/composables/useDict'
import CudxDialog from '@/components/CudxDialog.vue'
import BizUserSelector from '@/components/BizUserSelector.vue'

export type RejectStrategy = 'START' | 'PREVIOUS' | 'SPECIFIC' | 'USER_SELECT'

export interface ReturnableNodeItem {
  nodeId: string
  nodeName: string
  nodeType: string
}

export interface AdvancedActionSubmitContext {
  requestSeq: number
  taskId: string
}

const props = defineProps<{
  activeTask: WorkflowTask | null
  returnableNodes: ReturnableNodeItem[]
  rejectStrategy: RejectStrategy
  selectableNodeIds: string[]
}>()

const emit = defineEmits<{
  submitted: [payload: AdvancedActionSubmitContext]
}>()

const { t } = useI18n()
const { getLabel: getDictLabel } = useDict('wf_reject_strategy')

const visible = shallowRef(false)
const mode = shallowRef<'TRANSFER' | 'ADD_SIGN' | 'RETURN'>('TRANSFER')
const dialogSeq = shallowRef(0)
const submittingDialogSeqs = ref<Set<number>>(new Set())
const openContext = ref<AdvancedActionSubmitContext | null>(null)

const isCurrentSubmitting = computed(() => submittingDialogSeqs.value.has(dialogSeq.value))

watch(visible, (isOpen) => {
  if (!isOpen) {
    dialogSeq.value += 1
  }
})

const form = reactive({
  userId: '' as string | null,
  userName: '',
  addSignMode: 'BEFORE' as 'BEFORE' | 'AFTER',
  targetNodeId: '',
  comment: ''
})

const isFixedRejectTarget = computed(() => props.rejectStrategy !== 'USER_SELECT')

function formatReturnNodeLabel(item: ReturnableNodeItem) {
  if (item.nodeType === 'START') {
    // {name}（退回给发起人修改重提）
    return t('workflow.tasks.advancedAction.returnStartSuffix', { name: item.nodeName })
  }
  return item.nodeName
}

function handleSelectUserChange(
  _val: unknown,
  selected: { nickname?: string; username?: string } | Array<{ nickname?: string; username?: string }> | null
) {
  const item = Array.isArray(selected) ? selected[0] : selected
  form.userName = item?.nickname || item?.username || ''
}

function open(
  actionMode: 'TRANSFER' | 'ADD_SIGN' | 'RETURN',
  initialComment = '',
  context?: AdvancedActionSubmitContext
) {
  dialogSeq.value += 1
  mode.value = actionMode
  form.userId = ''
  form.userName = ''
  form.addSignMode = 'BEFORE'
  form.targetNodeId = props.returnableNodes[0]?.nodeId || ''
  form.comment = actionMode === 'RETURN' ? initialComment.trim() : ''
  openContext.value = context || (props.activeTask ? { requestSeq: 0, taskId: props.activeTask.id } : null)
  visible.value = true
}

function addSubmittingDialogSeq(seq: number) {
  const next = new Set(submittingDialogSeqs.value)
  next.add(seq)
  submittingDialogSeqs.value = next
}

function removeSubmittingDialogSeq(seq: number) {
  if (!submittingDialogSeqs.value.has(seq)) return
  const next = new Set(submittingDialogSeqs.value)
  next.delete(seq)
  submittingDialogSeqs.value = next
}

async function submit() {
  const targetTaskId = openContext.value?.taskId || props.activeTask?.id
  if (!targetTaskId || isCurrentSubmitting.value) return
  const submitDialogSeq = dialogSeq.value
  const submitContext: AdvancedActionSubmitContext = {
    requestSeq: openContext.value?.requestSeq ?? 0,
    taskId: targetTaskId
  }
  const submitMode = mode.value
  const submitAddSignMode = form.addSignMode
  const submitTargetNodeId = form.targetNodeId
  const submitComment = form.comment.trim()
  const submitUserId = form.userId ? String(form.userId) : ''
  const submitUserName = form.userName
  const submitReturnTarget = props.returnableNodes.find((item) => item.nodeId === submitTargetNodeId)
  if (submitMode === 'TRANSFER') {
    if (!submitUserId) {
      // 请选择转办接收人
      ElMessage.warning(t('workflow.tasks.advancedAction.selectTransferUser'))
      return
    }
  } else if (submitMode === 'ADD_SIGN') {
    if (!submitUserId) {
      // 请选择被加签人
      ElMessage.warning(t('workflow.tasks.advancedAction.selectAddSignUser'))
      return
    }
  } else if (submitMode === 'RETURN') {
    if (!submitTargetNodeId) {
      // 请选择驳回退回的目标节点
      ElMessage.warning(t('workflow.tasks.advancedAction.selectReturnNode'))
      return
    }
    if (!submitComment) {
      // 驳回时请填写驳回意见
      ElMessage.warning(t('workflow.tasks.advancedAction.enterReturnComment'))
      return
    }
  }
  addSubmittingDialogSeq(submitDialogSeq)
  try {
    if (submitMode === 'TRANSFER') {
      await workflowApi.transferTask(targetTaskId, {
        targetUserId: submitUserId,
        targetUserName: submitUserName,
        comment: submitComment
      })
      // 任务已转办
      ElMessage.success(t('workflow.tasks.advancedAction.transferSuccess'))
    } else if (submitMode === 'ADD_SIGN') {
      await workflowApi.addSignTask(targetTaskId, {
        mode: submitAddSignMode,
        userId: submitUserId,
        userName: submitUserName,
        comment: submitComment
      })
      ElMessage.success(
        submitAddSignMode === 'BEFORE'
          // 已发起前加签
          ? t('workflow.tasks.advancedAction.beforeAddSignSuccess')
          // 已添加后加签
          : t('workflow.tasks.advancedAction.afterAddSignSuccess')
      )
    } else {
      await workflowApi.returnTask(targetTaskId, {
        targetNodeId: submitTargetNodeId,
        comment: submitComment
      })
      ElMessage.success(
        submitReturnTarget?.nodeType === 'START'
          // 已驳回给发起人修改后重新提交
          ? t('workflow.tasks.advancedAction.returnToStarterSuccess')
          // 已驳回至目标节点
          : t('workflow.tasks.advancedAction.returnToNodeSuccess')
      )
    }
    if (submitDialogSeq === dialogSeq.value && visible.value) {
      visible.value = false
    }
    emit('submitted', submitContext)
  } catch (err: unknown) {
    // 操作提交失败
    showApiError(err, t('workflow.tasks.advancedAction.submitFailed'))
  } finally {
    removeSubmittingDialogSeq(submitDialogSeq)
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 转办审批任务 / 任务加签 / 驳回至指定节点 -->
  <CudxDialog
    v-model="visible"
    :title="
      mode === 'TRANSFER'
        ? t('workflow.tasks.advancedAction.transferTitle')
        : mode === 'ADD_SIGN'
          ? t('workflow.tasks.advancedAction.addSignTitle')
          : t('workflow.tasks.advancedAction.returnTitle')
    "
    width="480px"
  >
    <el-form label-width="104px">
      <!-- 加签方式 -->
      <el-form-item v-if="mode === 'ADD_SIGN'" :label="t('workflow.tasks.advancedAction.addSignModeLabel')">
        <el-radio-group v-model="form.addSignMode">
          <!-- 前加签（先由对方审，再回到我） -->
          <el-radio value="BEFORE">{{ t('workflow.tasks.advancedAction.addSignBefore') }}</el-radio>
          <!-- 后加签（我通过后再由对方审） -->
          <el-radio value="AFTER">{{ t('workflow.tasks.advancedAction.addSignAfter') }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <!-- 目标人员 -->
      <el-form-item v-if="mode === 'TRANSFER' || mode === 'ADD_SIGN'" :label="t('workflow.tasks.advancedAction.targetUserLabel')">
        <!-- 请选择人员 -->
        <BizUserSelector
          v-model="form.userId"
          :placeholder="t('workflow.tasks.advancedAction.selectUserPlaceholder')"
          @change="handleSelectUserChange"
        />
      </el-form-item>
      <!-- 驳回目标 -->
      <el-form-item v-if="mode === 'RETURN'" :label="t('workflow.tasks.advancedAction.returnTargetLabel')" required>
        <template v-if="isFixedRejectTarget">
          <div class="fixed-reject-target">
            <el-tag type="warning" effect="light">
              <!-- 未配置目标节点 -->
              {{ returnableNodes[0] ? formatReturnNodeLabel(returnableNodes[0]) : t('workflow.tasks.advancedAction.unconfiguredTarget') }}
            </el-tag>
            <span class="fixed-reject-hint">
              <!-- 策略：{strategy} -->
              {{ t('workflow.tasks.advancedAction.strategyPrefix', { strategy: getDictLabel('wf_reject_strategy', rejectStrategy) }) }}
            </span>
          </div>
        </template>
        <template v-else>
          <!-- 选择要退回的节点 -->
          <el-select v-model="form.targetNodeId" style="width: 100%" :placeholder="t('workflow.tasks.advancedAction.selectReturnNodePlaceholder')">
            <el-option
              v-for="item in returnableNodes"
              :key="item.nodeId"
              :label="formatReturnNodeLabel(item)"
              :value="item.nodeId"
            />
          </el-select>
          <div v-if="selectableNodeIds.length > 0" class="fixed-reject-hint" style="margin-top: 4px">
            <!-- 已按节点配置限定可选驳回范围 -->
            {{ t('workflow.tasks.advancedAction.restrictedReturnHint') }}
          </div>
        </template>
      </el-form-item>
      <!-- 驳回意见 / 说明意见 -->
      <el-form-item
        :label="mode === 'RETURN' ? t('workflow.tasks.advancedAction.returnCommentLabel') : t('workflow.tasks.advancedAction.actionCommentLabel')"
        :required="mode === 'RETURN'"
      >
        <!-- 必填，请输入驳回原因 / 选填，填写操作原因 -->
        <el-input
          v-model="form.comment"
          type="textarea"
          :rows="3"
          :placeholder="mode === 'RETURN' ? t('workflow.tasks.advancedAction.returnCommentPlaceholder') : t('workflow.tasks.advancedAction.actionCommentPlaceholder')"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button
        :type="mode === 'RETURN' ? 'danger' : 'primary'"
        :loading="isCurrentSubmitting"
        :disabled="isCurrentSubmitting"
        @click="submit"
      >
        <!-- 确认驳回 / 确认提交 -->
        {{ mode === 'RETURN' ? t('workflow.tasks.advancedAction.confirmReturn') : t('workflow.tasks.advancedAction.confirmSubmit') }}
      </el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.fixed-reject-target {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.fixed-reject-hint {
  font-size: 12px;
  color: var(--cudx-text-muted);
}
</style>
