<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { Check, Monitor, Moon, Sunny } from '@element-plus/icons-vue'
import { useThemeStore, type ThemeMode } from '@/stores/theme'

defineOptions({ name: 'BizThemeSwitcher' })

withDefaults(
  defineProps<{
    /** 紧凑图标模式（适合顶栏）；关闭时附带当前模式文案（适合登录页） */
    compact?: boolean
  }>(),
  {
    compact: true
  }
)

const { t } = useI18n()
const themeStore = useThemeStore()

const options = computed(() => [
  // 浅色模式
  { mode: 'light' as ThemeMode, label: t('layout.themeLight'), icon: Sunny },
  // 暗色模式
  { mode: 'dark' as ThemeMode, label: t('layout.themeDark'), icon: Moon },
  // 跟随系统
  { mode: 'auto' as ThemeMode, label: t('layout.themeAuto'), icon: Monitor }
])

const activeIcon = computed(() => {
  if (themeStore.mode === 'auto') return Monitor
  return themeStore.isDark ? Moon : Sunny
})

const activeLabel = computed(() => {
  const found = options.value.find((o) => o.mode === themeStore.mode)
  // 外观主题
  return found ? found.label : t('layout.theme')
})

function handleCommand(mode: ThemeMode) {
  themeStore.setMode(mode)
}
</script>

<template>
  <el-dropdown trigger="click" @command="handleCommand">
    <!-- 外观主题 -->
    <el-button
      class="theme-trigger"
      text
      :aria-label="`${t('layout.theme')}: ${activeLabel}`"
      :title="`${t('layout.theme')}：${activeLabel}`"
    >
      <el-icon :size="16" class="theme-trigger-icon">
        <component :is="activeIcon" />
      </el-icon>
      <span v-if="!compact" class="theme-trigger-label">{{ activeLabel }}</span>
    </el-button>
    <template #dropdown>
      <el-dropdown-menu>
        <el-dropdown-item
          v-for="item in options"
          :key="item.mode"
          :command="item.mode"
          :class="{ 'is-active': item.mode === themeStore.mode }"
        >
          <span class="theme-option-row">
            <span class="theme-option-main">
              <el-icon :size="14"><component :is="item.icon" /></el-icon>
              <span>{{ item.label }}</span>
            </span>
            <el-icon v-if="item.mode === themeStore.mode" :size="13" class="theme-option-check">
              <Check />
            </el-icon>
          </span>
        </el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>
</template>

<style scoped>
.theme-trigger {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 6px 8px;
  height: 34px;
  border-radius: 6px;
  color: var(--cudx-text-secondary);
}

.theme-trigger:hover {
  color: var(--el-color-primary);
  background: var(--cudx-bg-muted);
}

.theme-trigger-label {
  font-size: 13px;
  font-weight: 500;
}

.theme-option-row {
  display: inline-flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  min-width: 112px;
}

.theme-option-main {
  display: inline-flex;
  align-items: center;
  gap: 7px;
}

.theme-option-check {
  color: var(--el-color-primary);
}

:deep(.el-dropdown-menu__item.is-active) {
  color: var(--el-color-primary);
  font-weight: 600;
}
</style>
