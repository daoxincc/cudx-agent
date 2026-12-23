# 安全策略 (Security Policy)

感谢你关注 **CUDX Agent** 的安全性。

## 漏洞反馈方式

如果你发现了潜在的安全漏洞（包括但不限于：认证绕过、跨租户/越权访问、SSRF、注入、密钥/凭据泄露、Prompt 注入导致的工具越权等），**请勿在公开 GitHub Issue 或 PR 中直接披露细节**。

请通过以下受控渠道私密报告：
- 使用 GitHub 仓库的 **Security Advisories（私密安全公告）** 功能提交报告；
- 或在报告中提供：受影响模块/文件路径、最小复现步骤、潜在影响评估及可选修复建议。

我们将在收到报告后尽快确认、评估严重级别并协调修复发布。

## 生产部署安全基线

在将 CUDX Agent 部署至测试或生产环境前，请务必检查以下安全要求：

1. **必须覆盖所有默认密钥**：严禁在非本地开发环境使用默认密码、`CUDX_JWT_SECRET`、`CUDX_SECRET_MASTER_KEY`、`CUDX_INTEGRATION_SECRET_KEY`、`CUDX_INTERNAL_AUTH_SECRET` 与 Nacos 认证密钥。
2. **严禁直接暴露内部微服务端口**：仅通过反向代理与 `cudx-gateway` 对外暴露必要端点，确保内部微服务及数据库、Redis、MinIO、Nacos 仅在受控内网通信。
3. **外部业务 API 接入治理**：仅允许接入经过审核的企业业务系统，谨慎为 Agent 角色授予写操作（`POST/PUT/PATCH/DELETE`）工具权限，并在开启前配置好审计与配额策略。
