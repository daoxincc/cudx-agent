---
name: pg-sql-runner
description: >-
  在 CUDX Agent 本地开发环境（无 psql 客户端时通过 Java 21 + 本地 Maven 仓库 PostgreSQL JDBC 驱动零依赖执行）
  或 SIT 测试环境（SSH + Docker 容器内 psql）中安全执行 PostgreSQL SQL（查询排查、幂等 DDL 加列/建表、数据订正与结果校验）。
  当用户要求“执行 SQL”“跑一下建表/加列 SQL”“查一下本地/测试库数据”“订正一条数据库记录”“验证表结构”时触发。
---

# CUDX Agent PostgreSQL SQL 执行指南

本 Skill 沉淀了在 **CUDX Agent** 工程中（特别是 Windows 本机未安装 `psql` 与 Docker CLI 时）安全、标准、零依赖执行 PostgreSQL SQL 的完整流程。

> **安全红线**：
> 1. **高危操作必确认**：执行 `DROP`、`TRUNCATE`、或无 `WHERE` 条件的 `DELETE` / `UPDATE` 前，必须先向用户展示完整 SQL 与影响范围并获得明确确认。
> 2. **DDL 必须幂等且同步**：新增/修改表结构必须使用幂等语法（`CREATE TABLE IF NOT EXISTS`、`ADD COLUMN IF NOT EXISTS`、`CREATE INDEX IF NOT EXISTS`），并同步维护至 `deploy/postgres/init.sql`。
> 3. **严禁泄露凭据**：不得将 SIT/生产真实数据库密码或 SSH 私钥写入脚本、Skill 或 Git 提交中；临时文件执行完必须清理。
> 4. **改后必校验**：所有 DDL 与写操作（`INSERT`/`UPDATE`/`DELETE`）执行完毕后，必须补跑一条只读校验查询（查 `information_schema.columns` 或目标记录）确认生效。

---

## 1. 环境约定

| 环境 | 目标地址 | 默认连接方式 |
| :--- | :--- | :--- |
| **本地开发库** | `localhost:5432/cudx_agent` | 优先检测 `psql`；未安装时使用本 Skill 自带的 `scripts/PgSqlRunner.java` + `~/.m2` 中的 `postgresql-*.jar` |
| **SIT 测试库** | `cudx-postgres` 容器（`/opt/cudx-agent/deploy/sit/.env`） | SSH 登录服务器后通过 `docker exec -i cudx-postgres psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"` 执行 |

本地默认凭据（与 `cudx-*/src/main/resources/application.yml` 一致，可通过环境变量覆盖）：
- `POSTGRES_HOST`：`localhost`
- `POSTGRES_PORT`：`5432`
- `POSTGRES_DB`：`cudx_agent`
- `POSTGRES_USER`：`cudx`
- `POSTGRES_PASSWORD`：`cudx123456`

---

## 2. 流程 A：本地 PostgreSQL 执行（推荐，零 `psql` 依赖）

本 Skill 在 `.agents/skills/pg-sql-runner/scripts/PgSqlRunner.java` 内置了通用 Java 21 单文件执行器，支持：
- 直接传入单条或多条 SQL（`--sql "..."`）
- 执行本地 `.sql` 文件（`--file <path>`）
- 自动适配 `SELECT`（格式化输出列名与结果行）与 DDL/DML（输出影响行数）

### Step A1：定位本地 Maven 仓库中的 PostgreSQL JDBC 驱动并执行

**执行单条 SQL（Windows PowerShell 5.1）**：
```powershell
$pgJar = Get-ChildItem -Path "$env:USERPROFILE\.m2\repository\org\postgresql\postgresql" -Recurse -Filter "postgresql-*.jar" |
  Where-Object { $_.Name -notlike "*-sources.jar" -and $_.Name -notlike "*-javadoc.jar" } |
  Select-Object -Last 1 -ExpandProperty FullName

java -cp $pgJar ".agents\skills\pg-sql-runner\scripts\PgSqlRunner.java" --sql "ALTER TABLE platform_admin.model_provider ADD COLUMN IF NOT EXISTS health_check_path VARCHAR(256);"
```

**执行 SQL 文件（例如增量迁移脚本）**：
```powershell
java -cp $pgJar ".agents\skills\pg-sql-runner\scripts\PgSqlRunner.java" --file "path\to\migration.sql"
```

**指定自定义库/账号（通过环境变量）**：
```powershell
$env:POSTGRES_HOST = "127.0.0.1"
$env:POSTGRES_PORT = "5432"
$env:POSTGRES_DB = "cudx_agent"
$env:POSTGRES_USER = "cudx"
$env:POSTGRES_PASSWORD = "<password>"
java -cp $pgJar ".agents\skills\pg-sql-runner\scripts\PgSqlRunner.java" --sql "SELECT current_database(), now();"
```

### Step A2：DDL / 写操作后置校验示例

```powershell
java -cp $pgJar ".agents\skills\pg-sql-runner\scripts\PgSqlRunner.java" --sql "SELECT column_name, data_type, character_maximum_length FROM information_schema.columns WHERE table_schema = 'platform_admin' AND table_name = 'model_provider' AND column_name = 'health_check_path';"
```

---

## 3. 流程 B：SIT 测试环境 PostgreSQL 执行

> **避坑提醒（必读）**：
> - Windows 下使用 OpenSSH 私钥前，若原路径权限过宽，须复制到会话 `scratch/` 目录并用 `icacls <key> /inheritance:r /grant:r "$($env:USERNAME):R"` 收紧权限，用完后恢复权限并删除临时副本。
> - 远程脚本内含 `docker exec -i` 时，**严禁**使用 `cat script.sh | ssh ... bash` 管道喂给 stdin（`docker exec -i` 会把后续脚本内容当成 SQL 吞掉）；必须先 `scp` 到 `/tmp/`，去除 `\r` 后用 `bash /tmp/xxx.sh` 执行，并在结束时删除 `/tmp/xxx.sh`。

### 标准执行步骤
1. 将待执行 SQL 与校验查询写入临时脚本，上传至服务器 `/tmp/run-sql.sh`：
   ```bash
   #!/usr/bin/env bash
   set -euo pipefail
   source /opt/cudx-agent/deploy/sit/.env
   docker exec -i cudx-postgres psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" <<'SQL'
   -- 替换为实际幂等 SQL
   ALTER TABLE platform_admin.model_provider ADD COLUMN IF NOT EXISTS health_check_path VARCHAR(256);
   SQL
   ```
2. 执行并清理：
   ```bash
   sed -i 's/\r$//' /tmp/run-sql.sh && bash /tmp/run-sql.sh && rm -f /tmp/run-sql.sh
   ```

---

## 4. 常见故障排查

| 现象 | 原因与处理 |
| :--- | :--- |
| `pgJar` 为空 | 本地尚未构建过包含 PostgreSQL 驱动的模块；先执行一次 `mvn -B test-compile -DskipTests -pl cudx-ai/cudx-platform-admin` 拉取驱动。 |
| `Connection refused` | 本地 PostgreSQL 未启动或端口非 `5432`；用 `Test-NetConnection 127.0.0.1 -Port 5432` 确认端口并设置 `POSTGRES_PORT`。 |
| `password authentication failed` | 本地数据库密码与默认 `cudx123456` 不一致；检查 `deploy/local/.env` 并通过 `$env:POSTGRES_PASSWORD` 传入。 |
| `schema "xxx" does not exist` | 目标库未完成基础初始化；检查 `deploy/postgres/init.sql` 中对应 `CREATE SCHEMA IF NOT EXISTS`。 |
