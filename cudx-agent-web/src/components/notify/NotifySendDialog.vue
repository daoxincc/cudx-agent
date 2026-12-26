<script setup lang="ts">
import { reactive, shallowRef } from 'vue'
import { ElMessage } from 'element-plus'
import { notifyApi } from '@/api/notify'
import { showApiError } from '@/utils/http'
import { i18n } from '@/locales'
import CudxDialog from '@/components/CudxDialog.vue'
import BizUserSelector from '@/components/BizUserSelector.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'

const t = i18n.global.t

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
    // 请输入通知标题
    ElMessage.warning(t('components.notify.titleRequired'))
    return
  }
  if (form.targetType === 'USER' && form.recipientIds.length === 0) {
    // 请至少选择一位接收用户，或切换为“全体成员”
    ElMessage.warning(t('components.notify.recipientRequired'))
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
    // 通知已投递至消息队列（共 {count} 位接收人）
    ElMessage.success(t('components.notify.sendSuccess', { count: res?.recipientCount ?? 0 }))
  } catch (err: unknown) {
    // 发送通知失败
    showApiError(err, t('components.notify.sendFailed'))
  } finally {
    sending.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <!-- 发送站内信通知 -->
  <CudxDialog v-model="visible" :title="t('components.notify.sendDialogTitle')" width="520px">
    <el-form :model="form" label-width="100px">
      <!-- 发送范围 -->
      <el-form-item :label="t('components.notify.scopeLabel')" required>
        <el-radio-group v-model="form.targetType">
          <!-- 指定用户 -->
          <el-radio value="USER">{{ t('components.notify.scopeUser') }}</el-radio>
          <!-- 全体成员 -->
          <el-radio value="ALL">{{ t('components.notify.scopeAll') }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <!-- 接收用户 -->
      <el-form-item v-if="form.targetType === 'USER'" :label="t('components.notify.recipientsLabel')" required>
        <!-- 请选择接收用户（支持按姓名/账号搜索多选） -->
        <BizUserSelector
          v-model="form.recipientIds"
          multiple
          :placeholder="t('components.notify.recipientsPlaceholder')"
        />
      </el-form-item>
      <!-- 投递说明 -->
      <el-form-item v-else :label="t('components.notify.deliveryNoteLabel')">
        <!-- 将向当前租户下的全体启用状态用户实时推送该站内信 -->
        <span class="send-scope-hint">{{ t('components.notify.deliveryAllHint') }}</span>
      </el-form-item>
      <!-- 通知标题 -->
      <el-form-item :label="t('components.notify.titleLabel')" required>
        <!-- 请输入通知标题 -->
        <el-input v-model="form.title" maxlength="100" :placeholder="t('components.notify.titlePlaceholder')" />
      </el-form-item>
      <!-- 消息分类 -->
      <el-form-item :label="t('components.notify.categoryLabel')">
        <BizDictSelect v-model="form.category" code="sys_notice_category" :clearable="false" />
      </el-form-item>
      <!-- 紧急级别 -->
      <el-form-item :label="t('components.notify.levelLabel')">
        <BizDictRadio v-model="form.level" code="sys_notice_level" />
      </el-form-item>
      <!-- 正文内容 -->
      <el-form-item :label="t('components.notify.contentLabel')">
        <!-- 请输入通知详细内容 -->
        <el-input
          v-model="form.content"
          type="textarea"
          :rows="3"
          :placeholder="t('components.notify.contentPlaceholder')"
        />
      </el-form-item>
      <!-- 跳转路径 -->
      <el-form-item :label="t('components.notify.linkUrlLabel')">
        <!-- 可选，如 /audit/data-changes -->
        <el-input v-model="form.linkUrl" :placeholder="t('components.notify.linkUrlPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 投递发送 -->
      <el-button type="primary" :loading="sending" @click="submit">{{ t('components.notify.submitSend') }}</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.send-scope-hint {
  font-size: 12.5px;
  color: var(--cudx-text-muted);
}
</style>
