# cudx-biz（外围业务服务层）

本目录用于承接平台之上的垂直领域与自定义业务微服务（如工单、审批、通知、业务报表、行业应用等），与平台基础底座（`cudx-platform`）及 AI 核心引擎（`cudx-ai`）保持解耦。

## 新增业务服务步骤

1. 在 `cudx-biz/` 下创建子模块目录（命名规范：`cudx-<domain>-service`）；
2. 子模块 `pom.xml` 的 `<parent>` 指向 `com.cudx.cloud:cudx-biz:${revision}`；
3. 在 `cudx-biz/pom.xml` 的 `<modules>` 中注册该子模块；
4. 在 `cudx-gateway` 中配置路由与 Knife4j 文档聚合入口，并按 `docs/DEVELOPMENT_STANDARDS.md` 规范开发。
