## 变更概述

<!-- 简明说明本次 PR 解决的问题或新增的能力，并关联对应 Issue（如 Closes #123） -->

## 变更类型

- [ ] `feat`：新功能
- [ ] `fix`：缺陷修复
- [ ] `refactor`：重构（无行为变化）
- [ ] `docs`：文档更新
- [ ] `test`：测试补全或修复
- [ ] `build` / `chore`：构建、CI 或工程配置调整

## 验证情况

<!-- 请勾选并说明已执行的验证命令 -->

- [ ] 后端编译与单测通过：`mvn -B test -pl <module-path> -am` 或 `mvn -B test`
- [ ] 前端校验通过：`pnpm --dir cudx-agent-web run lint && pnpm --dir cudx-agent-web run test:unit && pnpm --dir cudx-agent-web run build`
- [ ] 若涉及数据库表结构/字典/菜单变更，已同步幂等更新 `deploy/postgres/init.sql`

## 规范自检

- [ ] 后端遵循 P3C 规范：无 `import *`、无空 `catch`、方法参数 ≤ 4、`@Transactional(rollbackFor = Exception.class)`、补齐中文 Javadoc
- [ ] 数据库无物理外键、主键使用 `UUIDv7`、严格落实 `tenant_id` 与数据权限隔离
- [ ] 前端统一使用 `pnpm`、`@/` 路径别名、复用 `Cudx*` / `Biz*` 组件、无底层设施名称泄露给终端用户
- [ ] 敏感密钥、私钥、`.env` 文件未提交至仓库
