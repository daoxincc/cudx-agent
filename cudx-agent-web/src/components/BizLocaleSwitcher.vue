<script setup lang="ts">
import { ArrowDown } from '@element-plus/icons-vue'
import { useLocaleStore } from '@/stores/locale'
import type { AppLocaleCode } from '@/locales'

defineOptions({ name: 'BizLocaleSwitcher' })

withDefaults(
  defineProps<{
    /** 紧凑模式（显示短名称，适合顶栏） */
    compact?: boolean
  }>(),
  {
    compact: true
  }
)

const localeStore = useLocaleStore()

function handleCommand(code: AppLocaleCode) {
  void localeStore.setLocale(code)
}
</script>

<template>
  <el-dropdown trigger="click" @command="handleCommand">
    <el-button class="locale-trigger" text>
      <span class="locale-icon" aria-hidden="true">🌐</span>
      <span class="locale-label">
        {{ compact ? localeStore.localeMeta.shortLabel : localeStore.localeMeta.label }}
      </span>
      <el-icon class="locale-arrow"><ArrowDown /></el-icon>
    </el-button>
    <template #dropdown>
      <el-dropdown-menu>
        <el-dropdown-item
          v-for="item in localeStore.supportedLocales"
          :key="item.code"
          :command="item.code"
          :class="{ 'is-active': item.code === localeStore.locale }"
        >
          <span class="dropdown-lang-row">
            <span>{{ item.label }}</span>
            <span class="dropdown-lang-code">{{ item.code }}</span>
          </span>
        </el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>
</template>

<style scoped>
.locale-trigger {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 8px;
  color: var(--el-text-color-regular);
}

.locale-icon {
  font-size: 14px;
  line-height: 1;
}

.locale-label {
  font-size: 13px;
  font-weight: 500;
}

.locale-arrow {
  font-size: 12px;
  margin-left: 2px;
}

.dropdown-lang-row {
  display: inline-flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  min-width: 120px;
}

.dropdown-lang-code {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

:deep(.el-dropdown-menu__item.is-active) {
  color: var(--el-color-primary);
  font-weight: 600;
}
</style>
