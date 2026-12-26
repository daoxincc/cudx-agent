<script setup lang="ts">
import { computed, reactive, shallowRef } from 'vue'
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

const props = defineProps<{
  activeTask: WorkflowTask | null
  returnableNodes: ReturnableNodeItem[]
  rejectStrategy: RejectStrategy
  selectableNodeIds: string[]
}>()

const emit = defineEmits<{
  submitted: []
}>()

const { t } = useI18n()
const { getLabel: getDictLabel } = useDict('wf_reject_strategy')

const visible = shallowRef(false)
const mode = shallowRef<'TRANSFER' | 'ADD_SIGN' | 'RETURN'>('TRANSFER')
const submitting = shallowRef(false)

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

function open(actionMode: 'TRANSFER' | 'ADD_SIGN' | 'RETURN', initialComment = '') {
  mode.value = actionMode
  form.userId = ''
  form.userName = ''
  form.addSignMode = 'BEFORE'
  form.targetNodeId = props.returnableNodes[0]?.nodeId || ''
  form.comment = actionMode === 'RETURN' ? initialComment.trim() : ''
  visible.value = true
}

async function submit() {
  if (!props.activeTask) return
  if (mode.value === 'TRANSFER') {
    if (!form.userId) {
      ElMessage.warning(t('workflow.tasks.advancedAction.selectTransferUser'))
      return
    }
  } else if (mode.value === 'ADD_SIGN') {
    if (!form.userId) {
      ElMessage.warning(t('workflow.tasks.advancedAction.selectAddSignUser'))
      return
    }
  } else if (mode.value === 'RETURN') {
    if (!form.targetNodeId) {
      ElMessage.warning(t('workflow.tasks.advancedAction.selectReturnNode'))
      return
    }
    if (!form.comment.trim()) {
      ElMessage.warning(t('workflow.tasks.advancedAction.enterReturnComment'))
      return
    }
  }
  submitting.value = true
  try {
    if (mode.value === 'TRANSFER') {
      await workflowApi.transferTask(props.activeTask.id, {
        targetUserId: String(form.userId),
        targetUserName: form.userName,
        comment: form.comment.trim()
      })
      ElMessage.success(t('workflow.tasks.advancedAction.transferSuccess'))
    } else if (mode.value === 'ADD_SIGN') {
      await workflowApi.addSignTask(props.activeTask.id, {
        mode: form.addSignMode,
        userId: String(form.userId),
        userName: form.userName,
        comment: form.comment.trim()
      })
      ElMessage.success(
        form.addSignMode === 'BEFORE'
          ? t('workflow.tasks.advancedAction.beforeAddSignSuccess')
          : t('workflow.tasks.advancedAction.afterAddSignSuccess')
      )
    } else {
      await workflowApi.returnTask(props.activeTask.id, {
        targetNodeId: form.targetNodeId,
        comment: form.comment.trim()
      })
      const target = props.returnableNodes.find((item) => item.nodeId === form.targetNodeId)
      ElMessage.success(
        target?.nodeType === 'START'
          ? t('workflow.tasks.advancedAction.returnToStarterSuccess')
          : t('workflow.tasks.advancedAction.returnToNodeSuccess')
      )
    }
    visible.value = false
    emit('submitted')
  } catch (err: unknown) {
    showApiError(err, t('workflow.tasks.advancedAction.submitFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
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
      <el-form-item v-if="mode === 'ADD_SIGN'" :label="t('workflow.tasks.advancedAction.addSignModeLabel')">
        <el-radio-group v-model="form.addSignMode">
          <el-radio value="BEFORE">{{ t('workflow.tasks.advancedAction.addSignBefore') }}</el-radio>
          <el-radio value="AFTER">{{ t('workflow.tasks.advancedAction.addSignAfter') }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="mode === 'TRANSFER' || mode === 'ADD_SIGN'" :label="t('workflow.tasks.advancedAction.targetUserLabel')">
        <BizUserSelector
          v-model="form.userId"
          :placeholder="t('workflow.tasks.advancedAction.selectUserPlaceholder')"
          @change="handleSelectUserChange"
        />
      </el-form-item>
      <el-form-item v-if="mode === 'RETURN'" :label="t('workflow.tasks.advancedAction.returnTargetLabel')" required>
        <template v-if="isFixedRejectTarget">
          <div class="fixed-reject-target">
            <el-tag type="warning" effect="light">
              {{ returnableNodes[0] ? formatReturnNodeLabel(returnableNodes[0]) : t('workflow.tasks.advancedAction.unconfiguredTarget') }}
            </el-tag>
            <span class="fixed-reject-hint">
              {{ t('workflow.tasks.advancedAction.strategyPrefix', { strategy: getDictLabel('wf_reject_strategy', rejectStrategy) }) }}
            </span>
          </div>
        </template>
        <template v-else>
          <el-select v-model="form.targetNodeId" style="width: 100%" :placeholder="t('workflow.tasks.advancedAction.selectReturnNodePlaceholder')">
            <el-option
              v-for="item in returnableNodes"
              :key="item.nodeId"
              :label="formatReturnNodeLabel(item)"
              :value="item.nodeId"
            />
          </el-select>
          <div v-if="selectableNodeIds.length > 0" class="fixed-reject-hint" style="margin-top: 4px">
            {{ t('workflow.tasks.advancedAction.restrictedReturnHint') }}
          </div>
        </template>
      </el-form-item>
      <el-form-item
        :label="mode === 'RETURN' ? t('workflow.tasks.advancedAction.returnCommentLabel') : t('workflow.tasks.advancedAction.actionCommentLabel')"
        :required="mode === 'RETURN'"
      >
        <el-input
          v-model="form.comment"
          type="textarea"
          :rows="3"
          :placeholder="mode === 'RETURN' ? t('workflow.tasks.advancedAction.returnCommentPlaceholder') : t('workflow.tasks.advancedAction.actionCommentPlaceholder')"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button
        :type="mode === 'RETURN' ? 'danger' : 'primary'"
        :loading="submitting"
        @click="submit"
      >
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
