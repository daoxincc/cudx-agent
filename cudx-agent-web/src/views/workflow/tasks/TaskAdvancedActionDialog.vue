<script setup lang="ts">
import { computed, reactive, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import { workflowApi, type WorkflowTask } from '@/api/workflow'
import { showApiError } from '@/utils/http'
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

const REJECT_STRATEGY_LABEL: Record<RejectStrategy, string> = {
  PREVIOUS: '驳回上一级',
  START: '驳回到起始节点',
  SPECIFIC: '驳回到指定节点',
  USER_SELECT: '用户自选'
}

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
    return `${item.nodeName}（退回给发起人修改重提）`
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
      ElMessage.warning('请选择转办接收人')
      return
    }
  } else if (mode.value === 'ADD_SIGN') {
    if (!form.userId) {
      ElMessage.warning('请选择被加签人')
      return
    }
  } else if (mode.value === 'RETURN') {
    if (!form.targetNodeId) {
      ElMessage.warning('请选择驳回退回的目标节点')
      return
    }
    if (!form.comment.trim()) {
      ElMessage.warning('驳回时请填写驳回意见')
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
      ElMessage.success('任务已转办')
    } else if (mode.value === 'ADD_SIGN') {
      await workflowApi.addSignTask(props.activeTask.id, {
        mode: form.addSignMode,
        userId: String(form.userId),
        userName: form.userName,
        comment: form.comment.trim()
      })
      ElMessage.success(form.addSignMode === 'BEFORE' ? '已发起前加签' : '已添加后加签')
    } else {
      await workflowApi.returnTask(props.activeTask.id, {
        targetNodeId: form.targetNodeId,
        comment: form.comment.trim()
      })
      const target = props.returnableNodes.find((item) => item.nodeId === form.targetNodeId)
      ElMessage.success(
        target?.nodeType === 'START' ? '已驳回给发起人修改后重新提交' : '已驳回至目标节点'
      )
    }
    visible.value = false
    emit('submitted')
  } catch (err: unknown) {
    showApiError(err, '操作提交失败')
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog
    v-model="visible"
    :title="mode === 'TRANSFER' ? '转办审批任务' : mode === 'ADD_SIGN' ? '任务加签' : '驳回至指定节点'"
    width="480px"
  >
    <el-form label-width="104px">
      <el-form-item v-if="mode === 'ADD_SIGN'" label="加签方式">
        <el-radio-group v-model="form.addSignMode">
          <el-radio value="BEFORE">前加签（先由对方审，再回到我）</el-radio>
          <el-radio value="AFTER">后加签（我通过后再由对方审）</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="mode === 'TRANSFER' || mode === 'ADD_SIGN'" label="目标人员">
        <BizUserSelector
          v-model="form.userId"
          placeholder="请选择人员"
          @change="handleSelectUserChange"
        />
      </el-form-item>
      <el-form-item v-if="mode === 'RETURN'" label="驳回目标" required>
        <template v-if="isFixedRejectTarget">
          <div class="fixed-reject-target">
            <el-tag type="warning" effect="light">
              {{ returnableNodes[0] ? formatReturnNodeLabel(returnableNodes[0]) : '未配置目标节点' }}
            </el-tag>
            <span class="fixed-reject-hint">
              策略：{{ REJECT_STRATEGY_LABEL[rejectStrategy] }}
            </span>
          </div>
        </template>
        <template v-else>
          <el-select v-model="form.targetNodeId" style="width: 100%" placeholder="选择要退回的节点">
            <el-option
              v-for="item in returnableNodes"
              :key="item.nodeId"
              :label="formatReturnNodeLabel(item)"
              :value="item.nodeId"
            />
          </el-select>
          <div v-if="selectableNodeIds.length > 0" class="fixed-reject-hint" style="margin-top: 4px">
            已按节点配置限定可选驳回范围
          </div>
        </template>
      </el-form-item>
      <el-form-item :label="mode === 'RETURN' ? '驳回意见' : '说明意见'" :required="mode === 'RETURN'">
        <el-input
          v-model="form.comment"
          type="textarea"
          :rows="3"
          :placeholder="mode === 'RETURN' ? '必填，请输入驳回原因' : '选填，填写操作原因'"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button
        :type="mode === 'RETURN' ? 'danger' : 'primary'"
        :loading="submitting"
        @click="submit"
      >
        {{ mode === 'RETURN' ? '确认驳回' : '确认提交' }}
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
  color: #64748b;
}
</style>
