<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { EXTRA_I18N_LOCALES } from '@/locales'

defineOptions({ name: 'BizI18nLabelsInput' })

const props = withDefaults(
  defineProps<{
    modelValue?: Record<string, string> | null
    /** 标签列宽度（与外层 el-form 对齐） */
    labelWidth?: string
  }>(),
  {
    modelValue: () => ({}),
    labelWidth: '115px'
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: Record<string, string>): void
}>()

const { t } = useI18n()

function updateLocaleValue(code: string, val: string) {
  const next: Record<string, string> = { ...(props.modelValue || {}) }
  if (val && val.trim()) {
    next[code] = val
  } else {
    delete next[code]
  }
  emit('update:modelValue', next)
}
</script>

<template>
  <div v-if="EXTRA_I18N_LOCALES.length > 0" class="i18n-labels-section">
    <div class="i18n-section-header">
      <span class="i18n-section-title">{{ t('system.i18nSectionTitle') }}</span>
      <span class="i18n-section-hint">{{ t('system.i18nSectionHint') }}</span>
    </div>
    <el-form-item
      v-for="loc in EXTRA_I18N_LOCALES"
      :key="loc.code"
      :label="`${loc.label} (${loc.code})`"
      :label-width="labelWidth"
    >
      <el-input
        :model-value="modelValue?.[loc.code] || ''"
        :placeholder="t('system.i18nPlaceholder', { lang: loc.label })"
        clearable
        @update:model-value="(val: string) => updateLocaleValue(loc.code, val)"
      />
    </el-form-item>
  </div>
</template>

<style scoped>
.i18n-labels-section {
  margin: 4px 0 14px;
  padding: 10px 12px 2px;
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
  border: 1px dashed var(--el-border-color);
}

.i18n-section-header {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin-bottom: 10px;
}

.i18n-section-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.i18n-section-hint {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}
</style>
