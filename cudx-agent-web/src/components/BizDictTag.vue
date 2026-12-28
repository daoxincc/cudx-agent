<script setup lang="ts">
import { computed, watch } from 'vue'
import { useDictStore } from '@/stores/dict'
import type { DictOptionVO } from '@/api/dict'

defineOptions({
  name: 'BizDictTag'
})

const props = withDefaults(
  defineProps<{
    /** 字典类型编码 */
    code: string
    /** 字典值（支持单值、数组或逗号分隔字符串） */
    value: string | number | Array<string | number> | null | undefined
    /** 多值字符串分隔符（默认逗号） */
    separator?: string
    /** el-tag 尺寸 */
    size?: 'large' | 'default' | 'small'
    /** el-tag 主题 */
    effect?: 'dark' | 'light' | 'plain'
    /** 空值占位文案 */
    emptyText?: string
  }>(),
  {
    separator: ',',
    size: 'small',
    effect: 'light',
    emptyText: '-'
  }
)

const dictStore = useDictStore()

watch(
  () => props.code,
  (code) => {
    if (code) {
      dictStore.ensureDict(code)
    }
  },
  { immediate: true }
)

interface ResolvedTag {
  label: string
  tagType?: 'primary' | 'success' | 'warning' | 'danger' | 'info'
  cssClass?: string
}

const VALID_TAG_TYPES = new Set(['primary', 'success', 'warning', 'danger', 'info'] as const)

type ValidTagType = 'primary' | 'success' | 'warning' | 'danger' | 'info'

const dictItemMap = computed(() => {
  const map = new Map<string, DictOptionVO>()
  for (const item of dictStore.getItems(props.code)) {
    map.set(item.value, item)
  }
  return map
})

const resolvedTags = computed<ResolvedTag[]>(() => {
  if (props.value === null || props.value === undefined || props.value === '') {
    return []
  }
  const rawValues: string[] = Array.isArray(props.value)
    ? props.value.map((v) => String(v))
    : typeof props.value === 'string' && props.separator && props.value.includes(props.separator)
      ? props.value
          .split(props.separator)
          .map((s) => s.trim())
          .filter(Boolean)
      : [String(props.value)]

  const itemMap = dictItemMap.value
  return rawValues.map((val) => {
    const matched = itemMap.get(val)
    const rawType = matched?.tagType
    const tagType =
      rawType && VALID_TAG_TYPES.has(rawType as ValidTagType)
        ? (rawType as ValidTagType)
        : undefined
    return {
      label: matched ? matched.label : val,
      tagType,
      cssClass: matched?.cssClass || undefined
    }
  })
})
</script>

<template>
  <span v-if="resolvedTags.length === 0" class="biz-dict-empty">{{ emptyText }}</span>
  <span v-else class="biz-dict-tags">
    <el-tag
      v-for="(tag, idx) in resolvedTags"
      :key="idx"
      v-memo="[tag.label, tag.tagType, tag.cssClass, size, effect]"
      :type="tag.tagType"
      :size="size"
      :effect="effect"
      :class="tag.cssClass"
      disable-transitions
    >
      {{ tag.label }}
    </el-tag>
  </span>
</template>

<style scoped>
.biz-dict-tags {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 4px;
  align-items: center;
}

.biz-dict-empty {
  color: var(--el-text-color-secondary);
}
</style>
