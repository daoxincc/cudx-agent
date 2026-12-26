<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import {
  quotaApi,
  type QuotaExceedAction,
  type QuotaScopeType,
  type TokenQuotaPolicy
} from '@/api/quota'
import { systemApi, type OrgTreeNode, type RoleItem } from '@/api/system'
import { showApiError } from '@/utils/http'
import CudxDialog from '@/components/CudxDialog.vue'
import BizDictSelect from '@/components/BizDictSelect.vue'
import BizUserSelector from '@/components/BizUserSelector.vue'

const emit = defineEmits<{
  (e: 'submitted'): void
}>()

const { t } = useI18n()

const visible = ref(false)
const mode = ref<'create' | 'edit'>('create')
const submitting = ref(false)
const orgTree = ref<OrgTreeNode[]>([])
const roleList = ref<RoleItem[]>([])

const form = reactive({
  id: '',
  scopeType: 'TENANT_DEFAULT' as QuotaScopeType,
  targetId: '',
  targetName: '',
  dailyTokenLimit: 100000,
  monthlyTokenLimit: 2000000,
  exceedAction: 'BLOCK' as QuotaExceedAction,
  warnThresholdPct: 80,
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
  remark: ''
})

async function loadOptions() {
  try {
    const [orgs, roles] = await Promise.all([
      systemApi.listOrgTree({ status: 'ACTIVE' }),
      systemApi.listRoles()
    ])
    orgTree.value = orgs || []
    roleList.value = roles || []
  } catch (err) {
    showApiError(err, t('agent.quotas.loadOptionsFailed'))
  }
}

watch(
  () => form.scopeType,
  (val) => {
    if (mode.value === 'create') {
      form.targetId = val === 'TENANT_DEFAULT' ? 'DEFAULT' : ''
      form.targetName = val === 'TENANT_DEFAULT' ? t('agent.quotas.tenantDefaultName') : ''
      form.exceedAction = val === 'WORKFLOW_ORG' ? 'WARN' : 'BLOCK'
    }
  }
)

function findOrgName(nodes: OrgTreeNode[], id: string): string {
  for (const n of nodes) {
    if (n.id === id) return n.orgName
    if (n.children?.length) {
      const found = findOrgName(n.children, id)
      if (found) return found
    }
  }
  return ''
}

function resolveTargetName(): string {
  if (form.scopeType === 'TENANT_DEFAULT') return t('agent.quotas.tenantDefaultName')
  if (form.scopeType === 'ORG' || form.scopeType === 'WORKFLOW_ORG') {
    return findOrgName(orgTree.value, form.targetId) || form.targetName || form.targetId
  }
  if (form.scopeType === 'ROLE') {
    const role = roleList.value.find((r) => r.roleCode === form.targetId)
    return role ? `${role.roleName} (${role.roleCode})` : form.targetId
  }
  return form.targetName || form.targetId
}

function openCreate() {
  mode.value = 'create'
  form.id = ''
  form.scopeType = 'TENANT_DEFAULT'
  form.targetId = 'DEFAULT'
  form.targetName = t('agent.quotas.tenantDefaultName')
  form.dailyTokenLimit = 100000
  form.monthlyTokenLimit = 2000000
  form.exceedAction = 'BLOCK'
  form.warnThresholdPct = 80
  form.status = 'ACTIVE'
  form.remark = ''
  visible.value = true
  void loadOptions()
}

function openEdit(row: TokenQuotaPolicy) {
  mode.value = 'edit'
  form.id = row.id
  form.scopeType = row.scopeType
  form.targetId = row.targetId
  form.targetName = row.targetName
  form.dailyTokenLimit = row.dailyTokenLimit
  form.monthlyTokenLimit = row.monthlyTokenLimit
  form.exceedAction = row.exceedAction
  form.warnThresholdPct = row.warnThresholdPct ?? 80
  form.status = row.status
  form.remark = row.remark || ''
  visible.value = true
  void loadOptions()
}

async function handleSubmit() {
  if (form.scopeType !== 'TENANT_DEFAULT' && !form.targetId) {
    return ElMessage.warning(t('agent.quotas.targetRequired'))
  }
  submitting.value = true
  try {
    const payload = {
      scopeType: form.scopeType,
      targetId: form.scopeType === 'TENANT_DEFAULT' ? 'DEFAULT' : form.targetId,
      targetName: resolveTargetName(),
      dailyTokenLimit: Number(form.dailyTokenLimit),
      monthlyTokenLimit: Number(form.monthlyTokenLimit),
      exceedAction: form.exceedAction,
      warnThresholdPct: form.warnThresholdPct,
      status: form.status,
      remark: form.remark.trim()
    }
    if (mode.value === 'create') {
      await quotaApi.createPolicy(payload)
      ElMessage.success(t('agent.quotas.createdSuccess'))
    } else {
      await quotaApi.updatePolicy(form.id, payload)
      ElMessage.success(t('agent.quotas.updatedSuccess'))
    }
    visible.value = false
    emit('submitted')
  } catch (err) {
    showApiError(err, t('agent.quotas.saveFailed'))
  } finally {
    submitting.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <CudxDialog v-model="visible" :title="mode === 'create' ? t('agent.quotas.createPolicyTitle') : t('agent.quotas.editPolicyTitle')" width="540px">
    <el-form :model="form" label-width="160px">
      <el-form-item :label="t('agent.quotas.scopeType')" required>
        <BizDictSelect
          v-model="form.scopeType"
          code="ai_quota_scope_type"
          :disabled="mode === 'edit'"
          style="width: 100%"
        />
      </el-form-item>

      <el-form-item v-if="form.scopeType === 'USER'" :label="t('agent.quotas.targetUser')" required>
        <BizUserSelector v-model="form.targetId" :placeholder="t('agent.quotas.selectUserPlaceholder')" />
      </el-form-item>

      <el-form-item v-else-if="form.scopeType === 'ROLE'" :label="t('agent.quotas.targetRole')" required>
        <el-select v-model="form.targetId" filterable :placeholder="t('agent.quotas.selectRolePlaceholder')" style="width: 100%">
          <el-option
            v-for="r in roleList"
            :key="r.roleCode"
            :label="`${r.roleName} (${r.roleCode})`"
            :value="r.roleCode"
          />
        </el-select>
      </el-form-item>

      <el-form-item
        v-else-if="form.scopeType === 'ORG' || form.scopeType === 'WORKFLOW_ORG'"
        :label="t('agent.quotas.targetOrg')"
        required
      >
        <el-tree-select
          v-model="form.targetId"
          :data="orgTree"
          :props="{ label: 'orgName', value: 'id', children: 'children' }"
          check-strictly
          filterable
          :placeholder="t('agent.quotas.selectOrgPlaceholder')"
          style="width: 100%"
        />
      </el-form-item>

      <el-form-item :label="t('agent.quotas.dailyTokenLimit')" required>
        <el-input-number v-model="form.dailyTokenLimit" :min="-1" :step="10000" style="width: 220px" />
        <span class="hint-text">{{ t('agent.quotas.limitHint') }}</span>
      </el-form-item>

      <el-form-item :label="t('agent.quotas.monthlyTokenLimit')" required>
        <el-input-number v-model="form.monthlyTokenLimit" :min="-1" :step="100000" style="width: 220px" />
        <span class="hint-text">{{ t('agent.quotas.limitHint') }}</span>
      </el-form-item>

      <el-form-item :label="t('agent.quotas.exceedAction')" required>
        <BizDictSelect v-model="form.exceedAction" code="ai_quota_exceed_action" style="width: 100%" />
      </el-form-item>

      <el-form-item :label="t('common.remark')">
        <el-input v-model="form.remark" type="textarea" :rows="2" :placeholder="t('agent.quotas.remarkPlaceholder')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">{{ t('common.cancel') }}</el-button>
      <el-button type="primary" :loading="submitting" @click="handleSubmit">{{ t('common.save') }}</el-button>
    </template>
  </CudxDialog>
</template>

<style scoped>
.hint-text {
  margin-left: 10px;
  font-size: 12px;
  color: var(--cudx-text-muted);
}
</style>
