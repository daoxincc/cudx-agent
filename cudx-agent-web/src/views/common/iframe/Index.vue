<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'
import { Link, Refresh } from '@element-plus/icons-vue'

defineOptions({ name: 'IframeView' })

const { t } = useI18n()
const route = useRoute()

const loading = ref(true)
const refreshKey = ref(0)

// 外部集成页面
const pageTitle = computed(() => String(route.meta?.title || t('ops.commonPages.iframe.defaultTitle')))
const rawLinkUrl = computed(() => String(route.meta?.linkUrl || '').trim())
const safeLinkUrl = computed(() => {
  const url = rawLinkUrl.value
  return /^https?:\/\//i.test(url) ? url : ''
})

watch(
  safeLinkUrl,
  (url) => {
    loading.value = Boolean(url)
    refreshKey.value += 1
  },
  { immediate: true }
)

function handleReload() {
  if (!safeLinkUrl.value) return
  loading.value = true
  refreshKey.value += 1
}

function handleOpenExternal() {
  if (!safeLinkUrl.value) return
  window.open(safeLinkUrl.value, '_blank', 'noopener,noreferrer')
}

function handleFrameLoad() {
  loading.value = false
}
</script>

<template>
  <div class="iframe-page">
    <div class="iframe-toolbar">
      <div class="iframe-toolbar__left">
        <span class="iframe-toolbar__title">{{ pageTitle }}</span>
        <span v-if="safeLinkUrl" class="iframe-toolbar__url" :title="safeLinkUrl">{{ safeLinkUrl }}</span>
      </div>
      <div class="iframe-toolbar__actions">
        <!-- 刷新 -->
        <el-button :icon="Refresh" :disabled="!safeLinkUrl" @click="handleReload">{{ t('common.refresh') }}</el-button>
        <el-button type="primary" plain :icon="Link" :disabled="!safeLinkUrl" @click="handleOpenExternal">
          <!-- 新窗口打开 -->
          {{ t('ops.commonPages.iframe.openExternal') }}
        </el-button>
      </div>
    </div>

    <!-- 正在加载外部页面... -->
    <div v-if="safeLinkUrl" v-loading="loading" :element-loading-text="t('ops.commonPages.iframe.loadingText')" class="iframe-stage">
      <iframe
        :key="`${safeLinkUrl}#${refreshKey}`"
        :src="safeLinkUrl"
        :title="pageTitle"
        class="iframe-element"
        frameborder="0"
        allowfullscreen
        referrerpolicy="no-referrer-when-downgrade"
        @load="handleFrameLoad"
      />
    </div>

    <div v-else class="iframe-empty">
      <!-- 外链地址无效或未配置，请在菜单管理中填写以 http:// 或 https:// 开头的目标地址 -->
      <el-empty :description="t('ops.commonPages.iframe.emptyDesc')" />
    </div>
  </div>
</template>

<style scoped>
.iframe-page {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--cudx-bg-surface);
  border-radius: 6px;
  overflow: hidden;
  border: 1px solid var(--cudx-border-lighter);
}

.iframe-toolbar {
  height: 44px;
  padding: 0 14px;
  border-bottom: 1px solid var(--cudx-border-lighter);
  background: var(--cudx-bg-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-shrink: 0;
}

.iframe-toolbar__left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.iframe-toolbar__title {
  font-size: 14px;
  font-weight: 600;
  color: #1f2937;
  white-space: nowrap;
}

.iframe-toolbar__url {
  font-size: 12px;
  color: var(--cudx-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.iframe-toolbar__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.iframe-stage {
  flex: 1;
  min-height: 0;
  position: relative;
  overflow: hidden;
}

.iframe-element {
  width: 100%;
  height: 100%;
  border: none;
  display: block;
}

.iframe-empty {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>
