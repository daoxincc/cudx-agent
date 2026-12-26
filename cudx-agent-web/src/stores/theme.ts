import { computed } from 'vue'
import { defineStore } from 'pinia'
import { useColorMode } from '@vueuse/core'

export type ThemeMode = 'light' | 'dark' | 'auto'

const THEME_STORAGE_KEY = 'cudx-theme-mode'

/**
 * 全局主题模式状态仓库（复用 @vueuse/core useColorMode）
 * - 支持 light / dark / auto（跟随系统）三种模式
 * - 默认保持亮色模式（light），并在 <html> 上自动同步 `dark` class
 */
export const useThemeStore = defineStore('theme', () => {
  const colorMode = useColorMode<ThemeMode>({
    selector: 'html',
    attribute: 'class',
    storageKey: THEME_STORAGE_KEY,
    initialValue: 'light',
    emitAuto: true,
    modes: {
      light: '',
      dark: 'dark'
    }
  })

  const mode = computed<ThemeMode>(() => colorMode.store.value)
  const isDark = computed<boolean>(() => colorMode.state.value === 'dark')

  function setMode(next: ThemeMode) {
    colorMode.store.value = next
  }

  function toggleTheme() {
    setMode(isDark.value ? 'light' : 'dark')
  }

  return {
    mode,
    isDark,
    setMode,
    toggleTheme
  }
})
