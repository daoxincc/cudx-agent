import type zhCN from './zh-CN'

/**
 * 递归将默认语种词条对象的字面量值映射为 `string`，
 * 用于在 TypeScript 编译期强制校验扩展语种（如 en-US、ja-JP）与主语种结构 100% 对齐。
 */
export type DeepString<T> = {
  readonly [K in keyof T]: T[K] extends string ? string : DeepString<T[K]>
}

/**
 * 平台国际化词条主 Schema（单一类型事实源，由默认语种 zh-CN 自动推导）。
 */
export type AppMessageSchema = DeepString<typeof zhCN>
