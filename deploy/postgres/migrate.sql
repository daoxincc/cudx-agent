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

-- 7. Wave 1 G1：审批待办绑定受控动作与催办时间、受控动作主表、受控写端点标记
ALTER TABLE workflow_center.wf_task
    ADD COLUMN IF NOT EXISTS action_id UUID;
ALTER TABLE workflow_center.wf_task
    ADD COLUMN IF NOT EXISTS remind_at TIMESTAMPTZ;

CREATE TABLE IF NOT EXISTS workflow_center.wf_controlled_action (
    id                  UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id              UUID,
    instance_id         UUID         NOT NULL,
    node_execution_id   UUID,
    run_id              VARCHAR(64),
    action_code         VARCHAR(128) NOT NULL,
    action_version      VARCHAR(32)  NOT NULL DEFAULT 'v1',
    endpoint_code       VARCHAR(100) NOT NULL DEFAULT '',
    biz_object_id       VARCHAR(128) NOT NULL DEFAULT '',
    biz_object_version  VARCHAR(64)  NOT NULL DEFAULT '',
    normalized_params   JSONB        NOT NULL DEFAULT '{}'::jsonb,
    params_hash         VARCHAR(64)  NOT NULL DEFAULT '',
    starter_id          VARCHAR(64)  NOT NULL DEFAULT '',
    approver_id         VARCHAR(64),
    approved_at         TIMESTAMPTZ,
    status              VARCHAR(32)  NOT NULL DEFAULT 'PENDING_APPROVAL',
    external_receipt_id VARCHAR(128),
    external_message    TEXT,
    writeback_status    VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    reconcile_assignee  VARCHAR(64),
    attempt_count       INT          NOT NULL DEFAULT 0,
    lease_owner         VARCHAR(128),
    lease_until         TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_wf_controlled_action_inst
    ON workflow_center.wf_controlled_action (tenant_id, instance_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_wf_controlled_action_status
    ON workflow_center.wf_controlled_action (status, updated_at ASC);

ALTER TABLE integration_center.int_endpoint
    ADD COLUMN IF NOT EXISTS controlled_write_action BOOLEAN NOT NULL DEFAULT FALSE;

-- 8. Wave 1 G2：流程发起跨 Run 幂等键、Outbox 回写补偿表与回写防重账本表
ALTER TABLE workflow_center.wf_instance
    ADD COLUMN IF NOT EXISTS request_id VARCHAR(128);
ALTER TABLE workflow_center.wf_instance
    ADD COLUMN IF NOT EXISTS request_digest VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_instance_tenant_request_id
    ON workflow_center.wf_instance (tenant_id, request_id)
    WHERE request_id IS NOT NULL AND request_id <> '';

CREATE TABLE IF NOT EXISTS workflow_center.wf_outbox_event (
    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
    action_id     UUID         NOT NULL,
    instance_id   UUID         NOT NULL,
    event_type    VARCHAR(64)  NOT NULL DEFAULT 'ACTION_CONFIRMED_WRITEBACK',
    dedup_key     VARCHAR(128) NOT NULL,
    payload_json  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status        VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    retry_count   INT          NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_error    TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_outbox_tenant_dedup
    ON workflow_center.wf_outbox_event (tenant_id, dedup_key);

CREATE INDEX IF NOT EXISTS idx_wf_outbox_pending
    ON workflow_center.wf_outbox_event (status, next_retry_at ASC)
    WHERE status IN ('PENDING', 'PROCESSING');

CREATE TABLE IF NOT EXISTS workflow_center.wf_action_writeback_ledger (
    id                  UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           VARCHAR(64)  NOT NULL DEFAULT 'default',
    dedup_key           VARCHAR(128) NOT NULL,
    action_id           UUID         NOT NULL,
    instance_id         UUID         NOT NULL,
    external_receipt_id VARCHAR(128) NOT NULL DEFAULT '',
    payload_json        JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_writeback_ledger_dedup
    ON workflow_center.wf_action_writeback_ledger (tenant_id, dedup_key);

-- 9. Wave 1 G3：模型修订号、不可变模型配置快照、候选发布包门禁、Trace 回执关联与在途实例版本冻结
ALTER TABLE platform_admin.model_definition
    ADD COLUMN IF NOT EXISTS config_revision INTEGER NOT NULL DEFAULT 1;

ALTER TABLE workflow_center.wf_instance
    ADD COLUMN IF NOT EXISTS frozen_dependencies JSONB NOT NULL DEFAULT '{}'::jsonb;

CREATE TABLE IF NOT EXISTS platform_admin.model_config_snapshot (
    id                    UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id             VARCHAR(64)  NOT NULL DEFAULT 'default',
    model_definition_id   UUID         NOT NULL,
    config_revision       INTEGER      NOT NULL,
    provider_id           UUID         NOT NULL,
    provider_type         VARCHAR(32)  NOT NULL DEFAULT 'OPENAI_COMPATIBLE',
    base_url              VARCHAR(512) NOT NULL DEFAULT '',
    api_key_enc           TEXT         NOT NULL DEFAULT '',
    model_name            VARCHAR(128) NOT NULL,
    model_type            VARCHAR(32)  NOT NULL DEFAULT 'CHAT',
    supports_tool_calling BOOLEAN      NOT NULL DEFAULT TRUE,
    supports_thinking     BOOLEAN      NOT NULL DEFAULT FALSE,
    context_window        INT          NOT NULL DEFAULT 32768,
    max_output_tokens     INT,
    timeout_ms            INT          NOT NULL DEFAULT 30000,
    max_retries           INT          NOT NULL DEFAULT 2,
    config_digest         VARCHAR(64)  NOT NULL DEFAULT '',
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_model_config_snapshot_rev
    ON platform_admin.model_config_snapshot (model_definition_id, config_revision);

CREATE TABLE IF NOT EXISTS platform_admin.release_candidate_bundle (
    id                     UUID             PRIMARY KEY DEFAULT uuidv7(),
    tenant_id              VARCHAR(64)      NOT NULL DEFAULT 'default',
    pilot_code             VARCHAR(100)     NOT NULL,
    bundle_version         INTEGER          NOT NULL,
    agent_app_id           UUID,
    agent_app_version_id   UUID,
    workflow_definition_id UUID,
    workflow_version       INTEGER,
    model_definition_id    UUID,
    model_snapshot_id      UUID,
    model_config_revision  INTEGER,
    prompt_snapshot        TEXT             NOT NULL DEFAULT '',
    action_contract_digest VARCHAR(64)      NOT NULL DEFAULT '',
    bundle_fingerprint     VARCHAR(64)      NOT NULL,
    status                 VARCHAR(32)      NOT NULL DEFAULT 'CANDIDATE',
    last_eval_run_id       UUID,
    eval_pass_rate         DOUBLE PRECISION,
    activated_at           TIMESTAMPTZ,
    activated_by           VARCHAR(64),
    created_by             VARCHAR(64)      NOT NULL DEFAULT 'system',
    created_at             TIMESTAMPTZ      NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMPTZ      NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_release_bundle_pilot_version
    ON platform_admin.release_candidate_bundle (tenant_id, pilot_code, bundle_version);

CREATE UNIQUE INDEX IF NOT EXISTS uk_release_bundle_active_pilot
    ON platform_admin.release_candidate_bundle (tenant_id, pilot_code)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS platform_admin.eval_run (
    id                 UUID             PRIMARY KEY DEFAULT uuidv7(),
    tenant_id          VARCHAR(64)      NOT NULL DEFAULT 'default',
    bundle_id          UUID             NOT NULL,
    bundle_fingerprint VARCHAR(64)      NOT NULL,
    total_cases        INTEGER          NOT NULL DEFAULT 0,
    passed_cases       INTEGER          NOT NULL DEFAULT 0,
    pass_rate          DOUBLE PRECISION NOT NULL DEFAULT 0,
    threshold          DOUBLE PRECISION NOT NULL DEFAULT 0.9,
    passed             BOOLEAN          NOT NULL DEFAULT FALSE,
    detail_json        JSONB            NOT NULL DEFAULT '[]'::jsonb,
    created_by         VARCHAR(64)      NOT NULL DEFAULT 'system',
    created_at         TIMESTAMPTZ      NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_eval_run_bundle
    ON platform_admin.eval_run (tenant_id, bundle_id, created_at DESC);

CREATE TABLE IF NOT EXISTS platform_admin.agent_trace_receipt (
    id                  UUID        PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           VARCHAR(64) NOT NULL DEFAULT 'default',
    trace_id            VARCHAR(64) NOT NULL,
    run_id              VARCHAR(64) NOT NULL DEFAULT '',
    bundle_id           UUID,
    agent_version_id    UUID,
    model_snapshot_id   UUID,
    action_id           UUID,
    external_receipt_id VARCHAR(128),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_trace_receipt_trace
    ON platform_admin.agent_trace_receipt (tenant_id, trace_id);

-- Wave 1 G2：补齐受控外部动作执行与回写恢复巡检任务调度种子
INSERT INTO job_center.job_info
    (id, tenant_id, org_id, owner_user_id, job_code, job_name, job_group, executor_type, service_name, handler_name,
     job_param, schedule_type, schedule_conf, route_strategy, block_strategy, misfire_strategy,
     timeout_seconds, retry_count, alarm_user_ids, status, next_trigger_time, remark, created_by, updated_by)
VALUES
    ('50000000-0000-0000-0000-000000000003',
     'default',
     '30000000-0000-0000-0000-000000000001',
     '10000000-0000-0000-0000-000000000001',
     'workflow_controlled_action_recovery',
     '受控外部动作执行与回写恢复巡检',
     'workflow',
     'BEAN',
     'cudx-workflow-service',
     'workflowControlledActionRecoveryJob',
     '{"batchSize":20}',
     'CRON',
     '0/30 * * * * ?',
     'FAILOVER',
     'DISCARD_LATER',
     'IGNORE',
     60,
     0,
     '10000000-0000-0000-0000-000000000001',
     1,
     NOW() + INTERVAL '1 minute',
     '每 30 秒巡检已审批待执行受控动作、租约过期/回调丢失的外部核对、待回写 Outbox 与已回写待续跑流程',
     'system',
     'system')
ON CONFLICT (id) DO NOTHING;

-- Wave 1 G1/G2 复查加固：补齐受控动作专属权限种子与试点业务单据状态回写表
INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, link_type, external_url, icon, visible, status, sort_order)
VALUES
    ('wf:action:execute', '执行受控动作', 'BUTTON', 'menu:workflow:start', '', '', 'INTERNAL', '', '', TRUE, 'ACTIVE', 4522)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
VALUES
    ('default', 'ADMIN',     'wf:action:execute'),
    ('default', 'DEVELOPER', 'wf:action:execute')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

UPDATE system_admin.sys_permission
SET i18n_names = COALESCE(i18n_names, '{}'::jsonb) || jsonb_build_object('en-US', 'Execute Controlled Action')
WHERE perm_code = 'wf:action:execute'
  AND NOT (COALESCE(i18n_names, '{}'::jsonb) ? 'en-US');

CREATE TABLE IF NOT EXISTS workflow_center.wf_biz_document_status (
    id                       UUID        PRIMARY KEY DEFAULT uuidv7(),
    tenant_id                VARCHAR(64) NOT NULL DEFAULT 'default',
    org_id                   UUID,
    biz_object_type          VARCHAR(64) NOT NULL DEFAULT 'ORDER',
    biz_object_id            VARCHAR(128) NOT NULL,
    biz_object_version       VARCHAR(64) NOT NULL DEFAULT '',
    business_status          VARCHAR(64) NOT NULL DEFAULT 'CONFIRMED_EFFECTIVE',
    last_instance_id         UUID,
    last_action_id           UUID        NOT NULL,
    last_action_code         VARCHAR(128) NOT NULL DEFAULT '',
    last_external_receipt_id VARCHAR(128) NOT NULL DEFAULT '',
    payload_snapshot         JSONB       NOT NULL DEFAULT '{}'::jsonb,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_biz_document_status_obj
    ON workflow_center.wf_biz_document_status (tenant_id, biz_object_type, biz_object_id);

-- Wave 1 G1 P0：受控动作创建时固化来源 Agent 与节点执行 ID，杜绝并行多 Agent 分支串权
ALTER TABLE workflow_center.wf_controlled_action
    ADD COLUMN IF NOT EXISTS source_agent_app_id       UUID,
    ADD COLUMN IF NOT EXISTS source_agent_app_code     VARCHAR(128),
    ADD COLUMN IF NOT EXISTS source_agent_node_exec_id UUID;
