<script setup lang="ts">
import { reactive, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import { notifyApi } from '@/api/notify'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizUserSelector from '@/components/BizUserSelector.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'

const visible = shallowRef(false)
const sending = shallowRef(false)
const form = reactive({
  title: '',
  content: '',
  category: 'SYSTEM',
  level: 'INFO',
  linkUrl: '',
  targetType: 'USER' as 'USER' | 'ALL',
  recipientIds: [] as string[]
})

function open() {
  form.title = ''
  form.content = ''
  form.category = 'SYSTEM'
  form.level = 'INFO'
  form.linkUrl = ''
  form.targetType = 'USER'
  form.recipientIds = []
  visible.value = true
}

async function submit() {
  if (!form.title.trim()) {
    ElMessage.warning('请输入通知标题')
    return
  }
  if (form.targetType === 'USER' && form.recipientIds.length === 0) {
    ElMessage.warning('请至少选择一位接收用户，或切换为“全体成员”')
    return
  }
  sending.value = true
  try {
    const res = await notifyApi.sendNotice({
      title: form.title.trim(),
      content: form.content.trim(),
      category: form.category,
      level: form.level,
      linkUrl: form.linkUrl.trim() || undefined,
      targetType: form.targetType,
      recipientIds: form.targetType === 'USER' ? form.recipientIds : undefined
    })
    visible.value = false
    ElMessage.success(`通知已投递至消息队列（共 ${res?.recipientCount ?? 0} 位接收人）`)
  } catch (err: unknown) {
    showApiError(err, '发送通知失败')
  } finally {
    sending.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <CudxDialog v-model="visible" title="发送站内信通知" width="520px">
    <el-form :model="form" label-width="100px">
      <el-form-item label="发送范围" required>
        <el-radio-group v-model="form.targetType">
          <el-radio value="USER">指定用户</el-radio>
          <el-radio value="ALL">全体成员</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="form.targetType === 'USER'" label="接收用户" required>
        <BizUserSelector
          v-model="form.recipientIds"
          multiple
          placeholder="请选择接收用户（支持按姓名/账号搜索多选）"
        />
      </el-form-item>
      <el-form-item v-else label="投递说明">
        <span class="send-scope-hint">将向当前租户下的全体启用状态用户实时推送该站内信</span>
      </el-form-item>
      <el-form-item label="通知标题" required>
        <el-input v-model="form.title" maxlength="100" placeholder="请输入通知标题" />
      </el-form-item>
      <el-form-item label="消息分类">
        <BizDictSelect v-model="form.category" code="sys_notice_category" :clearable="false" />
      </el-form-item>
      <el-form-item label="紧急级别">
        <BizDictRadio v-model="form.level" code="sys_notice_level" />
      </el-form-item>
      <el-form-item label="正文内容">
        <el-input v-model="form.content" type="textarea" :rows="3" placeholder="请输入通知详细内容" />
      </el-form-item>
      <el-form-item label="跳转路径">
        <el-input v-model="form.linkUrl" placeholder="可选，如 /audit/data-changes" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="sending" @click="submit">投递发送</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.send-scope-hint {
  font-size: 12.5px;
  color: #64748b;
}
</style>
