<script setup lang="ts">
import { computed } from 'vue'
import { useAuthStore } from '../stores/auth'

/**
 * 自定义按钮/元素级权限控制组件。
 * <p>
 * 用法：
 * <pre>
 * &lt;AuthPermission perm="sys:user:create"&gt;
 *   &lt;el-button type="primary"&gt;+ 新增用户&lt;/el-button&gt;
 * &lt;/AuthPermission&gt;
 *
 * &lt;AuthPermission :perm="['sys:user:edit', 'sys:user:manage']" mode="any"&gt;
 *   &lt;el-button&gt;编辑&lt;/el-button&gt;
 * &lt;/AuthPermission&gt;
 * </pre>
 */
const props = withDefaults(
  defineProps<{
    perm: string | string[]
    mode?: 'any' | 'all'
  }>(),
  {
    mode: 'any'
  }
)

const authStore = useAuthStore()
const allowed = computed(() => authStore.hasPermission(props.perm, props.mode))
</script>

<template>
  <slot v-if="allowed" />
</template>
