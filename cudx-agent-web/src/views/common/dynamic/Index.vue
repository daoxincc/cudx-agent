<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'
import CudxPage from '@/components/CudxPage.vue'

const { t } = useI18n()
const route = useRoute()
const currentComponentKey = computed(() => String(route.meta?.componentKey || 'CustomDynamicView'))
const currentRouteButtons = computed<string[]>(() => {
  const list = route.meta?.buttons
  return Array.isArray(list) ? (list as string[]) : []
})
</script>

<template>
  <CudxPage scrollable :title="String(route.meta?.title || t('ops.commonPages.dynamic.defaultTitle'))">
    <template #subtitle>
      {{ t('ops.commonPages.dynamic.subtitlePrefix') }}<code>{{ route.path }}</code> ({{ t('ops.commonPages.dynamic.componentKeyLabel') }}<code>{{ currentComponentKey }}</code>)
    </template>
    <div v-if="currentRouteButtons.length > 0" style="margin-top: 4px">
      <div style="font-size: 13px; font-weight: 600; margin-bottom: 8px">{{ t('ops.commonPages.dynamic.authorizedButtonsTitle') }}</div>
      <div style="display: flex; flex-wrap: wrap; gap: 8px">
        <AuthPermission v-for="btnCode in currentRouteButtons" :key="btnCode" :perm="btnCode">
          <el-tag type="success">{{ btnCode }}</el-tag>
        </AuthPermission>
      </div>
    </div>
  </CudxPage>
</template>
