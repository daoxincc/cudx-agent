---
trigger: glob
globs: "cudx-agent-web/**"
description: CUDX Agent 前端开发规范（Vue 3 / TypeScript / Element Plus / pnpm / Cudx* & Biz* 组件）
---

# 前端开发强制规范（Vue 3 + TypeScript + Element Plus）

完整规范见 `docs/DEVELOPMENT_STANDARDS.md` 第三章。编辑 `cudx-agent-web/` 下任何文件时必须严格执行以下规则：

## 1. 设计原则、依赖治理与工程目标
- **能用开源工具就用开源工具，严禁重复造轮子**：优先复用 Element Plus、`@vueuse/core`、`vue-element-plus-x`、`@xyflow/vue` 等成熟开源库及工程内现有 `Cudx*` / `Biz*` 组件；浏览器 API、轮询/防抖/剪贴板/存储/响应式观察等通用能力优先使用 `@vueuse/core`（有业务定制需求时仅做薄适配封装），严禁手写通用底层轮子。
- **统一设计语言**：保持颜色、字体、间距、圆角、图标与动画风格全站一致。
- **高质量视觉效果**：页面简洁现代、布局合理、交互流畅，避免过度装饰。
- **严格控制依赖**：按需安装，不重复引入功能相似的库；引入新库前先检查 `cudx-agent-web/package.json`。
- **完整功能与状态覆盖**：支持响应式布局，提供清晰交互反馈及必要的加载态（Loading）、错误态（Error）和空状态（Empty）。
- **开发要求**：优先检查现有项目和依赖，复用已有组件，按需选择技术方案；保持代码简洁、结构清晰、性能良好，完成后验证功能、`pnpm --dir cudx-agent-web run typecheck` 与 `pnpm --dir cudx-agent-web run build`（以及相关 `pnpm --dir cudx-agent-web run test:unit`）。
- **最终目标**：用最少的必要代码和依赖，实现生产级的视觉效果、交互体验与工程质量。

## 2. 目录与命名强约束
- **包管理器**：统一使用 `pnpm`，严禁使用 `npm` 或 `yarn`。
- **路径别名（`@/`）**：跨目录模块导入统一使用 `@/` 别名（指向 `src/`，如 `@/api/*`、`@/components/*`、`@/utils/*`、`@/stores/*`、`@/composables/*`），禁止层层嵌套 `../../` 相对路径；同目录局部子组件或类型文件保留 `./` 相对路径（如 `./Form.vue`、`./types`）。
- **页面目录**：严格按 `src/views/<模块>/<功能>/Index.vue`（及同目录局部 `Form.vue` / `*Drawer.vue` / `*Dialog.vue`）组织；**禁止**将仅单页使用的局部弹窗/抽屉塞入 `src/components/`。
- **公共组件命名**：
  - 平台基础组件以 `Cudx` 为前缀：`CudxPage.vue`、`CudxSplitLayout.vue`、`CudxTable.vue`、`CudxLinkButton.vue`、`CudxDialog.vue`、`CudxDrawer.vue`、`CudxUpload.vue`、`CudxFilePreview.vue`、`CudxCodeBlock.vue`、`CudxCopyText.vue`（另有 `AuthPermission.vue`、`SidebarMenuItem.vue`）；
  - 跨页通用业务组件以 `Biz` 为前缀：`BizUserSelector.vue`、`BizParticipantSelector.vue`、`BizDictSelect.vue`、`BizDictTag.vue`、`BizDictRadio.vue`、`BizDictCheckBox.vue`、`BizChatFloat.vue`、`BizNotifyBell.vue`。
- **菜单路由与外链映射**：新增菜单页面必须在 `src/router/viewComponentMap.ts` 注册组件标识，并与 `deploy/postgres/init.sql` 中的 `sys_permission.component` 完全一致；外链菜单支持 `INTERNAL` / `IFRAME` / `EXTERNAL` 三种 `link_type`，外部地址须校验 `http://` / `https://` 协议。

## 3. 布局、组件与交互强约束
- **零全局滚动条**：页面保持 `height: 100%; display: flex; flex-direction: column; overflow: hidden;`，滚动仅发生在表格或内容容器内部。
- **统一页头容器（`CudxPage`）**：管理类页面必须用 `CudxPage` 包裹（表格页默认不滚动，看板/卡片流页传 `scrollable` / `plain`），禁止重复手写页头样式。
- **统一数据表格（`CudxTable`）**：
  - 列表页必须复用 `CudxTable`，传入 `request` 与 `query`，分页/树表由组件自动托管；
  - **操作列按钮硬性要求**：统一复用 `<CudxLinkButton>`（底层封装 `link` + `size="small"` + 内置 `perm`/`permMode` 鉴权 + `preset="view|edit|delete|download|create"` 语义预设；非预设操作须传入语义化 `@element-plus/icons-vue` `:icon` 属性，禁止裸写 `<el-button text>` 或实心按钮），按按钮数量预留足够列宽避免换行。
- **按钮与控件尺寸分级（全站统一基线）**：
  - 全局 `<el-config-provider size="default">`（32px）为唯一基线；页头操作、检索栏查询/重置、工具栏按钮、卡片主操作、弹窗/抽屉底部按钮统一使用默认 `default` 尺寸（**禁止**混用 `size="small"`）；
  - 表格操作列 `link` 按钮统一使用 `size="small"`；
  - 仅独立登录页主按钮/全局悬浮球允许 `size="large"`，仅画布侧边高密度属性检查器（Inspector）与表格行内编辑器允许统一 `size="small"`。
- **统一弹窗与抽屉**：新增/编辑弹窗统一复用 `CudxDialog`（默认禁用点击遮罩关闭）；侧滑详情/设计器统一复用 `CudxDrawer`；文件上传复用 `CudxUpload`。
- **表单尺寸、控件对齐与标签位置**：
  - 常规业务新增/编辑弹窗与抽屉 `<el-form>` 统一使用默认 `default` 尺寸与**水平右对齐**（默认 `label-position="right"`，禁止给业务弹窗/抽屉 `<el-form>` 加 `size="small"` 或随意混用 `label-position="top"`）；仅登录卡片、画布窄属性栏与大段代码/Prompt 编辑区允许 `label-position="top"`；
  - 常规非行内表单内的输入框、下拉框、日期/级联选择器统一默认 `width: 100%` 对齐，避免同表单内控件宽窄不一；公共表单封装组件（如 `BizDictSelect`）不得硬编码 `size: 'default'`，须透传/继承外层 `<el-form>` 尺寸；
  - **表单标签防换行**：水平布局的 `<el-form>` 必须按表单内最长标签（含必填 `*` 预留约 `12px` 与 `padding-right: 12px`）留足 `label-width`（4 字及以下至少 `100px`，5~6 字至少 `115px~130px`，含英文或长标签至少 `150px~160px`），严禁出现表单标签折行。
- **业务组件与工具复用**：
  - 选人/选参与者分别复用 `BizUserSelector` / `BizParticipantSelector`；
  - **数据字典强制复用**：业务状态、分类、类型、策略、等级等离散枚举的下拉/单选/多选/Tag 渲染，**严禁**在页面手写静态 `<el-option>`、`<el-radio>` 或本地 `*_LABEL` / `*TagType` 映射，必须统一复用 `BizDictSelect` / `BizDictTag` / `BizDictRadio` / `BizDictCheckBox` 或 `useDict(...codes)`；新增内置字典须同步 `deploy/postgres/init.sql`（`system_built_in = TRUE`、`item_value` 与后端枚举一致）；纯布尔/数值开关、流程/表单引擎内部 DSL 算子及动态业务实体列表不做过度字典化；
  - **日期时间格式化**：统一使用 `src/utils/date.ts` 工具函数，禁止在各页面散落手写 `replace('T', ' ')` 或临时日期格式化逻辑。

## 4. 权限、接口异常与文案红线
- **按钮级权限**：所有新增、编辑、删除、授权、导出、执行、重试、归档等操作按钮必须用 `<AuthPermission code="...">` 包裹，严禁按角色名硬编码显隐。
- **统一请求与错误处理**：所有请求（JSON / 上传 / 下载 / SSE）必须走 `src/utils/http.ts`（及对应 `src/api/*`）；`src/api/*` 中**每个接口定义方法都必须编写与后端 Controller 接口说明一致的中文 JSDoc 注释（`/** ... */`）**；业务 `catch` 兜底提示统一调用 `showApiError(err, '操作失败')`，禁止重复弹窗；需要内联展示错误时传 `silent: true`。
- **严禁空 `catch` 或无日志静默吞异常**：
  - 用户主动操作（如 `ElMessageBox.confirm` / `prompt` 后的写接口）必须通过 `isUserCancelError(err)` 区分用户取消与真实异常，真实异常必须提示或记录；
  - 辅助请求、路由初始化、Token 刷新、JSON/SSE 解析、本地存储等可降级场景，**严禁**裸 `catch {}` 或 `.catch(() => [])`，必须使用 `src/utils/errorLog.ts` 提供的 `logWarn` / `logError` / `withFallback` 输出带模块标签的控制台日志（仅表单 `validate().catch(() => false)` 与纯文本/JSON 格式探测等预期控制流除外）。
- **按需请求**：页面仅在挂载时请求自身所需数据，禁止在全局布局预加载无关模块数据。
- **复用弹窗/抽屉的异步会话世代隔离**：可切换实体的复用 `CudxDialog` / `CudxDrawer`（含其内嵌子弹窗）必须为异步加载与提交绑定单调递增的会话世代号（打开、重试或关闭时递增以作废在途回调）；仅当前世代且目标实体匹配时允许写入表单/错误/加载状态或关闭容器，提交中状态按世代号隔离（禁止单一全局 `submitting` 布尔值跨实体互相阻塞或清理），异步表单校验与确认框返回后须二次核对目标实体归属。
- **幂等键（`requestId`）与结果未知态保护**：凡接入服务端 `requestId` 幂等保护的写操作，必须将 `requestId` 与规范化提交快照（覆盖全部参与服务端摘要的字段，统一裁剪首尾空白并规范化对象键序）绑定；发生超时、网络中断、5xx 或 409 等结果未知异常时，须在当前会话（如 `sessionStorage`）暂存待核对记录，关闭重开同一入口时显式提供「恢复原请求号重试 / 前往核对 / 忽略并发起新申请」选择，避免静默丢失重试保护或对合法新申请强制去重。
- **国际化配置与可读性注释**：
  - 语言包位于 `src/locales/<locale>/`，大型模块按子域目录拆分为小文件；非默认语种须通过 `as const satisfies AppMessageSchema` 实现编译期防漏翻，并在 `src/locales/registry.ts` 中通过 `loadMessages` 按需懒加载；
  - 使用 `t('...')` / `$t('...')` 等国际化消息键时，必须在对应代码上方添加一行注释标注中文文案：`<script>` / `.ts` 中写 `// <中文文案>`，`<template>` 中单行元素在上方写 `<!-- <中文文案> -->`（同一元素多个属性均调用 `t()` 时合并为一行，如 `<!-- 名称 / 请输入名称 -->`）；**多行/复合组件（如 `<CudxTable>`、`<CudxDialog>`、`<CudxDrawer>`）的次要属性使用 `t()` 时，必须带属性名标注（如 `<!-- i18n(error-message): 加载审批任务失败 -->`），避免误导为组件区块注释**；
  - **外置 Tab 内容区说明注释**：当多个 `<el-tab-pane>` 仅声明页签头、内容区在外部通过 `v-if` / `v-else-if` 切换渲染（如多个 `<CudxTable>`）时，必须为每个外置内容区块补充清晰的业务内容说明注释（如 `<!-- Tab 内容区：我发起的流程列表 -->`）。
- **表单增量提交的基线快照与高精度保护**：
  - 凡实现按字段增量提交与乐观锁并发冲突校验（如 `baseFormData`）的表单，必须**严格分离「控件初始快照」（含 UI 默认补值，用于判断用户是否改动控件）与「服务端原始快照」（不含 UI 默认补值，用于生成 `baseFormData`，缺失字段显式传 `null`）**，严禁将开关/多选等控件补入的默认值冒充服务端原值回传引发误报 409 冲突；
  - 涉及高精度十进制数值（含正/负科学计数法）时，JSON 解析、控件绑定与范围校验须走统一无损十进制通道，禁止直接将超精度十进制字符串交给 `<el-input-number>` 导致挂载期静默舍入回写。
- **组件单测反替身盲区与类型门禁**：
  - 涉及真实表单控件值回写、格式化副作用、精度保护或组件双向绑定的缺陷，回归测试必须挂载真实表单渲染器与 Element Plus 控件（禁止仅用 JSON 展示替身绕过真实组件挂载逻辑）；
  - 因 `vite build` 不校验测试文件类型，修改前端源码或 `*.spec.ts` 后必须执行 `pnpm --dir cudx-agent-web run typecheck` 零错误通过。
- **基础设施隐身**：所有页面标题、提示语、占位符、弹窗文案、报错信息**严禁出现** `Nacos`、`MinIO`、`Redis`、`pgvector`、`SkyWalking` 等底层基础设施名称。
