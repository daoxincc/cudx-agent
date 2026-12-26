<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { systemApi, type OrgTreeNode } from '@/api/system'
import { showApiError } from '@/utils/http'
import BizUserSelector from '@/components/BizUserSelector.vue'
import BizDictRadio from '@/components/BizDictRadio.vue'
import CudxDialog from '@/components/CudxDialog.vue'

const props = defineProps<{
  orgTree: OrgTreeNode[]
}>()

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()
const visible = ref(false)
const saving = ref(false)
const isEdit = ref(false)
const editingId = ref<string | null>(null)

const form = reactive({
  orgCode: '',
  orgName: '',
  parentId: '' as string,
  leaderId: null as string | null,
  leaderName: '',
  phone: '',
  email: '',
  sortOrder: 0,
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
  remark: ''
})

interface TreeSelectOption {
  value: string
  label: string
  disabled?: boolean
  children?: TreeSelectOption[]
}

/** 构造上级机构下拉树，编辑模式下自动禁用自身及全部子孙节点（前端+后端双重防环） */
const parentTreeOptions = computed<TreeSelectOption[]>(() => {
  const blockedIds = new Set<string>()
  if (isEdit.value && editingId.value) {
    const collectSubtree = (nodes: OrgTreeNode[], inside: boolean) => {
      for (const n of nodes) {
        const hit = inside || n.id === editingId.value
        if (hit) blockedIds.add(n.id)
        if (n.children && n.children.length > 0) {
          collectSubtree(n.children, hit)
        }
      }
    }
    collectSubtree(props.orgTree || [], false)
  }

  const convert = (nodes: OrgTreeNode[]): TreeSelectOption[] =>
    nodes.map((n) => ({
      value: n.id,
      label: `${n.orgName} (${n.orgCode})`,
      disabled: blockedIds.has(n.id),
      children: n.children && n.children.length > 0 ? convert(n.children) : undefined
    }))

  return convert(props.orgTree || [])
})

function openCreate(parent?: OrgTreeNode) {
  isEdit.value = false
  editingId.value = null
  form.orgCode = ''
  form.orgName = ''
  form.parentId = parent ? parent.id : ''
  form.leaderId = null
  form.leaderName = ''
  form.phone = ''
  form.email = ''
  form.sortOrder = parent ? (parent.sortOrder || 0) + 1 : 0
  form.status = 'ACTIVE'
  form.remark = ''
  visible.value = true
}

function openEdit(row: OrgTreeNode) {
  isEdit.value = true
  editingId.value = row.id
  form.orgCode = row.orgCode
  form.orgName = row.orgName
  form.parentId = row.parentId || ''
  form.leaderId = row.leaderId || null
  form.leaderName = row.leaderName || ''
  form.phone = row.phone || ''
  form.email = row.email || ''
  form.sortOrder = row.sortOrder ?? 0
  form.status = row.status === 'DISABLED' ? 'DISABLED' : 'ACTIVE'
  form.remark = row.remark || ''
  visible.value = true
}

async function handleSubmit() {
  if (!isEdit.value && !form.orgCode.trim()) {
    // 请填写机构编码
    ElMessage.warning(t('system.org.orgCodeRequired'))
    return
  }
  if (!form.orgName.trim()) {
    // 请填写机构名称
    ElMessage.warning(t('system.org.orgNameRequired'))
    return
  }

  saving.value = true
  try {
    const payload = {
      orgCode: form.orgCode.trim(),
      orgName: form.orgName.trim(),
      parentId: form.parentId || null,
      leaderId: form.leaderId || null,
      phone: form.phone.trim(),
      email: form.email.trim(),
      sortOrder: form.sortOrder,
      status: form.status,
      remark: form.remark.trim()
    }
    if (isEdit.value && editingId.value) {
      await systemApi.updateOrg(editingId.value, payload)
      // 组织机构已更新
      ElMessage.success(t('system.org.updateSuccess'))
    } else {
      await systemApi.createOrg(payload)
      // 组织机构已创建
      ElMessage.success(t('system.org.createSuccess'))
    }
    visible.value = false
    emit('submitted')
  } catch (err: any) {
    // 保存失败
    showApiError(err, t('system.org.saveFailed'))
  } finally {
    saving.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <!-- 编辑组织机构 / 新增组织机构 -->
  <CudxDialog
    v-model="visible"
    :title="isEdit ? t('system.org.editTitle') : t('system.org.createTitle')"
    width="640px"
    destroy-on-close
  >
    <el-form :model="form" label-width="100px">
      <!-- 上级机构 -->
      <el-form-item :label="t('system.org.parentOrg')">
        <!-- 留空表示为一级顶级机构 -->
        <el-tree-select
          v-model="form.parentId"
          :data="parentTreeOptions"
          check-strictly
          clearable
          filterable
          default-expand-all
          :placeholder="t('system.org.parentPlaceholder')"
          style="width: 100%"
        />
      </el-form-item>

      <div class="form-grid-2">
        <!-- 机构编码 -->
        <el-form-item :label="t('system.org.orgCode')" required>
          <!-- 如 CUDX_RD_BE -->
          <el-input
            v-model="form.orgCode"
            :disabled="isEdit"
            :placeholder="t('system.org.orgCodePlaceholder')"
          />
        </el-form-item>
        <!-- 机构名称 -->
        <el-form-item :label="t('system.org.orgName')" required>
          <!-- 如 后端研发部 -->
          <el-input v-model="form.orgName" :placeholder="t('system.org.orgNamePlaceholder')" />
        </el-form-item>
      </div>

      <div class="form-grid-2">
        <!-- 负责人 -->
        <el-form-item :label="t('system.org.leader')">
          <!-- 请选择机构负责人 -->
          <BizUserSelector
            v-model="form.leaderId"
            :initial-label="form.leaderName"
            :placeholder="t('system.org.leaderPlaceholder')"
          />
        </el-form-item>
        <!-- 联系电话 -->
        <el-form-item :label="t('system.org.phone')">
          <!-- 如 010-88880001 -->
          <el-input v-model="form.phone" :placeholder="t('system.org.phonePlaceholder')" />
        </el-form-item>
      </div>

      <div class="form-grid-2">
        <!-- 联系邮箱 -->
        <el-form-item :label="t('system.org.email')">
          <!-- 如 dept@cudx.local -->
          <el-input v-model="form.email" :placeholder="t('system.org.emailPlaceholder')" />
        </el-form-item>
        <!-- 排序号 -->
        <el-form-item :label="t('system.org.sortOrderLabel')">
          <el-input-number v-model="form.sortOrder" :min="0" :max="9999" style="width: 100%" />
        </el-form-item>
      </div>

      <!-- 状态 -->
      <el-form-item :label="t('common.status')">
        <BizDictRadio v-model="form.status" code="sys_common_status" />
      </el-form-item>

      <!-- 备注 -->
      <el-form-item :label="t('common.remark')">
        <!-- 机构职责或补充说明（可选） -->
        <el-input
          v-model="form.remark"
          type="textarea"
          :rows="2"
          :placeholder="t('system.org.remarkPlaceholder')"
        />
      </el-form-item>
    </el-form>

    <template #footer>
      <!-- 取消 -->
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <!-- 保存 -->
      <el-button type="primary" :loading="saving" @click="handleSubmit">{{ t('common.save') }}</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.form-grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
</style>
