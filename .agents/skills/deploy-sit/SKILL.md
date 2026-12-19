---
name: deploy-sit
description: >-
  发布、更新或部署 CUDX Agent 后端微服务（Maven Jib 推送 ARM64 镜像至 Docker Hub + 服务器 Docker Compose 拉取滚动重建）
  与前端应用（pnpm 构建 + 上传至 Caddy HTTPS 静态托管）到 SIT 测试环境。
  当用户要求“发版测试环境”“发布到 SIT”“更新测试服务器前端/后端”“部署某个服务到测试环境”时触发。
---

# CUDX Agent SIT 测试环境发布指南

本 Skill 用于将 **CUDX Agent** 的后端微服务与前端应用安全、标准地发布到 SIT 测试环境（Oracle Cloud ARM64 / IPv6 服务器）。

> **安全红线**：严禁将服务器私钥、`.env` 真实密码、Docker Hub Token 或模型 API Key 写入任何代码文件、Skill 或提交至 Git。

---

## 1. 环境约定与前置核对

| 项目 | 约定值 / 说明 |
| :--- | :--- |
| 目标架构 | `linux/arm64`（与根目录 `pom.xml` 中 Jib `<architecture>arm64</architecture>` 一致） |
| 镜像仓库 | `registry-1.docker.io/${DOCKER_NAMESPACE}/<artifactId>:latest`（从根 `pom.xml` 的 `docker.namespace` 读取） |
| 服务器部署目录 | `/opt/cudx-agent/deploy/sit`（含 `.env`、`docker-compose.yml`、`docker-compose.backend.yml`、`docker-compose.frontend.yml`、`caddy/Caddyfile`） |
| 前端静态目录 | `/opt/cudx-agent/web/dist`（由 `cudx-caddy` 挂载至 `/srv/web:ro`） |
| 对外 HTTPS 入口 | `https://<SIT_DOMAIN>`（由服务器 `.env` 中的 `CUDX_DOMAIN` 配置，网关 `8090` 仅监听 `127.0.0.1:8090`） |
| SSH 连接方式 | 优先使用用户本机 `~/.ssh/config` 主机别名；若未配置，则使用当前会话已知私钥或向用户确认服务器 IPv6/IP 与私钥路径 |

### 12 个可部署后端微服务模块对照表

| Maven 模块路径（`-pl`） | Compose 服务名 / 镜像名 | 容器端口 |
| :--- | :--- | :--- |
| `cudx-gateway` | `cudx-gateway` | `8090` |
| `cudx-ai/cudx-platform-admin` | `cudx-platform-admin` | `8091` |
| `cudx-ai/cudx-agent-runtime` | `cudx-agent-runtime` | `8092` |
| `cudx-ai/cudx-retrieval-service` | `cudx-retrieval-service` | `8093` |
| `cudx-platform/cudx-system-service` | `cudx-system-service` | `8095` |
| `cudx-platform/cudx-audit-service` | `cudx-audit-service` | `8096` |
| `cudx-platform/cudx-file-service` | `cudx-file-service` | `8097` |
| `cudx-platform/cudx-auth-service` | `cudx-auth-service` | `8098` |
| `cudx-platform/cudx-notify-service` | `cudx-notify-service` | `8099` |
| `cudx-platform/cudx-job-service` | `cudx-job-service` | `8100` |
| `cudx-platform/cudx-workflow-service` | `cudx-workflow-service` | `8110` |
| `cudx-platform/cudx-integration-service` | `cudx-integration-service` | `8111` |

---

## 2. 发布前确认范围

开始发布前，先根据当前变更（如 `git status`）或用户指令明确本次发布范围：
- **单/指定后端模块发布**：仅构建并推送变更的微服务（最快，约 15–30 秒/服务）。
- **全量后端发布**：构建并推送全部 12 个微服务（约 3–4 分钟）。
- **前端发布**：重新构建 `cudx-agent-web` 并替换 `/opt/cudx-agent/web/dist`。
- **前后端联合发布**：先发后端（避免前端请求新接口 404），再发前端。

---

## 3. 流程 A：发布后端微服务

### Step A1：本机 Maven Jib 构建并推送 ARM64 镜像
1. 定位 `mvn`：优先直接调用 `mvn`；若 Windows 环境未加入 PATH，可检查 IntelliJ IDEA 内置 Maven（如 `D:\IntelliJ IDEA *\plugins\maven-plugin\lib\maven3\bin\mvn.cmd`）。
2. 执行构建与推送（需要外网权限以推送 Docker Hub）：
   - **单/多模块发布（推荐）**：
     ```powershell
     mvn -B install jib:build -DskipTests -pl cudx-ai/cudx-platform-admin -am
     ```
     > 说明：`-am` 会先将依赖的 `*-api` / `cudx-common` 安装到本地 `.m2`，非服务模块因 `jib.skip=true` 会自动跳过推镜像，仅推送目标微服务。
   - **全量 12 个服务发布**：
     ```powershell
     mvn -B install jib:build -DskipTests
     ```

### Step A2：服务器拉取最新镜像并滚动重建
在服务器 `/opt/cudx-agent/deploy/sit` 执行：
```bash
cd /opt/cudx-agent/deploy/sit
# 单/多模块示例
docker compose --env-file .env -f docker-compose.backend.yml pull cudx-platform-admin
docker compose --env-file .env -f docker-compose.backend.yml up -d cudx-platform-admin
```

> **2 vCPU 防抢占规则**：若一次需要重启超过 4 个微服务，**必须分批启动**（每批 ≤ 4 个，批间等待 15–20 秒），避免同时冷启动过多 JVM 导致 CPU 抢占或健康探针超时。

---

## 4. 流程 B：发布前端应用

### Step B1：本机生产构建
```powershell
pnpm --dir cudx-agent-web run build
```

### Step B2：打包、上传并正确展开至 `/opt/cudx-agent/web/dist`
> **Windows ZIP 反斜杠防坑红线**：在 Windows 上使用 `.NET ZipFile` 或 `Compress-Archive` 打包的 zip 内部路径可能使用反斜杠 `\`（如 `assets\index.js`），直接 `unzip` 或 `zipfile.extractall()` 到 Linux 会变成平铺文件名，导致 Caddy 找不到 `/assets/*` 而回退返回 `index.html`！

推荐以下任一安全方式：
1. **方式 1（优先，使用 `tar` 保留 POSIX 路径）**：
   ```powershell
   tar -czf web-dist.tar.gz -C cudx-agent-web/dist .
   # scp 上传 web-dist.tar.gz 至服务器 /opt/cudx-agent/ 后执行：
   # rm -rf /opt/cudx-agent/web/dist/* && tar -xzf /opt/cudx-agent/web-dist.tar.gz -C /opt/cudx-agent/web/dist
   ```
2. **方式 2（若使用 zip，服务端必须用 Python 将 `\` 替换为 `/` 后展开）**：
   ```python
   import os, shutil, zipfile
   dist_dir = "/opt/cudx-agent/web/dist"
   for name in os.listdir(dist_dir):
       p = os.path.join(dist_dir, name)
       shutil.rmtree(p) if os.path.isdir(p) else os.remove(p)
   with zipfile.ZipFile("/opt/cudx-agent/web-dist.zip", "r") as z:
       for info in z.infolist():
           rel = info.filename.replace("\\", "/").lstrip("/")
           if not rel or rel.endswith("/"):
               continue
           target = os.path.join(dist_dir, rel)
           os.makedirs(os.path.dirname(target), exist_ok=True)
           with open(target, "wb") as f:
               f.write(z.read(info.filename))
   ```

静态文件替换后 Caddy **实时生效，无需重启容器**；仅当修改了 `caddy/Caddyfile` 时才需重载或重建 `cudx-caddy`。

---

## 5. 发布后必做验证清单

每次发版完成后，必须逐项验证再向用户交付：

1. **后端容器与启动日志**：
   - 目标容器 `State.Status == running` 且 `RestartCount == 0`；
   - 日志中出现 `Started <Xxx>Application in ... seconds`。
2. **Nacos 3.3.0 服务注册校验**（使用 `.env` 中 `NACOS_USERNAME` / `NACOS_PASSWORD`）：
   - 登录 `POST http://127.0.0.1:28080/v3/auth/user/login` 获取 `accessToken`；
   - 查询 `GET http://127.0.0.1:28080/v3/console/ns/service/list?namespaceId=public&pageNo=1&pageSize=50&accessToken=<TOKEN>`，确认已发布服务均为 `healthyInstanceCount >= 1`。
3. **前端页面与静态资源 MIME 校验**（前端发版必检，`<SIT_DOMAIN>` 从服务器 `.env` 的 `CUDX_DOMAIN` 获取）：
   - `curl -sS -I https://<SIT_DOMAIN>/` 返回 `200 OK`；
   - 从 `index.html` 中提取入口 JS 路径，确认 `curl -sS -I https://<SIT_DOMAIN>/assets/<entry>.js` 返回 `200 OK` 且 `Content-Type: text/javascript`（绝不能是 `text/html`）。
4. **网关全链路校验**：
   - `curl -sS https://<SIT_DOMAIN>/.well-known/openid-configuration` 返回 `200 OK` 且 `issuer` 与 `https://<SIT_DOMAIN>` 一致。

---

## 6. 高频避坑速查

- **Nacos 3.3.0 外接 PostgreSQL**：
  - 镜像已内置 PostgreSQL 数据源插件与驱动，直接挂载 `deploy/sit/nacos/application.properties` 至 `/home/nacos/conf/application.properties:ro`，**切勿**挂载空目录覆盖 `/home/nacos/plugins`。
  - 切勿在 `NACOS_SERVER_IP` 填写容器名（如 `cudx-nacos`），单机模式留空即可。
- **定时任务内部调度令牌**：
  - `deploy/sit/docker-compose.backend.yml` 的 `x-common-env` 必须保留 `CUDX_JOB_EXECUTOR_ACCESS_TOKEN: ${CUDX_JOB_ACCESS_TOKEN}`，否则 `cudx-job-service` 触发执行器会报 `403 非法的定时任务内部调度令牌`。
- **Windows PowerShell 远程 SSH 避坑**：
  - 不要在 PowerShell 传入 `ssh` 的命令字符串中嵌套双引号或 `$(...)`；多行或复杂逻辑应先写入临时脚本文件，`scp` 上传到服务器后执行 `tr -d '\r'` 清理换行符再运行。
