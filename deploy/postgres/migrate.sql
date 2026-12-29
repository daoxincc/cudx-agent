-- =============================================================================
-- CUDX Agent 存量 PostgreSQL 数据库幂等增量升级脚本（DB-01 / DEP-01 / JOB-01 / FILE-01 / INT-01）
-- 说明：
--   1. 设计为可安全重复执行（幂等），由部署入口通过：
--      psql -v ON_ERROR_STOP=1 --single-transaction -f /migrations/migrate.sql
--      在单个事务内执行；任一语句失败将整批原子回滚并返回非零退出码阻断新版后端启动。
--   2. 覆盖存量环境升级所需的列迁移、历史数据清洗、唯一索引与新增治理表。
-- =============================================================================

-- 1. DB-01：role_asset_grant 存量列名 granted_by -> created_by 幂等迁移
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'platform_admin'
          AND table_name = 'role_asset_grant'
          AND column_name = 'granted_by'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'platform_admin'
          AND table_name = 'role_asset_grant'
          AND column_name = 'created_by'
    ) THEN
        ALTER TABLE platform_admin.role_asset_grant RENAME COLUMN granted_by TO created_by;
    END IF;
END $$;

-- 2. DB-01：sys_role_skill_grant 存量列名 granted_by -> created_by 幂等迁移
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'system_admin'
          AND table_name = 'sys_role_skill_grant'
          AND column_name = 'granted_by'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'system_admin'
          AND table_name = 'sys_role_skill_grant'
          AND column_name = 'created_by'
    ) THEN
        ALTER TABLE system_admin.sys_role_skill_grant RENAME COLUMN granted_by TO created_by;
    END IF;
END $$;

-- 3. DEP-01：Agent 应用历史重复正式版本重编号审计映射表 + 幂等清洗 + 唯一索引
CREATE TABLE IF NOT EXISTS platform_admin.agent_app_version_renumber_log (
    id             UUID        PRIMARY KEY DEFAULT uuidv7(),
    app_id         UUID        NOT NULL,
    version_id     UUID        NOT NULL,
    old_version_no INT         NOT NULL,
    new_version_no INT         NOT NULL,
    migrated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_agent_app_ver_renumber_ver UNIQUE (version_id)
);

DO $$
DECLARE
    v_app RECORD;
    v_dup RECORD;
    v_next_no INT;
BEGIN
    FOR v_app IN
        SELECT DISTINCT app_id
        FROM platform_admin.agent_app_version
        WHERE is_draft = FALSE
        GROUP BY app_id, version_no
        HAVING COUNT(*) > 1
    LOOP
        SELECT COALESCE(MAX(version_no), 0) INTO v_next_no
        FROM platform_admin.agent_app_version
        WHERE app_id = v_app.app_id AND is_draft = FALSE;

        FOR v_dup IN
            WITH ranked AS (
                SELECT v.id,
                       v.app_id,
                       v.version_no,
                       ROW_NUMBER() OVER (
                           PARTITION BY v.app_id, v.version_no
                           ORDER BY CASE WHEN a.published_version_id = v.id THEN 0 ELSE 1 END,
                                    v.published_at DESC NULLS LAST,
                                    v.created_at DESC,
                                    v.id DESC
                       ) AS rn
                FROM platform_admin.agent_app_version v
                LEFT JOIN platform_admin.agent_app a ON a.id = v.app_id
                WHERE v.app_id = v_app.app_id AND v.is_draft = FALSE
            )
            SELECT id, app_id, version_no
            FROM ranked
            WHERE rn > 1
            ORDER BY version_no ASC, id ASC
        LOOP
            v_next_no := v_next_no + 1;
            UPDATE platform_admin.agent_app_version
               SET version_no = v_next_no,
                   updated_at = NOW()
             WHERE id = v_dup.id;

            INSERT INTO platform_admin.agent_app_version_renumber_log
                (app_id, version_id, old_version_no, new_version_no)
            VALUES
                (v_dup.app_id, v_dup.id, v_dup.version_no, v_next_no)
            ON CONFLICT (version_id) DO NOTHING;
        END LOOP;
    END LOOP;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_app_version_published_no
    ON platform_admin.agent_app_version(app_id, version_no)
    WHERE is_draft = FALSE;

-- 4. JOB-01：job_info 增加调度配置/暂停版本号列
ALTER TABLE job_center.job_info
    ADD COLUMN IF NOT EXISTS schedule_version INTEGER NOT NULL DEFAULT 0;

-- 5. FILE-01：新增对象存储物理删除补偿队列表
CREATE TABLE IF NOT EXISTS file_storage.file_gc_task (
    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
    bucket_name   VARCHAR(128) NOT NULL,
    object_key    VARCHAR(512) NOT NULL,
    status        VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    retry_count   INT          NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    lease_owner   VARCHAR(128),
    lease_until   TIMESTAMPTZ,
    last_error    TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_file_gc_task_claim
    ON file_storage.file_gc_task (status, next_retry_at)
    WHERE status IN ('PENDING', 'PROCESSING');

CREATE INDEX IF NOT EXISTS idx_file_gc_task_bucket_key
    ON file_storage.file_gc_task (bucket_name, object_key);

-- 6. INT-01：int_invoke_log 增加可空三态脱敏/额外请求头元数据列（存量历史记录保持 NULL 未知态）
ALTER TABLE integration_center.int_invoke_log
    ADD COLUMN IF NOT EXISTS sanitized_flag BOOLEAN;
ALTER TABLE integration_center.int_invoke_log
    ADD COLUMN IF NOT EXISTS has_extra_headers BOOLEAN;
