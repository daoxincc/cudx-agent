-- =====================================================================
-- CUDX Agent 统一数据库初始化脚本（PostgreSQL 18 + pgvector）
-- 特性：
--   1. 一条脚本完成全部扩展、Schema、表结构、索引及初始种子数据初始化
--   2. 全表严格无物理外键（关联完整性由应用层事务保障）
--   3. 全表主键统一使用 PostgreSQL 18 原生内置 uuidv7()（RFC 9562 时间有序 UUIDv7）
--   4. 全程幂等设计（IF NOT EXISTS / ON CONFLICT DO NOTHING），支持安全重复执行
-- =====================================================================

BEGIN;

-- =====================================================================
-- 0. 扩展与逻辑 Schema 隔离
-- =====================================================================
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE SCHEMA IF NOT EXISTS platform_admin;
CREATE SCHEMA IF NOT EXISTS system_admin;
CREATE SCHEMA IF NOT EXISTS agent_runtime;
CREATE SCHEMA IF NOT EXISTS retrieval;
CREATE SCHEMA IF NOT EXISTS audit_center;
CREATE SCHEMA IF NOT EXISTS file_storage;
CREATE SCHEMA IF NOT EXISTS auth_center;
CREATE SCHEMA IF NOT EXISTS notify_center;
CREATE SCHEMA IF NOT EXISTS job_center;
CREATE SCHEMA IF NOT EXISTS workflow_center;

-- =====================================================================
-- 1. platform_admin（模型供应商与模型定义）
-- =====================================================================
CREATE TABLE IF NOT EXISTS platform_admin.model_provider (
    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    name              VARCHAR(128) NOT NULL,
    provider_type     VARCHAR(32)  NOT NULL, -- OPENAI_COMPATIBLE / OLLAMA / TEI
    base_url          VARCHAR(512) NOT NULL,
    health_check_path VARCHAR(256),          -- 可选自定义健康检查相对路径（留空按协议默认探测）
    api_key           VARCHAR(512),
    extra_headers     JSONB        NOT NULL DEFAULT '{}'::jsonb,
    timeout_ms        INT          NOT NULL DEFAULT 30000,
    max_retries       INT          NOT NULL DEFAULT 2,
    enabled           BOOLEAN      NOT NULL DEFAULT TRUE,
    health_status     VARCHAR(32)  NOT NULL DEFAULT 'UNKNOWN',
    last_checked_at   TIMESTAMPTZ,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

ALTER TABLE platform_admin.model_provider
    ADD COLUMN IF NOT EXISTS health_check_path VARCHAR(256);

CREATE TABLE IF NOT EXISTS platform_admin.model_definition (
    id                    UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id             VARCHAR(64)  NOT NULL DEFAULT 'default',
    provider_id           UUID         NOT NULL,
    model_name            VARCHAR(128) NOT NULL,
    display_name          VARCHAR(128) NOT NULL,
    model_type            VARCHAR(32)  NOT NULL DEFAULT 'CHAT', -- CHAT / EMBEDDING / RERANK
    supports_tool_calling BOOLEAN      NOT NULL DEFAULT TRUE,
    supports_thinking     BOOLEAN      NOT NULL DEFAULT FALSE,
    context_window        INT          NOT NULL DEFAULT 32768,
    max_output_tokens     INT,
    default_params        JSONB          NOT NULL DEFAULT '{}'::jsonb,
    input_price_per_1k    NUMERIC(12,6)  NOT NULL DEFAULT 0,
    output_price_per_1k   NUMERIC(12,6)  NOT NULL DEFAULT 0,
    cached_price_per_1k   NUMERIC(12,6)  NOT NULL DEFAULT 0,
    currency              VARCHAR(16)    NOT NULL DEFAULT 'CNY',
    rate_limit_rpm        INT            NOT NULL DEFAULT 0,
    rate_limit_tpm        INT            NOT NULL DEFAULT 0,
    is_default            BOOLEAN        NOT NULL DEFAULT FALSE,
    enabled               BOOLEAN        NOT NULL DEFAULT TRUE,
    config_revision       INTEGER        NOT NULL DEFAULT 1,
    created_at            TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

-- 存量库幂等升级：补齐模型配置修订号列（Wave 1 G3）
ALTER TABLE platform_admin.model_definition
    ADD COLUMN IF NOT EXISTS config_revision INTEGER NOT NULL DEFAULT 1;

-- 不可变模型与供应商配置快照表（Wave 1 G3：评测、运行与回退均按 snapshot_id 加载）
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

-- 不可变候选发布包表（Wave 1 G3：试点唯一生效配置入口，评测/激活/回退共用同一 bundle）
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
    status                 VARCHAR(32)      NOT NULL DEFAULT 'CANDIDATE', -- CANDIDATE / EVAL_PASSED / EVAL_FAILED / ACTIVE / ROLLED_BACK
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

-- 首版发布门禁评测记录表（Wave 1 G3：强绑定 bundle_id 与 bundle_fingerprint）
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

-- Trace 与外部动作回执事后补记关联表（Wave 1 G3）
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

-- 幂等补齐已有环境的新增字段（Phase 1 模型治理）
ALTER TABLE platform_admin.model_provider ADD COLUMN IF NOT EXISTS timeout_ms INT NOT NULL DEFAULT 30000;
ALTER TABLE platform_admin.model_provider ADD COLUMN IF NOT EXISTS max_retries INT NOT NULL DEFAULT 2;
ALTER TABLE platform_admin.model_definition ADD COLUMN IF NOT EXISTS input_price_per_1k NUMERIC(12,6) NOT NULL DEFAULT 0;
ALTER TABLE platform_admin.model_definition ADD COLUMN IF NOT EXISTS output_price_per_1k NUMERIC(12,6) NOT NULL DEFAULT 0;
ALTER TABLE platform_admin.model_definition ADD COLUMN IF NOT EXISTS cached_price_per_1k NUMERIC(12,6) NOT NULL DEFAULT 0;
ALTER TABLE platform_admin.model_definition ADD COLUMN IF NOT EXISTS currency VARCHAR(16) NOT NULL DEFAULT 'CNY';
ALTER TABLE platform_admin.model_definition ADD COLUMN IF NOT EXISTS rate_limit_rpm INT NOT NULL DEFAULT 0;
ALTER TABLE platform_admin.model_definition ADD COLUMN IF NOT EXISTS rate_limit_tpm INT NOT NULL DEFAULT 0;
ALTER TABLE platform_admin.model_definition ADD COLUMN IF NOT EXISTS max_output_tokens INT;

CREATE INDEX IF NOT EXISTS idx_model_def_provider
    ON platform_admin.model_definition(provider_id);

-- Prompt 模板主表
CREATE TABLE IF NOT EXISTS platform_admin.prompt_template (
    id                   UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id            VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id               UUID,
    code                 VARCHAR(128) NOT NULL,
    name                 VARCHAR(128) NOT NULL,
    category             VARCHAR(64)  NOT NULL DEFAULT 'GENERAL',
    description          TEXT         NOT NULL DEFAULT '',
    published_version_id UUID,
    status               VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE', -- ACTIVE / ARCHIVED
    created_by           VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, code)
);

CREATE INDEX IF NOT EXISTS idx_prompt_tpl_tenant
    ON platform_admin.prompt_template(tenant_id, updated_at DESC);

-- Prompt 不可变版本表
CREATE TABLE IF NOT EXISTS platform_admin.prompt_version (
    id                   UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id            VARCHAR(64)  NOT NULL DEFAULT 'default',
    template_id          UUID         NOT NULL,
    version_no           INT          NOT NULL DEFAULT 1,
    system_prompt        TEXT         NOT NULL DEFAULT '',
    user_prompt_template TEXT         NOT NULL DEFAULT '',
    variables_schema     JSONB        NOT NULL DEFAULT '[]'::jsonb,
    model_params         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    change_log           VARCHAR(512) NOT NULL DEFAULT '',
    published_at         TIMESTAMPTZ,
    created_by           VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_prompt_ver_tpl
    ON platform_admin.prompt_version(template_id, version_no DESC);

-- 企业级 Agent 应用主表
CREATE TABLE IF NOT EXISTS platform_admin.agent_app (
    id                   UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id            VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id               UUID,
    app_code             VARCHAR(128) NOT NULL,
    name                 VARCHAR(128) NOT NULL,
    icon                 VARCHAR(64)  NOT NULL DEFAULT 'Cpu',
    description          TEXT         NOT NULL DEFAULT '',
    mode                 VARCHAR(32)  NOT NULL DEFAULT 'REACT', -- REACT / GRAPH / MULTI_AGENT
    visibility           VARCHAR(32)  NOT NULL DEFAULT 'TENANT', -- PRIVATE / ORG / TENANT
    published_version_id UUID,
    status               VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE', -- ACTIVE / DISABLED
    created_by           VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, app_code)
);

CREATE INDEX IF NOT EXISTS idx_agent_app_tenant
    ON platform_admin.agent_app(tenant_id, updated_at DESC);

-- Agent 应用版本快照表（草稿可编辑，已发布版本不可变）
CREATE TABLE IF NOT EXISTS platform_admin.agent_app_version (
    id                     UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id              VARCHAR(64)  NOT NULL DEFAULT 'default',
    app_id                 UUID         NOT NULL,
    version_no             INT          NOT NULL DEFAULT 0,
    is_draft               BOOLEAN      NOT NULL DEFAULT TRUE,
    model_definition_id    UUID,
    prompt_version_id      UUID,
    system_prompt_override TEXT         NOT NULL DEFAULT '',
    tool_ids               JSONB        NOT NULL DEFAULT '[]'::jsonb,
    mcp_server_ids         JSONB        NOT NULL DEFAULT '[]'::jsonb,
    skill_names            JSONB        NOT NULL DEFAULT '[]'::jsonb,
    kb_ids                 JSONB        NOT NULL DEFAULT '[]'::jsonb,
    memory_config          JSONB        NOT NULL DEFAULT '{"enabled":true,"rollingSummary":true,"longTermMemory":true}'::jsonb,
    guardrail_config       JSONB        NOT NULL DEFAULT '{"webSearchEnabled":false}'::jsonb,
    graph_dsl              JSONB        NOT NULL DEFAULT '{}'::jsonb,
    opening_statement      TEXT         NOT NULL DEFAULT '',
    suggested_questions    JSONB        NOT NULL DEFAULT '[]'::jsonb,
    published_at           TIMESTAMPTZ,
    created_by             VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_agent_app_ver_app
    ON platform_admin.agent_app_version(app_id, is_draft DESC, version_no DESC);

-- Agent 应用历史重复正式版本重编号审计映射表（DEP-01：保留旧号到新号映射便于追溯）
CREATE TABLE IF NOT EXISTS platform_admin.agent_app_version_renumber_log (
    id             UUID        PRIMARY KEY DEFAULT uuidv7(),
    app_id         UUID        NOT NULL,
    version_id     UUID        NOT NULL,
    old_version_no INT         NOT NULL,
    new_version_no INT         NOT NULL,
    migrated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_agent_app_ver_renumber_ver UNIQUE (version_id)
);

-- 幂等清理历史重复正式版本号（优先保留已发布指针或最新记录，主键 id 不变确保发布指针与资产关联无损）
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

-- 防止同一应用并发发布产生重复正式版本号
CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_app_version_published_no
    ON platform_admin.agent_app_version(app_id, version_no)
    WHERE is_draft = FALSE;

-- Agent 应用版本多对多资产绑定表（3NF，支持按资产反向查询引用关系与有序读取）
CREATE TABLE IF NOT EXISTS platform_admin.agent_app_version_asset (
    id         UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id  VARCHAR(64)  NOT NULL DEFAULT 'default',
    app_id     UUID         NOT NULL,
    version_id UUID         NOT NULL,
    asset_type VARCHAR(32)  NOT NULL, -- KB / TOOL / MCP / SKILL
    asset_id   VARCHAR(128) NOT NULL,
    sort_order INT          NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_agent_app_version_asset UNIQUE (version_id, asset_type, asset_id)
);

CREATE INDEX IF NOT EXISTS idx_agent_app_ver_asset_ver
    ON platform_admin.agent_app_version_asset(version_id, asset_type, sort_order);
CREATE INDEX IF NOT EXISTS idx_agent_app_ver_asset_lookup
    ON platform_admin.agent_app_version_asset(tenant_id, asset_type, asset_id);

-- 幂等回填历史 agent_app_version JSONB 数组中的多对多资产绑定至关联表
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'platform_admin' AND table_name = 'agent_app_version' AND column_name = 'kb_ids'
    ) THEN
        INSERT INTO platform_admin.agent_app_version_asset (id, tenant_id, app_id, version_id, asset_type, asset_id, sort_order, created_at)
        SELECT uuidv7(), v.tenant_id, v.app_id, v.id, 'KB', elem.val, (elem.ord - 1)::int, v.created_at
        FROM platform_admin.agent_app_version v
        CROSS JOIN LATERAL jsonb_array_elements_text(COALESCE(v.kb_ids, '[]'::jsonb)) WITH ORDINALITY AS elem(val, ord)
        WHERE elem.val IS NOT NULL AND btrim(elem.val) <> ''
        ON CONFLICT (version_id, asset_type, asset_id) DO NOTHING;

        INSERT INTO platform_admin.agent_app_version_asset (id, tenant_id, app_id, version_id, asset_type, asset_id, sort_order, created_at)
        SELECT uuidv7(), v.tenant_id, v.app_id, v.id, 'TOOL', elem.val, (elem.ord - 1)::int, v.created_at
        FROM platform_admin.agent_app_version v
        CROSS JOIN LATERAL jsonb_array_elements_text(COALESCE(v.tool_ids, '[]'::jsonb)) WITH ORDINALITY AS elem(val, ord)
        WHERE elem.val IS NOT NULL AND btrim(elem.val) <> ''
        ON CONFLICT (version_id, asset_type, asset_id) DO NOTHING;

        INSERT INTO platform_admin.agent_app_version_asset (id, tenant_id, app_id, version_id, asset_type, asset_id, sort_order, created_at)
        SELECT uuidv7(), v.tenant_id, v.app_id, v.id, 'MCP', elem.val, (elem.ord - 1)::int, v.created_at
        FROM platform_admin.agent_app_version v
        CROSS JOIN LATERAL jsonb_array_elements_text(COALESCE(v.mcp_server_ids, '[]'::jsonb)) WITH ORDINALITY AS elem(val, ord)
        WHERE elem.val IS NOT NULL AND btrim(elem.val) <> ''
        ON CONFLICT (version_id, asset_type, asset_id) DO NOTHING;

        INSERT INTO platform_admin.agent_app_version_asset (id, tenant_id, app_id, version_id, asset_type, asset_id, sort_order, created_at)
        SELECT uuidv7(), v.tenant_id, v.app_id, v.id, 'SKILL', elem.val, (elem.ord - 1)::int, v.created_at
        FROM platform_admin.agent_app_version v
        CROSS JOIN LATERAL jsonb_array_elements_text(COALESCE(v.skill_names, '[]'::jsonb)) WITH ORDINALITY AS elem(val, ord)
        WHERE elem.val IS NOT NULL AND btrim(elem.val) <> ''
        ON CONFLICT (version_id, asset_type, asset_id) DO NOTHING;
    END IF;
END $$;

-- 统一角色资产白名单授权表（AGENT / TOOL / MCP / KB / SKILL）
CREATE TABLE IF NOT EXISTS platform_admin.role_asset_grant (
    id         UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id  VARCHAR(64)  NOT NULL DEFAULT 'default',
    role_code  VARCHAR(64)  NOT NULL,
    asset_type VARCHAR(32)  NOT NULL,
    asset_id   VARCHAR(128) NOT NULL,
    created_by VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, role_code, asset_type, asset_id)
);

-- 存量库幂等升级：旧版 granted_by 列迁移至 created_by，保留历史操作人记录
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'platform_admin' AND table_name = 'role_asset_grant' AND column_name = 'granted_by'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'platform_admin' AND table_name = 'role_asset_grant' AND column_name = 'created_by'
    ) THEN
        ALTER TABLE platform_admin.role_asset_grant RENAME COLUMN granted_by TO created_by;
    ELSIF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'platform_admin' AND table_name = 'role_asset_grant' AND column_name = 'granted_by'
    ) AND EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'platform_admin' AND table_name = 'role_asset_grant' AND column_name = 'created_by'
    ) THEN
        UPDATE platform_admin.role_asset_grant
        SET created_by = granted_by
        WHERE (created_by IS NULL OR created_by = '' OR created_by = 'system')
          AND granted_by IS NOT NULL AND granted_by <> '';
        ALTER TABLE platform_admin.role_asset_grant DROP COLUMN granted_by;
    ELSE
        ALTER TABLE platform_admin.role_asset_grant
            ADD COLUMN IF NOT EXISTS created_by VARCHAR(64) NOT NULL DEFAULT 'system';
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_role_asset_grant_lookup
    ON platform_admin.role_asset_grant(tenant_id, asset_type, asset_id);

-- AI Token 配额规则表（支持租户默认 / 组织 / 角色 / 个人 / 工作流组织池多级配额）
CREATE TABLE IF NOT EXISTS platform_admin.ai_token_quota_policy (
    id                  UUID           PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           VARCHAR(64)    NOT NULL DEFAULT 'default',
    scope_type          VARCHAR(32)    NOT NULL,
    target_id           VARCHAR(128)   NOT NULL,
    target_name         VARCHAR(128)   NOT NULL DEFAULT '',
    daily_token_limit   BIGINT         NOT NULL DEFAULT -1,
    monthly_token_limit BIGINT         NOT NULL DEFAULT -1,
    monthly_cost_limit  NUMERIC(12, 4) NOT NULL DEFAULT -1,
    exceed_action       VARCHAR(16)    NOT NULL DEFAULT 'BLOCK',
    warn_threshold_pct  INTEGER        NOT NULL DEFAULT 80,
    status              VARCHAR(16)    NOT NULL DEFAULT 'ACTIVE',
    remark              VARCHAR(256)   NOT NULL DEFAULT '',
    created_by          VARCHAR(64)    NOT NULL DEFAULT 'system',
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, scope_type, target_id)
);

CREATE INDEX IF NOT EXISTS idx_ai_quota_policy_lookup
    ON platform_admin.ai_token_quota_policy(tenant_id, status, scope_type);

-- AI Token 周期用量汇总账本（日/月原子累加，支撑看板排行与缓存冷启动恢复）
CREATE TABLE IF NOT EXISTS platform_admin.ai_token_usage_ledger (
    id                UUID           PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         VARCHAR(64)    NOT NULL DEFAULT 'default',
    usage_scene       VARCHAR(16)    NOT NULL,
    owner_type        VARCHAR(16)    NOT NULL,
    owner_id          VARCHAR(128)   NOT NULL,
    owner_name        VARCHAR(128)   NOT NULL DEFAULT '',
    period_type       VARCHAR(16)    NOT NULL,
    period_key        VARCHAR(16)    NOT NULL,
    prompt_tokens     BIGINT         NOT NULL DEFAULT 0,
    completion_tokens BIGINT         NOT NULL DEFAULT 0,
    cached_tokens     BIGINT         NOT NULL DEFAULT 0,
    total_tokens      BIGINT         NOT NULL DEFAULT 0,
    estimated_cost    NUMERIC(12, 6) NOT NULL DEFAULT 0,
    request_count     INTEGER        NOT NULL DEFAULT 0,
    warned            BOOLEAN        NOT NULL DEFAULT FALSE,
    updated_at        TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, usage_scene, owner_type, owner_id, period_type, period_key)
);

CREATE INDEX IF NOT EXISTS idx_ai_usage_ledger_period
    ON platform_admin.ai_token_usage_ledger(tenant_id, usage_scene, period_type, period_key);

-- AI Token 逐笔消耗明细流水表（支撑按人、按成本组织、按流程、按模型多维统计）
CREATE TABLE IF NOT EXISTS platform_admin.ai_token_usage_log (
    id                  UUID           PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           VARCHAR(64)    NOT NULL DEFAULT 'default',
    usage_scene         VARCHAR(16)    NOT NULL,
    cost_org_id         UUID,
    cost_org_name       VARCHAR(128)   NOT NULL DEFAULT '',
    user_id             VARCHAR(128)   NOT NULL DEFAULT '',
    username            VARCHAR(128)   NOT NULL DEFAULT '',
    biz_type            VARCHAR(32)    NOT NULL DEFAULT '',
    biz_id              VARCHAR(128)   NOT NULL DEFAULT '',
    biz_name            VARCHAR(256)   NOT NULL DEFAULT '',
    run_id              VARCHAR(64)    NOT NULL DEFAULT '',
    trace_id            VARCHAR(128)   NOT NULL DEFAULT '',
    model_definition_id UUID,
    model_name          VARCHAR(128)   NOT NULL DEFAULT '',
    provider_type       VARCHAR(32)    NOT NULL DEFAULT '',
    prompt_tokens       BIGINT         NOT NULL DEFAULT 0,
    completion_tokens   BIGINT         NOT NULL DEFAULT 0,
    cached_tokens       BIGINT         NOT NULL DEFAULT 0,
    total_tokens        BIGINT         NOT NULL DEFAULT 0,
    estimated_cost      NUMERIC(12, 6) NOT NULL DEFAULT 0,
    latency_ms          BIGINT         NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ai_usage_log_time
    ON platform_admin.ai_token_usage_log(tenant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_ai_usage_log_org
    ON platform_admin.ai_token_usage_log(tenant_id, cost_org_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_ai_usage_log_user
    ON platform_admin.ai_token_usage_log(tenant_id, user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_ai_usage_log_scene
    ON platform_admin.ai_token_usage_log(tenant_id, usage_scene, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS uk_ai_token_usage_log_run_id
    ON platform_admin.ai_token_usage_log(tenant_id, run_id)
    WHERE run_id IS NOT NULL AND run_id <> '';

-- =====================================================================
-- 2. system_admin（用户、角色、菜单按钮权限、技能授权、组织机构）
-- =====================================================================
CREATE TABLE IF NOT EXISTS system_admin.sys_user (
    id                 UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id          VARCHAR(64)  NOT NULL DEFAULT 'default',
    username           VARCHAR(64)  NOT NULL UNIQUE,
    password_hash      VARCHAR(256) NOT NULL,
    nickname           VARCHAR(128) NOT NULL,
    email              VARCHAR(128) NOT NULL DEFAULT '',
    status             VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE', -- ACTIVE / DISABLED
    last_active_org_id UUID,                                   -- 上次激活的组织机构 ID（切换组织持久化，重登优先恢复）
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS system_admin.sys_role (
    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
    role_code   VARCHAR(64)  NOT NULL UNIQUE,
    role_name   VARCHAR(128) NOT NULL,
    description TEXT         NOT NULL DEFAULT '',
    is_admin    BOOLEAN      NOT NULL DEFAULT FALSE,
    data_scope  VARCHAR(32)  NOT NULL DEFAULT 'ORG_AND_CHILD', -- ALL / CUSTOM / ORG_AND_CHILD / ORG / SELF
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS system_admin.sys_permission (
    id          UUID          PRIMARY KEY DEFAULT uuidv7(),
    perm_code   VARCHAR(128)  NOT NULL UNIQUE,
    perm_name   VARCHAR(128)  NOT NULL,
    perm_type   VARCHAR(32)   NOT NULL DEFAULT 'MENU', -- DIR / MENU / BUTTON
    parent_code VARCHAR(128)  NOT NULL DEFAULT '',
    route_path  VARCHAR(128)  NOT NULL DEFAULT '',
    component   VARCHAR(128)  NOT NULL DEFAULT '',
    link_type   VARCHAR(16)   NOT NULL DEFAULT 'INTERNAL', -- INTERNAL / IFRAME / EXTERNAL
    link_url    VARCHAR(1024) NOT NULL DEFAULT '',
    icon        VARCHAR(64)   NOT NULL DEFAULT '',
    visible     BOOLEAN       NOT NULL DEFAULT TRUE,
    status      VARCHAR(32)   NOT NULL DEFAULT 'ACTIVE',
    sort_order  INT           NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

-- 存量库幂等升级：确保外链与多语言标签列先于后续权限种子写入存在
ALTER TABLE system_admin.sys_permission
    ADD COLUMN IF NOT EXISTS link_type   VARCHAR(16)   NOT NULL DEFAULT 'INTERNAL',
    ADD COLUMN IF NOT EXISTS link_url    VARCHAR(1024) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS i18n_labels JSONB         NOT NULL DEFAULT '{}'::jsonb;

CREATE TABLE IF NOT EXISTS system_admin.sys_user_assignment (
    id             UUID        PRIMARY KEY DEFAULT uuidv7(),
    tenant_id      VARCHAR(64) NOT NULL DEFAULT 'default',
    user_id        UUID        NOT NULL,
    org_id         UUID        NOT NULL,
    role_code      VARCHAR(64) NOT NULL,
    position_title VARCHAR(64) NOT NULL DEFAULT '',
    is_primary     BOOLEAN     NOT NULL DEFAULT FALSE,
    status         VARCHAR(32) NOT NULL DEFAULT 'ACTIVE', -- ACTIVE / DISABLED
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, user_id, org_id, role_code)
);

CREATE INDEX IF NOT EXISTS idx_sys_assignment_user_org
    ON system_admin.sys_user_assignment(tenant_id, user_id, org_id, status);
CREATE INDEX IF NOT EXISTS idx_sys_assignment_org
    ON system_admin.sys_user_assignment(tenant_id, org_id);

CREATE TABLE IF NOT EXISTS system_admin.sys_role_org_scope (
    id         UUID        PRIMARY KEY DEFAULT uuidv7(),
    tenant_id  VARCHAR(64) NOT NULL DEFAULT 'default',
    role_code  VARCHAR(64) NOT NULL,
    org_id     UUID        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, role_code, org_id)
);

CREATE INDEX IF NOT EXISTS idx_sys_role_org_scope_role
    ON system_admin.sys_role_org_scope(tenant_id, role_code);

CREATE TABLE IF NOT EXISTS system_admin.sys_role_permission (
    id         UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id  VARCHAR(64)  NOT NULL DEFAULT 'default',
    role_code  VARCHAR(64)  NOT NULL,
    perm_code  VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, role_code, perm_code)
);

CREATE INDEX IF NOT EXISTS idx_sys_role_perm_role
    ON system_admin.sys_role_permission(tenant_id, role_code);

CREATE TABLE IF NOT EXISTS system_admin.sys_role_skill_grant (
    id         UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id  VARCHAR(64)  NOT NULL DEFAULT 'default',
    role_code  VARCHAR(64)  NOT NULL,
    skill_name VARCHAR(128) NOT NULL,
    created_by VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, role_code, skill_name)
);

-- 存量库幂等升级：旧版 granted_by 列迁移至 created_by，保留历史操作人记录
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'system_admin' AND table_name = 'sys_role_skill_grant' AND column_name = 'granted_by'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'system_admin' AND table_name = 'sys_role_skill_grant' AND column_name = 'created_by'
    ) THEN
        ALTER TABLE system_admin.sys_role_skill_grant RENAME COLUMN granted_by TO created_by;
    ELSIF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'system_admin' AND table_name = 'sys_role_skill_grant' AND column_name = 'granted_by'
    ) AND EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'system_admin' AND table_name = 'sys_role_skill_grant' AND column_name = 'created_by'
    ) THEN
        UPDATE system_admin.sys_role_skill_grant
        SET created_by = granted_by
        WHERE (created_by IS NULL OR created_by = '' OR created_by = 'system')
          AND granted_by IS NOT NULL AND granted_by <> '';
        ALTER TABLE system_admin.sys_role_skill_grant DROP COLUMN granted_by;
    ELSE
        ALTER TABLE system_admin.sys_role_skill_grant
            ADD COLUMN IF NOT EXISTS created_by VARCHAR(64) NOT NULL DEFAULT 'system';
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_sys_role_skill_grant_role
    ON system_admin.sys_role_skill_grant(tenant_id, role_code);

CREATE TABLE IF NOT EXISTS system_admin.sys_org (
    id         UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id  VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_code   VARCHAR(64)  NOT NULL UNIQUE,
    org_name   VARCHAR(128) NOT NULL,
    parent_id  UUID,
    parent_ids TEXT         NOT NULL DEFAULT '',
    leader_id  UUID,
    phone      VARCHAR(32)  NOT NULL DEFAULT '',
    email      VARCHAR(128) NOT NULL DEFAULT '',
    sort_order INT          NOT NULL DEFAULT 0,
    status     VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    remark     TEXT         NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_sys_org_parent
    ON system_admin.sys_org(tenant_id, parent_id);
CREATE INDEX IF NOT EXISTS idx_sys_org_sort
    ON system_admin.sys_org(tenant_id, sort_order);
CREATE INDEX IF NOT EXISTS idx_sys_org_leader
    ON system_admin.sys_org(tenant_id, leader_id);

-- =====================================================================
-- 3. agent_runtime（会话、消息、检查点、长期记忆）
-- =====================================================================
CREATE TABLE IF NOT EXISTS agent_runtime.chat_session (
    id                   UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id            VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id               UUID,
    user_id              VARCHAR(64)  NOT NULL DEFAULT 'default_user',
    title                VARCHAR(256) NOT NULL DEFAULT '新对话',
    agent_app_id         UUID,
    agent_version_id     UUID,
    model_definition_id  UUID,
    web_search_enabled   BOOLEAN      NOT NULL DEFAULT FALSE,
    rolling_summary      TEXT,
    summary_until_msg_id UUID,
    is_pinned            BOOLEAN      NOT NULL DEFAULT FALSE,
    pinned_at            TIMESTAMPTZ,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_chat_session_user
    ON agent_runtime.chat_session(tenant_id, user_id, is_pinned DESC, pinned_at DESC NULLS LAST, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_chat_session_org
    ON agent_runtime.chat_session(tenant_id, org_id, user_id);

ALTER TABLE agent_runtime.chat_session ADD COLUMN IF NOT EXISTS agent_app_id UUID;
ALTER TABLE agent_runtime.chat_session ADD COLUMN IF NOT EXISTS agent_version_id UUID;

CREATE TABLE IF NOT EXISTS agent_runtime.chat_message (
    id                UUID        PRIMARY KEY DEFAULT uuidv7(),
    session_id        UUID        NOT NULL,
    role              VARCHAR(32) NOT NULL, -- USER / ASSISTANT / TOOL / SYSTEM
    content           TEXT        NOT NULL DEFAULT '',
    thinking_content  TEXT,
    thought_steps     JSONB       NOT NULL DEFAULT '[]'::jsonb,
    citations         JSONB       NOT NULL DEFAULT '[]'::jsonb,
    attachments       JSONB       NOT NULL DEFAULT '[]'::jsonb,
    prompt_tokens     BIGINT      NOT NULL DEFAULT 0,
    completion_tokens BIGINT      NOT NULL DEFAULT 0,
    cached_tokens     BIGINT      NOT NULL DEFAULT 0,
    status            VARCHAR(32) NOT NULL DEFAULT 'DONE', -- STREAMING / DONE / CANCELLED / ERROR
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_chat_message_session
    ON agent_runtime.chat_message(session_id, created_at ASC);

ALTER TABLE agent_runtime.chat_message ADD COLUMN IF NOT EXISTS prompt_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE agent_runtime.chat_message ADD COLUMN IF NOT EXISTS completion_tokens BIGINT NOT NULL DEFAULT 0;
ALTER TABLE agent_runtime.chat_message ADD COLUMN IF NOT EXISTS cached_tokens BIGINT NOT NULL DEFAULT 0;

-- 幂等回填历史 chat_message.token_usage JSONB 中的 Token 数值至标准 BIGINT 列
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'agent_runtime' AND table_name = 'chat_message' AND column_name = 'token_usage'
    ) THEN
        UPDATE agent_runtime.chat_message
        SET prompt_tokens     = COALESCE((token_usage->>'promptTokens')::bigint, 0),
            completion_tokens = COALESCE((token_usage->>'completionTokens')::bigint, 0),
            cached_tokens     = COALESCE((token_usage->>'cachedTokens')::bigint, 0)
        WHERE prompt_tokens = 0
          AND completion_tokens = 0
          AND cached_tokens = 0
          AND token_usage IS NOT NULL
          AND token_usage <> '{}'::jsonb;
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS agent_runtime.agent_run (
    run_id           VARCHAR(64) PRIMARY KEY,
    tenant_id        VARCHAR(64) NOT NULL DEFAULT 'default',
    user_id          VARCHAR(64) NOT NULL,
    session_id       UUID        NOT NULL,
    user_msg_id      UUID,
    assistant_msg_id UUID,
    node_id          VARCHAR(64) NOT NULL DEFAULT '',
    status           VARCHAR(32) NOT NULL DEFAULT 'RUNNING', -- RUNNING / WAITING_APPROVAL / DONE / CANCELLED / ERROR
    error_message    TEXT,
    heartbeat_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    started_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at      TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_agent_run_session_status
    ON agent_runtime.agent_run(session_id, status);
CREATE INDEX IF NOT EXISTS idx_agent_run_status_hb
    ON agent_runtime.agent_run(status, heartbeat_at);

CREATE TABLE IF NOT EXISTS agent_runtime.graph_checkpoint (
    thread_id            VARCHAR(128) NOT NULL,
    checkpoint_id        VARCHAR(128) NOT NULL,
    parent_checkpoint_id VARCHAR(128),
    node_name            VARCHAR(128),
    state_payload        JSONB        NOT NULL DEFAULT '{}'::jsonb,
    metadata             JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (thread_id, checkpoint_id)
);

CREATE TABLE IF NOT EXISTS agent_runtime.tool_execution_record (
    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    idempotency_key   VARCHAR(128) NOT NULL,
    run_id            VARCHAR(64)  NOT NULL,
    session_id        UUID,
    user_id           VARCHAR(64)  NOT NULL,
    endpoint_code     VARCHAR(100) NOT NULL,
    http_method       VARCHAR(16)  NOT NULL DEFAULT 'POST',
    params_json       JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status            VARCHAR(32)  NOT NULL DEFAULT 'RUNNING', -- PENDING_APPROVAL / APPROVED / REJECTED / RUNNING / SUCCEEDED / FAILED
    result_payload    TEXT,
    approved_by       VARCHAR(64),
    approved_at       TIMESTAMPTZ,
    reject_reason     VARCHAR(512),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_tool_exec_tenant_idem
    ON agent_runtime.tool_execution_record(tenant_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_tool_exec_run_status
    ON agent_runtime.tool_execution_record(run_id, status);
CREATE INDEX IF NOT EXISTS idx_tool_exec_user_pending
    ON agent_runtime.tool_execution_record(tenant_id, user_id, status, created_at DESC);

CREATE TABLE IF NOT EXISTS agent_runtime.long_term_memory (
    id                UUID        PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         VARCHAR(64) NOT NULL DEFAULT 'default',
    user_id           VARCHAR(64) NOT NULL DEFAULT 'default_user',
    agent_id          VARCHAR(64) NOT NULL DEFAULT 'default_agent',
    scope             VARCHAR(32) NOT NULL DEFAULT 'USER', -- USER / WORKSPACE / SESSION
    category          VARCHAR(32) NOT NULL DEFAULT 'FACT', -- PROFILE / FACT / EPISODIC
    content           TEXT        NOT NULL,
    embedding         VECTOR,
    importance        REAL        NOT NULL DEFAULT 0.5,
    source_session_id UUID,
    access_count      INT         NOT NULL DEFAULT 0,
    last_accessed_at  TIMESTAMPTZ,
    expires_at        TIMESTAMPTZ,
    status            VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ltm_user_status
    ON agent_runtime.long_term_memory(tenant_id, user_id, status);

-- =====================================================================
-- 4. retrieval（知识库、文档文件、混合检索文档分块）
-- =====================================================================
CREATE TABLE IF NOT EXISTS retrieval.knowledge_base (
    id                 UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id          VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id             UUID,
    user_id            VARCHAR(64)  NOT NULL DEFAULT 'default_user',
    name               VARCHAR(128) NOT NULL,
    description        TEXT         NOT NULL DEFAULT '',
    embedding_model_id UUID,
    rerank_model_id    UUID,
    embedding_dim      INT,
    visibility_scope   VARCHAR(32)  NOT NULL DEFAULT 'ORG',
    chunk_strategy     VARCHAR(32)  NOT NULL DEFAULT 'RECURSIVE', -- RECURSIVE / MARKDOWN / PARAGRAPH / FIXED / PARENT_CHILD
    chunk_delimiter    VARCHAR(64)  NOT NULL DEFAULT '',
    chunk_size         INT          NOT NULL DEFAULT 800,
    chunk_overlap      INT          NOT NULL DEFAULT 120,
    ingestion_config   JSONB        NOT NULL DEFAULT '{}'::jsonb,
    retrieval_config   JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_kb_tenant_org
    ON retrieval.knowledge_base(tenant_id, org_id);

ALTER TABLE retrieval.knowledge_base ADD COLUMN IF NOT EXISTS rerank_model_id UUID;
ALTER TABLE retrieval.knowledge_base ADD COLUMN IF NOT EXISTS embedding_dim INT;
ALTER TABLE retrieval.knowledge_base ADD COLUMN IF NOT EXISTS visibility_scope VARCHAR(32) NOT NULL DEFAULT 'ORG';
ALTER TABLE retrieval.knowledge_base ADD COLUMN IF NOT EXISTS ingestion_config JSONB NOT NULL DEFAULT '{}'::jsonb;
ALTER TABLE retrieval.knowledge_base ADD COLUMN IF NOT EXISTS retrieval_config JSONB NOT NULL DEFAULT '{}'::jsonb;

CREATE TABLE IF NOT EXISTS retrieval.document_file (
    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id        UUID,
    user_id       VARCHAR(64)  NOT NULL DEFAULT 'default_user',
    kb_id         UUID,
    session_id    UUID, -- 临时对话附件关联会话 ID（全局知识库文档为空）
    file_name     VARCHAR(256) NOT NULL,
    file_type     VARCHAR(64)  NOT NULL DEFAULT 'txt',
    file_size      BIGINT       NOT NULL DEFAULT 0,
    file_object_id UUID,
    storage_path   VARCHAR(512) NOT NULL DEFAULT '',
    content_hash  VARCHAR(128) NOT NULL DEFAULT '',
    parse_status  VARCHAR(32)  NOT NULL DEFAULT 'PENDING', -- PENDING / PARSING / READY / FAILED
    chunk_count   INT          NOT NULL DEFAULT 0,
    error_message TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

ALTER TABLE retrieval.document_file ADD COLUMN IF NOT EXISTS tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE retrieval.document_file ADD COLUMN IF NOT EXISTS org_id UUID;
ALTER TABLE retrieval.document_file ADD COLUMN IF NOT EXISTS user_id VARCHAR(64) NOT NULL DEFAULT 'default_user';
ALTER TABLE retrieval.document_file ADD COLUMN IF NOT EXISTS file_object_id UUID;

CREATE INDEX IF NOT EXISTS idx_doc_file_tenant_kb
    ON retrieval.document_file(tenant_id, kb_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_doc_file_kb
    ON retrieval.document_file(kb_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_doc_file_session
    ON retrieval.document_file(session_id, created_at DESC);

CREATE TABLE IF NOT EXISTS retrieval.document_chunk (
    id              UUID        PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       VARCHAR(64) NOT NULL DEFAULT 'default',
    org_id          UUID,
    kb_id           UUID,
    doc_id          UUID        NOT NULL,
    session_id      UUID,
    parent_chunk_id UUID,
    chunk_type      VARCHAR(16) NOT NULL DEFAULT 'STANDARD', -- STANDARD / PARENT / CHILD
    chunk_index     INT         NOT NULL,
    content         TEXT        NOT NULL,
    index_content   TEXT,
    metadata        JSONB       NOT NULL DEFAULT '{}'::jsonb,
    embedding       VECTOR,
    embedding_dim   INT,
    token_count     INT         NOT NULL DEFAULT 0,
    content_tsv     TSVECTOR,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS org_id UUID;
ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS parent_chunk_id UUID;
ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS chunk_type VARCHAR(16) NOT NULL DEFAULT 'STANDARD';
ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS index_content TEXT;
ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS embedding_dim INT;
ALTER TABLE retrieval.document_chunk ADD COLUMN IF NOT EXISTS token_count INT NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_doc_chunk_tenant_kb
    ON retrieval.document_chunk(tenant_id, kb_id);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_doc
    ON retrieval.document_chunk(doc_id, chunk_index ASC);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_kb
    ON retrieval.document_chunk(kb_id);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_parent
    ON retrieval.document_chunk(parent_chunk_id)
    WHERE parent_chunk_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_doc_chunk_tsv
    ON retrieval.document_chunk USING GIN (content_tsv);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_trgm
    ON retrieval.document_chunk USING GIN (content gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_emb_768_hnsw
    ON retrieval.document_chunk USING hnsw ((embedding::vector(768)) vector_cosine_ops)
    WHERE embedding_dim = 768;
CREATE INDEX IF NOT EXISTS idx_doc_chunk_emb_1024_hnsw
    ON retrieval.document_chunk USING hnsw ((embedding::vector(1024)) vector_cosine_ops)
    WHERE embedding_dim = 1024;
CREATE INDEX IF NOT EXISTS idx_doc_chunk_emb_1536_hnsw
    ON retrieval.document_chunk USING hnsw ((embedding::vector(1536)) vector_cosine_ops)
    WHERE embedding_dim = 1536;

UPDATE retrieval.document_chunk
SET embedding_dim = vector_dims(embedding)
WHERE embedding IS NOT NULL AND embedding_dim IS NULL;

-- 4.1 RAG 检索评测集、Query 标注、实验运行批次与 Top-20 候选归因明细（无物理外键）
CREATE TABLE IF NOT EXISTS retrieval.rag_eval_dataset (
    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id          UUID,
    user_id         VARCHAR(64)  NOT NULL DEFAULT 'system',
    kb_id           UUID         NOT NULL,
    name            VARCHAR(128) NOT NULL,
    description     TEXT         NOT NULL DEFAULT '',
    query_count     INT          NOT NULL DEFAULT 0,
    ood_count       INT          NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_rag_eval_dataset_tenant_kb
    ON retrieval.rag_eval_dataset (tenant_id, kb_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS retrieval.rag_eval_query (
    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
    dataset_id      UUID         NOT NULL,
    query_text      TEXT         NOT NULL,
    is_ood          BOOLEAN      NOT NULL DEFAULT FALSE,
    gold_doc_ids    JSONB        NOT NULL DEFAULT '[]'::jsonb,
    gold_doc_names  JSONB        NOT NULL DEFAULT '[]'::jsonb,
    gold_chunk_ids  JSONB        NOT NULL DEFAULT '[]'::jsonb,
    tags            JSONB        NOT NULL DEFAULT '[]'::jsonb,
    remark          TEXT         NOT NULL DEFAULT '',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_rag_eval_query_dataset
    ON retrieval.rag_eval_query (tenant_id, dataset_id, created_at ASC);

CREATE TABLE IF NOT EXISTS retrieval.rag_eval_run (
    id               UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id        VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id           UUID,
    user_id          VARCHAR(64)  NOT NULL DEFAULT 'system',
    dataset_id       UUID         NOT NULL,
    kb_id            UUID         NOT NULL,
    run_name         VARCHAR(128) NOT NULL,
    status           VARCHAR(32)  NOT NULL DEFAULT 'PENDING', -- PENDING / RUNNING / COMPLETED / CANCELLED / FAILED
    total_count      INT          NOT NULL DEFAULT 0,
    completed_count  INT          NOT NULL DEFAULT 0,
    trace_top_n      INT          NOT NULL DEFAULT 20,
    config_snapshot  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    summary_metrics  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    error_message    TEXT         NOT NULL DEFAULT '',
    started_at       TIMESTAMPTZ,
    finished_at      TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_rag_eval_run_tenant_dataset
    ON retrieval.rag_eval_run (tenant_id, dataset_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_rag_eval_run_tenant_kb
    ON retrieval.rag_eval_run (tenant_id, kb_id, created_at DESC);

CREATE TABLE IF NOT EXISTS retrieval.rag_eval_result (
    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    run_id            UUID         NOT NULL,
    dataset_id        UUID         NOT NULL,
    query_id          UUID         NOT NULL,
    query_text        TEXT         NOT NULL,
    is_ood            BOOLEAN      NOT NULL DEFAULT FALSE,
    gold_doc_ids      JSONB        NOT NULL DEFAULT '[]'::jsonb,
    gold_doc_names    JSONB        NOT NULL DEFAULT '[]'::jsonb,
    hit_at_1          DOUBLE PRECISION NOT NULL DEFAULT 0,
    hit_at_5          DOUBLE PRECISION NOT NULL DEFAULT 0,
    recall_at_10      DOUBLE PRECISION NOT NULL DEFAULT 0,
    mrr_at_10         DOUBLE PRECISION NOT NULL DEFAULT 0,
    ndcg_at_10        DOUBLE PRECISION NOT NULL DEFAULT 0,
    ood_rejected      BOOLEAN,
    latency_ms        BIGINT       NOT NULL DEFAULT 0,
    auto_error_type   VARCHAR(32)  NOT NULL DEFAULT 'PASS',
    human_error_type  VARCHAR(32),
    human_note        TEXT         NOT NULL DEFAULT '',
    reviewed          BOOLEAN      NOT NULL DEFAULT FALSE,
    route_metrics     JSONB        NOT NULL DEFAULT '{}'::jsonb,
    gold_trace        JSONB        NOT NULL DEFAULT '[]'::jsonb,
    top_candidates    JSONB        NOT NULL DEFAULT '[]'::jsonb,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_rag_eval_result_run_error
    ON retrieval.rag_eval_result (tenant_id, run_id, auto_error_type, reviewed);
CREATE INDEX IF NOT EXISTS idx_rag_eval_result_run_query
    ON retrieval.rag_eval_result (tenant_id, run_id, query_id);

-- =====================================================================
-- 5. audit_center（数据变更审计、Agent 全链路轨迹、实时告警、冷热归档）
-- =====================================================================
CREATE TABLE IF NOT EXISTS audit_center.audit_data_change (
    id             UUID         PRIMARY KEY DEFAULT uuidv7(),
    seq_no         BIGSERIAL    UNIQUE NOT NULL,
    tenant_id      VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id         UUID,
    biz_module     VARCHAR(64)  NOT NULL,
    biz_table      VARCHAR(128) NOT NULL,
    biz_id         VARCHAR(128),
    action         VARCHAR(32)  NOT NULL,
    actor_type     VARCHAR(32)  NOT NULL DEFAULT 'USER',
    actor_id       VARCHAR(128),
    actor_name     VARCHAR(128),
    actor_role     VARCHAR(256),
    trace_id       VARCHAR(128),
    session_id     VARCHAR(128),
    client_ip      VARCHAR(64),
    request_uri    VARCHAR(512),
    before_data    TEXT,
    after_data     TEXT,
    executed_sql   TEXT,
    affected_rows  INTEGER,
    reason         VARCHAR(512),
    ticket_no      VARCHAR(128),
    prev_hash      VARCHAR(64)  NOT NULL,
    record_hash    VARCHAR(64)  NOT NULL,
    archived       BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_audit_dc_created
    ON audit_center.audit_data_change(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_dc_trace
    ON audit_center.audit_data_change(trace_id);
CREATE INDEX IF NOT EXISTS idx_audit_dc_biz
    ON audit_center.audit_data_change(biz_module, biz_table, biz_id);
CREATE INDEX IF NOT EXISTS idx_audit_dc_actor
    ON audit_center.audit_data_change(actor_type, actor_name);
CREATE INDEX IF NOT EXISTS idx_audit_dc_org
    ON audit_center.audit_data_change(tenant_id, org_id, created_at DESC);

CREATE TABLE IF NOT EXISTS audit_center.audit_agent_trace (
    id               UUID           PRIMARY KEY DEFAULT uuidv7(),
    seq_no           BIGSERIAL      UNIQUE NOT NULL,
    tenant_id        VARCHAR(64)    NOT NULL DEFAULT 'default',
    org_id           UUID,
    session_id       VARCHAR(128),
    turn_id          VARCHAR(128),
    step_id          VARCHAR(128),
    step_type        VARCHAR(64)    NOT NULL,
    trace_id         VARCHAR(128),
    actor_id         VARCHAR(128),
    actor_name       VARCHAR(128),
    agent_name       VARCHAR(128),
    source_agent     VARCHAR(128),
    target_agent     VARCHAR(128),
    handoff_summary  TEXT,
    handoff_status   VARCHAR(32),
    tool_name        VARCHAR(128),
    tool_args        TEXT,
    tool_result      TEXT,
    risk_level       VARCHAR(32)    NOT NULL DEFAULT 'LOW',
    model_name       VARCHAR(128),
    prompt_version   VARCHAR(64),
    model_params     TEXT,
    input_tokens     INTEGER        DEFAULT 0,
    output_tokens    INTEGER        DEFAULT 0,
    total_tokens     INTEGER        DEFAULT 0,
    estimated_cost   NUMERIC(12, 6) DEFAULT 0,
    latency_ms       BIGINT         DEFAULT 0,
    status           VARCHAR(32)    NOT NULL DEFAULT 'SUCCESS',
    error_message    TEXT,
    approval_status  VARCHAR(32),
    approver_id      VARCHAR(128),
    approver_name    VARCHAR(128),
    approval_comment TEXT,
    guardrail_type   VARCHAR(64),
    blocked          BOOLEAN        NOT NULL DEFAULT FALSE,
    guardrail_detail TEXT,
    input_summary    TEXT,
    output_summary   TEXT,
    prev_hash        VARCHAR(64)    NOT NULL,
    record_hash      VARCHAR(64)    NOT NULL,
    archived         BOOLEAN        NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_audit_at_created
    ON audit_center.audit_agent_trace(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_at_trace
    ON audit_center.audit_agent_trace(trace_id);
CREATE INDEX IF NOT EXISTS idx_audit_at_session
    ON audit_center.audit_agent_trace(session_id, turn_id);
CREATE INDEX IF NOT EXISTS idx_audit_at_step_risk
    ON audit_center.audit_agent_trace(step_type, risk_level, blocked);
CREATE INDEX IF NOT EXISTS idx_audit_at_org
    ON audit_center.audit_agent_trace(tenant_id, org_id, created_at DESC);

CREATE TABLE IF NOT EXISTS audit_center.audit_login_log (
    id             UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id      VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id         UUID,
    user_id        VARCHAR(64),
    username       VARCHAR(128) NOT NULL,
    event_type     VARCHAR(32)  NOT NULL DEFAULT 'LOGIN',
    login_method   VARCHAR(32)  NOT NULL DEFAULT 'PASSWORD',
    client_id      VARCHAR(64),
    status         VARCHAR(16)  NOT NULL DEFAULT 'SUCCESS',
    failure_reason VARCHAR(512),
    client_ip      VARCHAR(64),
    user_agent     VARCHAR(512),
    browser        VARCHAR(64),
    os             VARCHAR(64),
    trace_id       VARCHAR(128),
    archived       BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_audit_login_tenant_time
    ON audit_center.audit_login_log(tenant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_login_user_time
    ON audit_center.audit_login_log(tenant_id, username, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_login_ip_status_time
    ON audit_center.audit_login_log(tenant_id, client_ip, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_login_archived_time
    ON audit_center.audit_login_log(archived, created_at ASC);

CREATE TABLE IF NOT EXISTS audit_center.audit_alert (
    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
    alert_type      VARCHAR(64)  NOT NULL,
    severity        VARCHAR(32)  NOT NULL DEFAULT 'HIGH',
    title           VARCHAR(256) NOT NULL,
    detail          TEXT,
    trace_id        VARCHAR(128),
    session_id      VARCHAR(128),
    actor_name      VARCHAR(128),
    status          VARCHAR(32)  NOT NULL DEFAULT 'OPEN',
    handled_by      VARCHAR(128),
    handled_comment VARCHAR(512),
    handled_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_audit_alert_status
    ON audit_center.audit_alert(status, created_at DESC);

CREATE TABLE IF NOT EXISTS audit_center.audit_archive_log (
    id           UUID         PRIMARY KEY DEFAULT uuidv7(),
    audit_type   VARCHAR(64)  NOT NULL,
    cutoff_time  TIMESTAMPTZ  NOT NULL,
    record_count BIGINT       NOT NULL DEFAULT 0,
    archive_path VARCHAR(512),
    file_sha256  VARCHAR(64),
    triggered_by VARCHAR(128) NOT NULL DEFAULT 'system',
    status       VARCHAR(32)  NOT NULL DEFAULT 'SUCCESS',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS audit_center.audit_policy_config (
    id                            UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id                     VARCHAR(64)  NOT NULL UNIQUE,
    session_token_spike_threshold BIGINT       NOT NULL DEFAULT 50000,
    tool_failure_window_minutes   INT          NOT NULL DEFAULT 10,
    tool_failure_threshold        BIGINT       NOT NULL DEFAULT 5,
    guardrail_window_minutes      INT          NOT NULL DEFAULT 10,
    guardrail_threshold           BIGINT       NOT NULL DEFAULT 3,
    login_failure_window_minutes  INT          NOT NULL DEFAULT 5,
    login_failure_threshold       BIGINT       NOT NULL DEFAULT 5,
    hot_retention_days            INT          NOT NULL DEFAULT 90,
    updated_by                    VARCHAR(128) NOT NULL DEFAULT 'system',
    updated_at                    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- =====================================================================
-- 5.5 file_storage（统一对象存储文件元数据，底层对接 MinIO）
-- =====================================================================
CREATE TABLE IF NOT EXISTS file_storage.file_object (
    id             UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id      VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id         UUID,
    bucket_name    VARCHAR(128) NOT NULL,
    object_key     VARCHAR(512) NOT NULL,
    original_name  VARCHAR(255) NOT NULL,
    extension      VARCHAR(32)  NOT NULL DEFAULT '',
    content_type   VARCHAR(128) NOT NULL DEFAULT 'application/octet-stream',
    size_bytes     BIGINT       NOT NULL DEFAULT 0,
    sha256         VARCHAR(64),
    biz_type       VARCHAR(64)  NOT NULL DEFAULT 'GENERAL',
    access_level   VARCHAR(16)  NOT NULL DEFAULT 'PRIVATE',
    upload_status  VARCHAR(16)  NOT NULL DEFAULT 'READY',
    uploader_id    VARCHAR(64),
    uploader_name  VARCHAR(128),
    remark         TEXT,
    deleted        BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_file_object_bucket_key
    ON file_storage.file_object (bucket_name, object_key);
CREATE INDEX IF NOT EXISTS idx_file_object_tenant_created
    ON file_storage.file_object (tenant_id, deleted, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_file_object_org
    ON file_storage.file_object (tenant_id, org_id, deleted, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_file_object_biz_type
    ON file_storage.file_object (tenant_id, biz_type);
CREATE INDEX IF NOT EXISTS idx_file_object_sha256
    ON file_storage.file_object (tenant_id, sha256)
    WHERE sha256 IS NOT NULL AND deleted = FALSE;

CREATE TABLE IF NOT EXISTS file_storage.file_biz_relation (
    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
    file_id     UUID         NOT NULL,
    biz_type    VARCHAR(64)  NOT NULL,
    biz_id      VARCHAR(128) NOT NULL,
    biz_field   VARCHAR(64)  NOT NULL DEFAULT 'DEFAULT',
    sort_order  INT          NOT NULL DEFAULT 0,
    created_by  VARCHAR(64),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, biz_type, biz_id, biz_field, file_id)
);

CREATE INDEX IF NOT EXISTS idx_file_biz_rel_biz
    ON file_storage.file_biz_relation (tenant_id, biz_type, biz_id, biz_field, sort_order ASC);

-- 底层存储对象延迟物理清理与故障补偿任务队列（FILE-01：多实例安全认领与重启恢复）
CREATE TABLE IF NOT EXISTS file_storage.file_gc_task (
    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
    bucket_name   VARCHAR(128) NOT NULL,
    object_key    VARCHAR(512) NOT NULL,
    status        VARCHAR(16)  NOT NULL DEFAULT 'PENDING', -- PENDING / PROCESSING / DONE / FAILED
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
CREATE INDEX IF NOT EXISTS idx_file_biz_rel_file
    ON file_storage.file_biz_relation (tenant_id, file_id);

-- =====================================================================
-- 6. 初始种子数据（全部幂等写入，开箱即用）
-- =====================================================================

-- 6.1 默认本地 Ollama 模型供应商与对话模型
INSERT INTO platform_admin.model_provider
    (id, tenant_id, name, provider_type, base_url, enabled, health_status)
VALUES
    ('11111111-1111-1111-1111-111111111111', 'default', 'Local Ollama', 'OLLAMA', 'http://localhost:11434', TRUE, 'UNKNOWN')
ON CONFLICT (id) DO NOTHING;

INSERT INTO platform_admin.model_definition
    (id, tenant_id, provider_id, model_name, display_name, model_type, supports_tool_calling, is_default, enabled)
VALUES
    ('22222222-2222-2222-2222-222222222222', 'default', '11111111-1111-1111-1111-111111111111', 'qwen2.5:7b', 'Qwen 2.5 7B (Ollama)', 'CHAT', TRUE, TRUE, TRUE)
ON CONFLICT (id) DO NOTHING;

-- 6.2 系统内置目录、动态路由菜单与按钮权限树
INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, icon, visible, status, sort_order)
VALUES
    ('menu:chat',               '对话工作台',       'MENU',   '',                     '/chat',                'ChatView',             'ChatDotRound',    FALSE, 'ACTIVE', 10),

    ('menu:ai',                 'AI 中心',          'DIR',    '',                     '/ai',                  'Layout',               'Opportunity',     TRUE, 'ACTIVE', 20),

    ('menu:knowledge',          '知识库管理',       'MENU',   'menu:ai',              '/ai/kb',               'KbView',               'Collection',      TRUE, 'ACTIVE', 21),
    ('kb:create',               '新建知识库',       'BUTTON', 'menu:knowledge',       '',                     '',                     '',                TRUE, 'ACTIVE', 211),
    ('kb:manage',               '知识库文档维护',   'BUTTON', 'menu:knowledge',       '',                     '',                     '',                TRUE, 'ACTIVE', 212),
    ('kb:delete',               '删除知识库',       'BUTTON', 'menu:knowledge',       '',                     '',                     '',                TRUE, 'ACTIVE', 213),

    ('menu:skills',             '技能中心',         'MENU',   'menu:ai',              '/ai/skills',           'SkillsView',           'MagicStick',      TRUE, 'ACTIVE', 22),
    ('sys:skill:grant',         '角色技能赋权',     'BUTTON', 'menu:skills',          '',                     '',                     '',                TRUE, 'ACTIVE', 221),

    ('menu:models',             '模型管理',         'MENU',   'menu:ai',              '/ai/models',           'ModelsView',           'Cpu',             TRUE, 'ACTIVE', 23),
    ('model:manage',            '模型供应商配置',   'BUTTON', 'menu:models',          '',                     '',                     '',                TRUE, 'ACTIVE', 231),

    ('menu:agents',             '应用管理',         'MENU',   'menu:ai',              '/ai/agents',           'AgentAppsView',        'Grid',            TRUE, 'ACTIVE', 24),
    ('agent:manage',            '应用配置与发布',   'BUTTON', 'menu:agents',          '',                     '',                     '',                TRUE, 'ACTIVE', 241),

    ('menu:prompts',            'Prompt 工坊',      'MENU',   'menu:ai',              '/ai/prompts',          'PromptsView',          'EditPen',         TRUE, 'ACTIVE', 25),
    ('prompt:manage',           'Prompt 模板维护',  'BUTTON', 'menu:prompts',         '',                     '',                     '',                TRUE, 'ACTIVE', 251),

    ('menu:system',             '系统管理',         'DIR',    '',                     '/system',              'Layout',               'Setting',         TRUE, 'ACTIVE', 50),

    ('menu:system:users',       '用户管理',         'MENU',   'menu:system',          '/system/users',        'SystemUsersView',      'User',            TRUE, 'ACTIVE', 51),
    ('sys:user:create',         '新增用户',         'BUTTON', 'menu:system:users',    '',                     '',                     '',                TRUE, 'ACTIVE', 511),
    ('sys:user:edit',           '编辑用户',         'BUTTON', 'menu:system:users',    '',                     '',                     '',                TRUE, 'ACTIVE', 512),
    ('sys:user:delete',         '删除用户',         'BUTTON', 'menu:system:users',    '',                     '',                     '',                TRUE, 'ACTIVE', 513),
    ('sys:user:manage',         '用户维护操作',     'BUTTON', 'menu:system:users',    '',                     '',                     '',                TRUE, 'ACTIVE', 514),

    ('menu:system:roles',       '角色授权',         'MENU',   'menu:system',          '/system/roles',        'SystemRolesView',      'Key',             TRUE, 'ACTIVE', 52),
    ('sys:role:create',         '新增角色',         'BUTTON', 'menu:system:roles',    '',                     '',                     '',                TRUE, 'ACTIVE', 521),
    ('sys:role:edit',           '编辑角色授权',     'BUTTON', 'menu:system:roles',    '',                     '',                     '',                TRUE, 'ACTIVE', 522),
    ('sys:role:delete',         '删除角色',         'BUTTON', 'menu:system:roles',    '',                     '',                     '',                TRUE, 'ACTIVE', 523),
    ('sys:role:manage',         '角色权限操作',     'BUTTON', 'menu:system:roles',    '',                     '',                     '',                TRUE, 'ACTIVE', 524),

    ('menu:system:menus',       '菜单管理',         'MENU',   'menu:system',          '/system/menus',        'SystemMenusView',      'Menu',            TRUE, 'ACTIVE', 53),
    ('sys:menu:create',         '新增菜单',         'BUTTON', 'menu:system:menus',    '',                     '',                     '',                TRUE, 'ACTIVE', 531),
    ('sys:menu:edit',           '编辑菜单',         'BUTTON', 'menu:system:menus',    '',                     '',                     '',                TRUE, 'ACTIVE', 532),
    ('sys:menu:delete',         '删除菜单',         'BUTTON', 'menu:system:menus',    '',                     '',                     '',                TRUE, 'ACTIVE', 533),
    ('sys:menu:manage',         '菜单维护操作',     'BUTTON', 'menu:system:menus',    '',                     '',                     '',                TRUE, 'ACTIVE', 534),

    ('menu:system:orgs',        '组织机构',         'MENU',   'menu:system',          '/system/orgs',         'SystemOrgsView',       'OfficeBuilding',  TRUE, 'ACTIVE', 54),
    ('sys:org:create',          '新增机构',         'BUTTON', 'menu:system:orgs',     '',                     '',                     '',                TRUE, 'ACTIVE', 541),
    ('sys:org:edit',            '编辑机构',         'BUTTON', 'menu:system:orgs',     '',                     '',                     '',                TRUE, 'ACTIVE', 542),
    ('sys:org:delete',          '删除机构',         'BUTTON', 'menu:system:orgs',     '',                     '',                     '',                TRUE, 'ACTIVE', 543),

    ('menu:system:files',       '文件管理',         'MENU',   'menu:system',          '/system/files',        'SystemFilesView',      'FolderOpened',    TRUE, 'ACTIVE', 55),
    ('sys:file:upload',         '上传文件',         'BUTTON', 'menu:system:files',    '',                     '',                     '',                TRUE, 'ACTIVE', 551),
    ('sys:file:download',       '下载文件',         'BUTTON', 'menu:system:files',    '',                     '',                     '',                TRUE, 'ACTIVE', 552),
    ('sys:file:delete',         '删除文件',         'BUTTON', 'menu:system:files',    '',                     '',                     '',                TRUE, 'ACTIVE', 553),

    ('menu:audit',              '审计中心',         'DIR',    '',                     '/audit',               '',                     'DocumentChecked', TRUE, 'ACTIVE', 60),
    ('menu:audit:overview',     '审计概览',         'MENU',   'menu:audit',           '/audit/overview',      'AuditOverviewView',    'DataAnalysis',    TRUE, 'ACTIVE', 61),
    ('audit:integrity:verify',  '防篡改校验',       'BUTTON', 'menu:audit:overview',  '',                     '',                     '',                TRUE, 'ACTIVE', 611),
    ('audit:alert:handle',      '处置告警',         'BUTTON', 'menu:audit:overview',  '',                     '',                     '',                TRUE, 'ACTIVE', 612),
    ('audit:archive:run',       '执行冷热归档',     'BUTTON', 'menu:audit:overview',  '',                     '',                     '',                TRUE, 'ACTIVE', 613),

    ('menu:audit:data-changes', '数据变更日志',     'MENU',   'menu:audit',           '/audit/data-changes',  'AuditDataChangesView', 'Tickets',         TRUE, 'ACTIVE', 62),
    ('audit:export',            '合规导出',         'BUTTON', 'menu:audit:data-changes', '',                  '',                     '',                TRUE, 'ACTIVE', 621),
    ('menu:audit:agent-traces', 'Agent 审计轨迹',   'MENU',   'menu:audit',           '/audit/agent-traces',  'AuditAgentTracesView', 'Aim',             TRUE, 'ACTIVE', 63)
ON CONFLICT (perm_code) DO NOTHING;

-- 6.3 系统内置角色（含数据权限范围）
INSERT INTO system_admin.sys_role
    (id, tenant_id, role_code, role_name, description, is_admin, data_scope)
VALUES
    ('20000000-0000-0000-0000-000000000001', 'default', 'ADMIN',     '系统管理员', '拥有系统全量菜单、用户角色、菜单管理及技能赋权权限', TRUE,  'ALL'),
    ('20000000-0000-0000-0000-000000000002', 'default', 'DEVELOPER', '研发工程师', '可使用对话工作台、知识库及管理员已赋权的技能',       FALSE, 'ORG_AND_CHILD'),
    ('20000000-0000-0000-0000-000000000003', 'default', 'GUEST',     '普通用户',   '受限访客角色，仅可访问对话工作台与已赋权技能',       FALSE, 'SELF')
ON CONFLICT (role_code) DO NOTHING;

-- 6.4 角色与权限默认绑定（ADMIN 拥有全部内置权限）
INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code FROM system_admin.sys_permission
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
VALUES
    ('default', 'DEVELOPER', 'menu:chat'),
    ('default', 'DEVELOPER', 'menu:ai'),
    ('default', 'DEVELOPER', 'menu:knowledge'),
    ('default', 'DEVELOPER', 'kb:create'),
    ('default', 'DEVELOPER', 'kb:manage'),
    ('default', 'DEVELOPER', 'menu:skills'),
    ('default', 'DEVELOPER', 'sys:file:upload'),
    ('default', 'DEVELOPER', 'sys:file:download'),
    ('default', 'GUEST',     'menu:chat'),
    ('default', 'GUEST',     'menu:ai'),
    ('default', 'GUEST',     'menu:skills')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- 6.5 默认演示账号（PBKDF2WithHmacSHA256，100000 次迭代）
--     admin / admin123
--     dev   / dev123
--     guest / guest123
INSERT INTO system_admin.sys_user
    (id, tenant_id, username, password_hash, nickname, email, status)
VALUES
    ('10000000-0000-0000-0000-000000000001', 'default', 'admin', 'pbkdf2$100000$Jct0TcXZBR/gaXyIK+N7cw==$79beFMi1OdnyC0xzs1YW/CspXmzFpGp/04PWWW/Wfrk=', '系统管理员', 'admin@cudx.local', 'ACTIVE'),
    ('10000000-0000-0000-0000-000000000002', 'default', 'dev',   'pbkdf2$100000$+k3yfEnnzbAdJyAlTa/mnQ==$x7wgnah6WzBHRlLKRiEB0HKKv9aT0xR99B3RldqK/Ds=', '研发工程师', 'dev@cudx.local',   'ACTIVE'),
    ('10000000-0000-0000-0000-000000000003', 'default', 'guest', 'pbkdf2$100000$9k8LeRdiltOSKoI/3gQj6g==$fAu7q3XCQ1WfQwlot3fiGszlvnxDzrGUlTgblOlHyls=', '普通访客',   'guest@cudx.local', 'ACTIVE')
ON CONFLICT (username) DO NOTHING;

-- 6.6 默认组织机构树
INSERT INTO system_admin.sys_org
    (id, tenant_id, org_code, org_name, parent_id, parent_ids, leader_id, phone, email, sort_order, status, remark)
VALUES
    ('30000000-0000-0000-0000-000000000001', 'default', 'CUDX_HQ',    'CUDX 智能科技总部', NULL,                                   '',                                                                       (SELECT id FROM system_admin.sys_user WHERE username = 'admin' LIMIT 1), '010-88880000', 'hq@cudx.local',  1,  'ACTIVE', '集团总部根节点'),
    ('30000000-0000-0000-0000-000000000002', 'default', 'CUDX_RD',    '研发中心',          '30000000-0000-0000-0000-000000000001', '30000000-0000-0000-0000-000000000001',                                   (SELECT id FROM system_admin.sys_user WHERE username = 'dev'   LIMIT 1), '010-88880001', 'rd@cudx.local',  10, 'ACTIVE', '核心技术与平台研发'),
    ('30000000-0000-0000-0000-000000000003', 'default', 'CUDX_RD_AI', 'AI 智能体研发部',   '30000000-0000-0000-0000-000000000002', '30000000-0000-0000-0000-000000000001,30000000-0000-0000-0000-000000000002', (SELECT id FROM system_admin.sys_user WHERE username = 'dev'   LIMIT 1), '010-88880011', 'ai@cudx.local',  11, 'ACTIVE', '负责 Agent 与 RAG 引擎研发'),
    ('30000000-0000-0000-0000-000000000004', 'default', 'CUDX_OPS',   '运营管理中心',      '30000000-0000-0000-0000-000000000001', '30000000-0000-0000-0000-000000000001',                                   (SELECT id FROM system_admin.sys_user WHERE username = 'admin' LIMIT 1), '010-88880002', 'ops@cudx.local', 20, 'ACTIVE', '平台运营与客户支持')
ON CONFLICT (org_code) DO NOTHING;

-- 6.7 默认用户-组织-角色任职关系（支持多组织兼职与顶栏身份切换）
INSERT INTO system_admin.sys_user_assignment
    (tenant_id, user_id, org_id, role_code, position_title, is_primary, status)
SELECT 'default', u.id, o.id, v.role_code, v.position_title, v.is_primary, 'ACTIVE'
FROM (VALUES
    ('admin', 'CUDX_HQ',    'ADMIN',     '集团系统管理员', TRUE),
    ('admin', 'CUDX_RD',    'DEVELOPER', '兼职研发顾问',   FALSE),
    ('dev',   'CUDX_RD',    'DEVELOPER', '研发中心架构师', TRUE),
    ('dev',   'CUDX_RD_AI', 'DEVELOPER', 'AI 组负责人',    FALSE),
    ('guest', 'CUDX_OPS',   'GUEST',     '运营专员',       TRUE)
) AS v(username, org_code, role_code, position_title, is_primary)
JOIN system_admin.sys_user u ON u.tenant_id = 'default' AND u.username = v.username
JOIN system_admin.sys_org  o ON o.tenant_id = 'default' AND o.org_code = v.org_code
ON CONFLICT (tenant_id, user_id, org_id, role_code) DO NOTHING;

-- =====================================================================
-- 7. auth_center（OAuth2 / OIDC 授权中心元数据，无物理外键；Token/会话存 Redis）
-- =====================================================================
CREATE TABLE IF NOT EXISTS auth_center.oauth2_registered_client (
    id                            UUID          PRIMARY KEY DEFAULT uuidv7(),
    client_id                     VARCHAR(100)  NOT NULL,
    client_id_issued_at           TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    client_secret                 VARCHAR(200),
    client_secret_expires_at      TIMESTAMPTZ,
    client_name                   VARCHAR(200)  NOT NULL,
    client_authentication_methods VARCHAR(1000) NOT NULL,
    authorization_grant_types     VARCHAR(1000) NOT NULL,
    redirect_uris                 VARCHAR(2000),
    post_logout_redirect_uris     VARCHAR(2000),
    scopes                        VARCHAR(1000) NOT NULL,
    access_token_ttl_seconds      INTEGER       NOT NULL DEFAULT 7200,
    refresh_token_ttl_seconds     INTEGER       NOT NULL DEFAULT 43200,
    require_proof_key             BOOLEAN       NOT NULL DEFAULT FALSE,
    require_authorization_consent BOOLEAN       NOT NULL DEFAULT FALSE,
    enabled                       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at                    TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at                    TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_oauth2_registered_client_id
    ON auth_center.oauth2_registered_client (client_id);

CREATE TABLE IF NOT EXISTS auth_center.oauth2_authorization_consent (
    id                   UUID          PRIMARY KEY DEFAULT uuidv7(),
    registered_client_id VARCHAR(100)  NOT NULL,
    principal_name       VARCHAR(200)  NOT NULL,
    authorities          VARCHAR(1000) NOT NULL,
    created_at           TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_oauth2_consent_client_principal
    ON auth_center.oauth2_authorization_consent (registered_client_id, principal_name);

-- 7.1 默认 OAuth2 客户端种子数据
INSERT INTO auth_center.oauth2_registered_client
    (id, client_id, client_secret, client_name, client_authentication_methods, authorization_grant_types,
     redirect_uris, post_logout_redirect_uris, scopes, access_token_ttl_seconds, refresh_token_ttl_seconds,
     require_proof_key, require_authorization_consent, enabled)
VALUES
    ('40000000-0000-0000-0000-000000000001',
     'cudx-web',
     '{noop}cudx-web-secret',
     'CUDX Agent Web 工作台',
     'none,client_secret_basic,client_secret_post',
     'authorization_code,refresh_token,urn:ietf:params:oauth:grant-type:password',
     'http://localhost:5173/oauth2/callback,http://localhost:8090/oauth2/callback',
     'http://localhost:5173/login',
     'openid,profile,cudx.all',
     7200,
     43200,
     FALSE,
     FALSE,
     TRUE),
    ('40000000-0000-0000-0000-000000000002',
     'cudx-service-client',
     '{noop}cudx-service-secret',
     'CUDX 内部及第三方机密客户端',
     'client_secret_basic,client_secret_post',
     'client_credentials,refresh_token',
     '',
     '',
     'cudx.internal,cudx.all',
     7200,
     43200,
     FALSE,
     FALSE,
     TRUE)
ON CONFLICT (client_id) DO NOTHING;

-- =====================================================================
-- 8. notify_center（统一站内信与消息通知中心，无物理外键）
-- =====================================================================
CREATE TABLE IF NOT EXISTS notify_center.notify_message (
    id           UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id    VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id       UUID,
    biz_event_id VARCHAR(128),
    category     VARCHAR(32)  NOT NULL DEFAULT 'SYSTEM', -- SYSTEM / AUDIT_ALERT / APPROVAL / AGENT_TASK / SECURITY
    level        VARCHAR(16)  NOT NULL DEFAULT 'INFO',   -- INFO / WARNING / URGENT
    channel      VARCHAR(32)  NOT NULL DEFAULT 'INBOX',  -- INBOX（预留 EMAIL / WEBHOOK）
    title        VARCHAR(200) NOT NULL,
    content      TEXT         NOT NULL DEFAULT '',
    biz_type     VARCHAR(64),
    biz_id       VARCHAR(128),
    link_url     VARCHAR(512),
    sender_id    VARCHAR(64),
    sender_name  VARCHAR(128) NOT NULL DEFAULT '系统通知',
    extra_json   TEXT         NOT NULL DEFAULT '{}',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_notify_message_event
    ON notify_center.notify_message (tenant_id, biz_event_id)
    WHERE biz_event_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_notify_message_biz
    ON notify_center.notify_message (tenant_id, biz_type, biz_id);

CREATE TABLE IF NOT EXISTS notify_center.notify_recipient (
    id           UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id    VARCHAR(64)  NOT NULL DEFAULT 'default',
    message_id   UUID         NOT NULL,
    recipient_id VARCHAR(64)  NOT NULL,
    is_read      BOOLEAN      NOT NULL DEFAULT FALSE,
    read_at      TIMESTAMPTZ,
    deleted      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_notify_recipient_msg_user
    ON notify_center.notify_recipient (tenant_id, message_id, recipient_id);

CREATE INDEX IF NOT EXISTS idx_notify_recipient_inbox
    ON notify_center.notify_recipient (tenant_id, recipient_id, deleted, is_read, created_at DESC);

-- 8.1 管理员站内信发送按钮权限种子数据
INSERT INTO system_admin.sys_permission (id, perm_code, perm_name, perm_type, parent_code, route_path, component, icon, visible, status, sort_order)
VALUES
    ('10000000-0000-0000-0000-000000000060', 'sys:notify:send', '发送站内信', 'BUTTON', 'dir:system', '', '', '', TRUE, 'ACTIVE', 60)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
VALUES ('default', 'ADMIN', 'sys:notify:send')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- =====================================================================
-- 9. job_center（分布式定时任务调度中心，无物理外键）
-- =====================================================================
CREATE TABLE IF NOT EXISTS job_center.job_info (
    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id            UUID,
    owner_user_id     UUID,
    job_code          VARCHAR(100) NOT NULL,
    job_name          VARCHAR(128) NOT NULL,
    job_group         VARCHAR(64)  NOT NULL DEFAULT 'platform',      -- platform / ai / biz
    executor_type     VARCHAR(20)  NOT NULL DEFAULT 'BEAN',          -- BEAN / HTTP
    service_name      VARCHAR(100),                                  -- Nacos 微服务名（BEAN 模式）
    handler_name      VARCHAR(256) NOT NULL,                         -- @CudxJob 名称 或 HTTP URL
    job_param         TEXT         NOT NULL DEFAULT '',              -- JSON 执行参数
    schedule_type     VARCHAR(20)  NOT NULL DEFAULT 'CRON',          -- CRON / FIX_RATE / ONCE
    schedule_conf     VARCHAR(128) NOT NULL,                         -- Cron 表达式 / 固定秒数 / 执行时间
    route_strategy    VARCHAR(32)  NOT NULL DEFAULT 'ROUND_ROBIN',   -- ROUND_ROBIN / RANDOM / FIRST / FAILOVER / SHARDING_BROADCAST
    block_strategy    VARCHAR(32)  NOT NULL DEFAULT 'DISCARD_LATER', -- DISCARD_LATER / SERIAL / COVER_EARLY
    misfire_strategy  VARCHAR(32)  NOT NULL DEFAULT 'IGNORE',        -- IGNORE / FIRE_ONCE_NOW
    timeout_seconds   INTEGER      NOT NULL DEFAULT 60,
    retry_count       INTEGER      NOT NULL DEFAULT 0,
    alarm_user_ids    TEXT         NOT NULL DEFAULT '',              -- 逗号分隔的用户 UUID，失败/超时发送站内信告警
    status            SMALLINT     NOT NULL DEFAULT 0,               -- 0=暂停 / 1=运行中
    schedule_version  INTEGER      NOT NULL DEFAULT 0,               -- 调度配置/暂停版本号（暂停或修改调度配置时递增）
    last_trigger_time TIMESTAMPTZ,
    next_trigger_time TIMESTAMPTZ,
    remark            VARCHAR(500) NOT NULL DEFAULT '',
    created_by        VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_by        VARCHAR(64)  NOT NULL DEFAULT 'system',
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    deleted           BOOLEAN      NOT NULL DEFAULT FALSE
);

-- 存量库幂等升级：补齐调度配置/暂停版本号列（JOB-01）
ALTER TABLE job_center.job_info
    ADD COLUMN IF NOT EXISTS schedule_version INTEGER NOT NULL DEFAULT 0;

CREATE UNIQUE INDEX IF NOT EXISTS uk_job_info_code
    ON job_center.job_info (tenant_id, job_code)
    WHERE deleted = FALSE;

CREATE INDEX IF NOT EXISTS idx_job_info_scan
    ON job_center.job_info (status, next_trigger_time)
    WHERE deleted = FALSE;

CREATE TABLE IF NOT EXISTS job_center.job_log (
    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    job_id            UUID         NOT NULL,
    job_code          VARCHAR(100) NOT NULL,
    job_name          VARCHAR(128) NOT NULL,
    trigger_type      VARCHAR(20)  NOT NULL DEFAULT 'CRON',          -- CRON / MANUAL / RETRY / API
    trigger_user_id   UUID,
    trace_id          VARCHAR(64),
    executor_address  VARCHAR(255),
    handler_name      VARCHAR(256),
    job_param         TEXT,
    shard_index       INTEGER      NOT NULL DEFAULT 0,
    shard_total       INTEGER      NOT NULL DEFAULT 1,
    retry_attempt     INTEGER      NOT NULL DEFAULT 0,
    trigger_time      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    trigger_status    VARCHAR(20)  NOT NULL DEFAULT 'PENDING',       -- PENDING / SUCCESS / FAILED
    trigger_msg       TEXT,
    handle_start_time TIMESTAMPTZ,
    handle_end_time   TIMESTAMPTZ,
    duration_ms       BIGINT,
    handle_status     VARCHAR(20)  NOT NULL DEFAULT 'WAITING',       -- WAITING / RUNNING / SUCCESS / FAILED / TIMEOUT / KILLED
    handle_msg        TEXT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_job_log_job_time
    ON job_center.job_log (job_id, trigger_time DESC);

CREATE INDEX IF NOT EXISTS idx_job_log_status_time
    ON job_center.job_log (handle_status, trigger_time);

CREATE TABLE IF NOT EXISTS job_center.job_scheduler_lock (
    lock_name    VARCHAR(64) PRIMARY KEY,
    locked_until TIMESTAMPTZ NOT NULL,
    locked_by    VARCHAR(128) NOT NULL
);

-- 9.1 定时任务独立一级菜单与按钮权限种子数据
INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, icon, visible, status, sort_order)
VALUES
    ('menu:jobs',        '定时任务',     'DIR',    '',               '/jobs',      '',            'Timer',     TRUE, 'ACTIVE', 65),
    ('menu:jobs:list',   '任务列表',     'MENU',   'menu:jobs',      '/jobs/list', 'JobListView', 'Operation', TRUE, 'ACTIVE', 651),
    ('job:info:create',  '新增任务',     'BUTTON', 'menu:jobs:list', '',           '',            '',          TRUE, 'ACTIVE', 6511),
    ('job:info:update',  '编辑任务',     'BUTTON', 'menu:jobs:list', '',           '',            '',          TRUE, 'ACTIVE', 6512),
    ('job:info:delete',  '删除任务',     'BUTTON', 'menu:jobs:list', '',           '',            '',          TRUE, 'ACTIVE', 6513),
    ('job:info:toggle',  '启停任务',     'BUTTON', 'menu:jobs:list', '',           '',            '',          TRUE, 'ACTIVE', 6514),
    ('job:info:trigger', '手动触发任务', 'BUTTON', 'menu:jobs:list', '',           '',            '',          TRUE, 'ACTIVE', 6515),
    ('menu:jobs:logs',   '执行日志',     'MENU',   'menu:jobs',      '/jobs/logs', 'JobLogsView', 'Document',  TRUE, 'ACTIVE', 652),
    ('job:log:kill',     '终止任务',     'BUTTON', 'menu:jobs:logs', '',           '',            '',          TRUE, 'ACTIVE', 6521),
    ('job:log:clean',    '清理执行日志', 'BUTTON', 'menu:jobs:logs', '',           '',            '',          TRUE, 'ACTIVE', 6522)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code LIKE 'menu:jobs%' OR perm_code LIKE 'job:%'
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- 9.2 内置平台级示范定时任务种子数据
INSERT INTO job_center.job_info
    (id, tenant_id, org_id, owner_user_id, job_code, job_name, job_group, executor_type, service_name, handler_name,
     job_param, schedule_type, schedule_conf, route_strategy, block_strategy, misfire_strategy,
     timeout_seconds, retry_count, alarm_user_ids, status, next_trigger_time, remark, created_by, updated_by)
VALUES
    ('50000000-0000-0000-0000-000000000001',
     'default',
     '30000000-0000-0000-0000-000000000001',
     '10000000-0000-0000-0000-000000000001',
     'audit_cold_hot_archive',
     '审计数据冷热分离归档',
     'platform',
     'BEAN',
     'cudx-audit-service',
     'auditColdHotArchiveJob',
     '{"retentionDays":90}',
     'CRON',
     '0 30 2 * * ?',
     'FAILOVER',
     'DISCARD_LATER',
     'IGNORE',
     300,
     1,
     '10000000-0000-0000-0000-000000000001',
     1,
     NOW() + INTERVAL '1 hour',
     '每日凌晨 02:30 将超过保留期的审计热数据归档至冷表（替代原本地 @Scheduled）',
     'system',
     'system'),
    ('50000000-0000-0000-0000-000000000002',
     'default',
     '30000000-0000-0000-0000-000000000001',
     '10000000-0000-0000-0000-000000000001',
     'job_log_clean',
     '清理过期定时任务执行日志',
     'platform',
     'BEAN',
     'cudx-job-service',
     'jobLogCleanJob',
     '{"retentionDays":30}',
     'CRON',
     '0 30 3 * * ?',
     'ROUND_ROBIN',
     'DISCARD_LATER',
     'IGNORE',
     120,
     0,
     '10000000-0000-0000-0000-000000000001',
     1,
     NOW() + INTERVAL '2 hour',
     '每日凌晨 03:30 清理超过保留天数的定时任务历史执行日志',
     'system',
     'system'),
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
     'system'),
    ('50000000-0000-0000-0000-000000000004',
     'default',
     '30000000-0000-0000-0000-000000000001',
     '10000000-0000-0000-0000-000000000001',
     'workflow_task_timeout',
     '工作流审批超时催办与自动处理',
     'workflow',
     'BEAN',
     'cudx-workflow-service',
     'workflowTaskTimeoutJob',
     '{}',
     'CRON',
     '0 * * * * ?',
     'FAILOVER',
     'DISCARD_LATER',
     'IGNORE',
     60,
     0,
     '10000000-0000-0000-0000-000000000001',
     1,
     NOW() + INTERVAL '1 minute',
     '每分钟扫描超时待办审批任务，按节点策略执行催办、超时自动通过或超时自动驳回',
     'system',
     'system')
ON CONFLICT (id) DO NOTHING;

-- =====================================================================
-- 10. system_admin 数据字典管理（sys_dict_type / sys_dict_item，无物理外键）
-- =====================================================================
CREATE TABLE IF NOT EXISTS system_admin.sys_dict_type (
    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
    dict_code       VARCHAR(100) NOT NULL,
    dict_name       VARCHAR(128) NOT NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',   -- ACTIVE / DISABLED
    system_built_in BOOLEAN      NOT NULL DEFAULT FALSE,
    remark          VARCHAR(500) NOT NULL DEFAULT '',
    created_by      VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_by      VARCHAR(64)  NOT NULL DEFAULT 'system',
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    deleted         BOOLEAN      NOT NULL DEFAULT FALSE
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_dict_type_code
    ON system_admin.sys_dict_type (tenant_id, dict_code)
    WHERE deleted = FALSE;

CREATE TABLE IF NOT EXISTS system_admin.sys_dict_item (
    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
    dict_code   VARCHAR(100) NOT NULL,
    item_label  VARCHAR(128) NOT NULL,
    item_value  VARCHAR(128) NOT NULL,
    tag_type    VARCHAR(20)  NOT NULL DEFAULT '',             -- primary / success / warning / danger / info / ''
    css_class   VARCHAR(64)  NOT NULL DEFAULT '',
    is_default  BOOLEAN      NOT NULL DEFAULT FALSE,
    sort_order  INTEGER      NOT NULL DEFAULT 0,
    status      VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',       -- ACTIVE / DISABLED
    remark      VARCHAR(500) NOT NULL DEFAULT '',
    created_by  VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_by  VARCHAR(64)  NOT NULL DEFAULT 'system',
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    deleted     BOOLEAN      NOT NULL DEFAULT FALSE
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_dict_item_val
    ON system_admin.sys_dict_item (tenant_id, dict_code, item_value)
    WHERE deleted = FALSE;

CREATE INDEX IF NOT EXISTS idx_sys_dict_item_code
    ON system_admin.sys_dict_item (tenant_id, dict_code, sort_order)
    WHERE deleted = FALSE;

-- 10.1 字典管理菜单与按钮权限（挂载在系统管理 menu:system 下）
INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, icon, visible, status, sort_order)
VALUES
    ('menu:system:dicts', '字典管理',     'MENU',   'menu:system',       '/system/dicts', 'SystemDictsView', 'Collection', TRUE, 'ACTIVE', 56),
    ('sys:dict:create',   '新增字典',     'BUTTON', 'menu:system:dicts', '',              '',                '',           TRUE, 'ACTIVE', 561),
    ('sys:dict:edit',     '编辑字典',     'BUTTON', 'menu:system:dicts', '',              '',                '',           TRUE, 'ACTIVE', 562),
    ('sys:dict:delete',   '删除字典',     'BUTTON', 'menu:system:dicts', '',              '',                '',           TRUE, 'ACTIVE', 563),
    ('sys:dict:refresh',  '刷新字典缓存', 'BUTTON', 'menu:system:dicts', '',              '',                '',           TRUE, 'ACTIVE', 564)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code = 'menu:system:dicts' OR perm_code LIKE 'sys:dict:%'
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- 10.2 内置平台字典类型与字典项种子数据
INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000001', 'default', 'sys_common_status',         '通用状态',           'ACTIVE', TRUE, '系统通用启停状态枚举', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000002', 'default', 'sys_notice_level',          '站内信级别',         'ACTIVE', TRUE, '站内信消息紧急级别', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000003', 'default', 'job_group',                 '定时任务分组',       'ACTIVE', TRUE, '分布式定时任务业务分组', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000004', 'default', 'audit_risk_level',          '审计风险等级',       'ACTIVE', TRUE, '安全审计风险等级分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000005', 'default', 'sys_notice_category',       '站内信分类',         'ACTIVE', TRUE, '站内信通知业务分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000006', 'default', 'sys_perm_type',             '权限节点类型',       'ACTIVE', TRUE, '菜单与权限树节点类型', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000007', 'default', 'sys_menu_link_type',        '菜单打开方式',       'ACTIVE', TRUE, '菜单路由与外链打开方式', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000008', 'default', 'file_access_level',         '文件访问级别',       'ACTIVE', TRUE, '文件资源公开或私有访问策略', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000035', 'default', 'file_biz_type',             '文件业务分类',       'ACTIVE', TRUE, '对象存储文件所属业务分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000009', 'default', 'job_executor_type',         '任务执行器类型',     'ACTIVE', TRUE, '定时任务执行方式', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000010', 'default', 'job_schedule_type',         '任务调度类型',       'ACTIVE', TRUE, '定时任务触发调度模式', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000011', 'default', 'job_route_strategy',        '任务路由策略',       'ACTIVE', TRUE, '多实例执行器路由分发策略', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000012', 'default', 'job_block_strategy',        '任务阻塞策略',       'ACTIVE', TRUE, '并发调度冲突阻塞处理策略', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000013', 'default', 'job_misfire_strategy',      '任务过期策略',       'ACTIVE', TRUE, '调度错过触发时的补偿策略', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000014', 'default', 'job_trigger_type',          '任务触发方式',       'ACTIVE', TRUE, '定时任务调度日志触发来源', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000015', 'default', 'job_exec_status',           '任务执行状态',       'ACTIVE', TRUE, '定时任务单次执行结果状态', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000016', 'default', 'audit_agent_event_type',    'Agent 审计事件类型', 'ACTIVE', TRUE, 'Agent 运行轨迹审计事件分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000017', 'default', 'audit_biz_module',          '审计业务模块',       'ACTIVE', TRUE, '数据变更审计归属业务域', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000018', 'default', 'audit_change_action',       '数据变更动作',       'ACTIVE', TRUE, '数据变更审计操作动作类型', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000019', 'default', 'audit_operator_type',       '审计操作主体',       'ACTIVE', TRUE, '触发变更的操作主体类型', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000020', 'default', 'audit_alert_handle_status', '告警处理状态',       'ACTIVE', TRUE, '安全告警工单处置状态', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000021', 'default', 'ai_provider_type',          '模型供应商协议',     'ACTIVE', TRUE, '大模型服务接入协议类型', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000022', 'default', 'ai_model_type',             '模型用途类型',       'ACTIVE', TRUE, 'AI 模型能力与用途分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000023', 'default', 'ai_currency',               '计费币种',           'ACTIVE', TRUE, '模型调用成本结算币种', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000024', 'default', 'ai_app_mode',               '智能体应用模式',     'ACTIVE', TRUE, '智能体编排与运行模式', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000025', 'default', 'ai_visibility_scope',       '资源可见范围',       'ACTIVE', TRUE, '智能体与应用资源可见性边界', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000026', 'default', 'ai_prompt_category',        'Prompt 模板分类',    'ACTIVE', TRUE, '提示词工坊业务场景分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000027', 'default', 'ai_memory_type',            '长期记忆类型',       'ACTIVE', TRUE, '智能体长期记忆条目分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000028', 'default', 'integration_protocol',      '外部集成协议',       'ACTIVE', TRUE, '外部系统对接接口协议类型', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000029', 'default', 'integration_auth_type',     '外部集成鉴权方式',   'ACTIVE', TRUE, '外部系统接口认证鉴权机制', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000030', 'default', 'integration_http_method',   'HTTP 请求方法',      'ACTIVE', TRUE, '外部 REST 接口 HTTP 方法', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000031', 'default', 'integration_trigger_source','集成调用来源',       'ACTIVE', TRUE, '外部集成日志调用触发来源', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000032', 'default', 'wf_category',               '工作流分类',         'ACTIVE', TRUE, '统一工作流业务类型分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000033', 'default', 'wf_def_status',             '流程定义状态',       'ACTIVE', TRUE, '工作流模板发布生命周期状态', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000034', 'default', 'wf_instance_status',        '流程实例状态',       'ACTIVE', TRUE, '工作流运行实例状态枚举', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000001', 'default', 'sys_common_status', '启用', 'ACTIVE',   'success', TRUE,  10, 'ACTIVE', '正常启用状态', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000002', 'default', 'sys_common_status', '停用', 'DISABLED', 'danger',  FALSE, 20, 'ACTIVE', '已停用状态',   'system', 'system'),

    ('61000000-0000-0000-0000-000000000011', 'default', 'sys_notice_level',  '普通', 'INFO',     'info',    TRUE,  10, 'ACTIVE', '常规消息通知', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000013', 'default', 'sys_notice_level',  '重要', 'WARNING',  'warning', FALSE, 20, 'ACTIVE', '重要告警提醒', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000015', 'default', 'sys_notice_level',  '紧急', 'URGENT',   'danger',  FALSE, 30, 'ACTIVE', '紧急高优通知', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000021', 'default', 'job_group',         '平台', 'platform', 'primary', TRUE,  10, 'ACTIVE', '平台基础定时任务', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000022', 'default', 'job_group',         'AI',   'ai',       'success', FALSE, 20, 'ACTIVE', '智能体与检索任务', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000023', 'default', 'job_group',         '业务', 'biz',      'warning', FALSE, 30, 'ACTIVE', '业务扩展定时任务', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000031', 'default', 'audit_risk_level',  '低风险', 'LOW',      'info',    TRUE,  10, 'ACTIVE', '常规操作', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000032', 'default', 'audit_risk_level',  '中风险', 'MEDIUM',   'warning', FALSE, 20, 'ACTIVE', '需关注操作', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000033', 'default', 'audit_risk_level',  '高风险', 'HIGH',     'danger',  FALSE, 30, 'ACTIVE', '敏感高危操作', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000034', 'default', 'audit_risk_level',  '极高危', 'CRITICAL', 'danger',  FALSE, 40, 'ACTIVE', '严重越权或破坏性操作', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000041', 'default', 'sys_notice_category', '系统通知',   'SYSTEM',      'info',    TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000042', 'default', 'sys_notice_category', '审计告警',   'AUDIT_ALERT', 'danger',  FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000043', 'default', 'sys_notice_category', '审批提醒',   'APPROVAL',    'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000044', 'default', 'sys_notice_category', 'Agent 任务', 'AGENT_TASK',  'primary', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000045', 'default', 'sys_notice_category', '安全提醒',   'SECURITY',    'warning', FALSE, 50, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000051', 'default', 'sys_perm_type', '目录',     'DIR',    'primary', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000052', 'default', 'sys_perm_type', '菜单',     'MENU',   'success', TRUE,  20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000053', 'default', 'sys_perm_type', '按钮权限', 'BUTTON', 'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000061', 'default', 'sys_menu_link_type', '内部页面',        'INTERNAL', 'info',    TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000062', 'default', 'sys_menu_link_type', '系统内嵌 (iframe)','IFRAME',   'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000063', 'default', 'sys_menu_link_type', '新窗口打开',      'EXTERNAL', 'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000071', 'default', 'file_access_level', '私有', 'PRIVATE', 'info',    TRUE,  10, 'ACTIVE', '需鉴权或临时链接访问', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000072', 'default', 'file_access_level', '公开', 'PUBLIC',  'success', FALSE, 20, 'ACTIVE', '允许公开链接预览',     'system', 'system'),

    ('61000000-0000-0000-0000-000000000341', 'default', 'file_biz_type', '通用文件',   'GENERAL',         'info',    TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000342', 'default', 'file_biz_type', '用户头像',   'AVATAR',          'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000343', 'default', 'file_biz_type', '知识库文档', 'KB_DOC',          'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000344', 'default', 'file_biz_type', '对话附件',   'CHAT_ATTACHMENT', 'warning', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000345', 'default', 'file_biz_type', '审计归档',   'AUDIT_ARCHIVE',   'danger',  FALSE, 50, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000081', 'default', 'job_executor_type', '服务处理器 (BEAN)', 'BEAN', 'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000082', 'default', 'job_executor_type', 'HTTP Webhook',      'HTTP', 'warning', FALSE, 20, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000091', 'default', 'job_schedule_type', 'CRON 表达式',    'CRON',     'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000092', 'default', 'job_schedule_type', '固定频率（秒）', 'FIX_RATE', 'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000093', 'default', 'job_schedule_type', '一次性',         'ONCE',     'info',    FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000101', 'default', 'job_route_strategy', '轮询',     'ROUND_ROBIN',        'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000102', 'default', 'job_route_strategy', '随机',     'RANDOM',             'info',    FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000103', 'default', 'job_route_strategy', '第一个',   'FIRST',              'info',    FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000104', 'default', 'job_route_strategy', '故障转移', 'FAILOVER',           'warning', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000105', 'default', 'job_route_strategy', '分片广播', 'SHARDING_BROADCAST', 'success', FALSE, 50, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000111', 'default', 'job_block_strategy', '丢弃后续调度', 'DISCARD_LATER', 'info',    TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000112', 'default', 'job_block_strategy', '单机串行',     'SERIAL',        'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000113', 'default', 'job_block_strategy', '覆盖之前调度', 'COVER_EARLY',   'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000121', 'default', 'job_misfire_strategy', '忽略',         'IGNORE',        'info',    TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000122', 'default', 'job_misfire_strategy', '立即补发一次', 'FIRE_ONCE_NOW', 'warning', FALSE, 20, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000131', 'default', 'job_trigger_type', '定时触发', 'CRON',   'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000132', 'default', 'job_trigger_type', '手动触发', 'MANUAL', 'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000133', 'default', 'job_trigger_type', '失败重试', 'RETRY',  'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000134', 'default', 'job_trigger_type', '接口触发', 'API',    'info',    FALSE, 40, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000141', 'default', 'job_exec_status', '等待中', 'WAITING', 'info',    FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000142', 'default', 'job_exec_status', '运行中', 'RUNNING', 'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000143', 'default', 'job_exec_status', '成功',   'SUCCESS', 'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000144', 'default', 'job_exec_status', '失败',   'FAILED',  'danger',  FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000145', 'default', 'job_exec_status', '超时',   'TIMEOUT', 'warning', FALSE, 50, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000146', 'default', 'job_exec_status', '已终止', 'KILLED',  'info',    FALSE, 60, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000151', 'default', 'audit_agent_event_type', '用户输入',      'USER_INPUT',    'info',    FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000152', 'default', 'audit_agent_event_type', '模型调用',      'LLM_CALL',      'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000153', 'default', 'audit_agent_event_type', '工具调用',      'TOOL_CALL',     'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000154', 'default', 'audit_agent_event_type', 'MCP 调用',      'MCP_CALL',      'success', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000155', 'default', 'audit_agent_event_type', '人工审批',      'HITL_APPROVAL', 'warning', FALSE, 50, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000156', 'default', 'audit_agent_event_type', '多Agent协作',   'HANDOFF',       'primary', FALSE, 60, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000157', 'default', 'audit_agent_event_type', '安全护栏',      'GUARDRAIL',     'danger',  FALSE, 70, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000161', 'default', 'audit_biz_module', '系统管理', 'system',       'primary', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000162', 'default', 'audit_biz_module', '文件存储', 'file-storage', 'info',    FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000163', 'default', 'audit_biz_module', '平台管理', 'platform',     'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000164', 'default', 'audit_biz_module', '知识库',   'retrieval',    'success', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000165', 'default', 'audit_biz_module', 'Agent',    'agent',        'primary', FALSE, 50, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000171', 'default', 'audit_change_action', '新增', 'CREATE', 'success', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000172', 'default', 'audit_change_action', '修改', 'UPDATE', 'warning', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000173', 'default', 'audit_change_action', '删除', 'DELETE', 'danger',  FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000181', 'default', 'audit_operator_type', '人工用户', 'USER',   'primary', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000182', 'default', 'audit_operator_type', 'Agent',    'AGENT',  'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000183', 'default', 'audit_operator_type', '系统任务', 'SYSTEM', 'info',    FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000191', 'default', 'audit_alert_handle_status', '已确认', 'ACKNOWLEDGED', 'warning', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000192', 'default', 'audit_alert_handle_status', '已解决', 'RESOLVED',     'success', TRUE,  20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000193', 'default', 'audit_alert_handle_status', '已忽略', 'IGNORED',      'info',    FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000201', 'default', 'ai_provider_type', 'OpenAI 兼容',         'OPENAI_COMPATIBLE', 'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000202', 'default', 'ai_provider_type', 'Ollama 协议',         'OLLAMA',            'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000203', 'default', 'ai_provider_type', 'TEI 协议（向量/精排）','TEI',               'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000211', 'default', 'ai_model_type', '对话模型', 'CHAT',      'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000212', 'default', 'ai_model_type', '向量模型', 'EMBEDDING', 'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000213', 'default', 'ai_model_type', '精排模型', 'RERANK',    'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000221', 'default', 'ai_currency', '人民币 (CNY)', 'CNY', 'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000222', 'default', 'ai_currency', '美元 (USD)',   'USD', 'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000231', 'default', 'ai_app_mode', '声明式 ReAct 对话', 'REACT',       'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000232', 'default', 'ai_app_mode', '可视化图编排',      'GRAPH',       'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000233', 'default', 'ai_app_mode', '多智能体协作',      'MULTI_AGENT', 'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000241', 'default', 'ai_visibility_scope', '全租户可见',       'TENANT',  'success', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000242', 'default', 'ai_visibility_scope', '本组织及下级可见', 'ORG',     'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000243', 'default', 'ai_visibility_scope', '仅创建人私有',     'PRIVATE', 'info',    FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000251', 'default', 'ai_prompt_category', '通用助手', 'GENERAL',  'info',    TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000252', 'default', 'ai_prompt_category', '知识问答', 'RAG',      'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000253', 'default', 'ai_prompt_category', '代码研发', 'CODING',   'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000254', 'default', 'ai_prompt_category', '数据分析', 'ANALYSIS', 'warning', FALSE, 40, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000261', 'default', 'ai_memory_type', '个人偏好', 'PROFILE',  'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000262', 'default', 'ai_memory_type', '业务事实', 'FACT',     'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000263', 'default', 'ai_memory_type', '关键事件', 'EPISODIC', 'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000271', 'default', 'integration_protocol', 'REST（HTTP / JSON）', 'REST',     'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000272', 'default', 'integration_protocol', 'SOAP 1.1',            'SOAP_1_1', 'warning', FALSE, 20, 'ACTIVE', 'Axis1 / Axis2 / CXF 通用', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000273', 'default', 'integration_protocol', 'SOAP 1.2',            'SOAP_1_2', 'info',    FALSE, 30, 'ACTIVE', 'CXF / .NET WCF / SAP', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000281', 'default', 'integration_auth_type', '无鉴权',                    'NONE',          'info',    TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000282', 'default', 'integration_auth_type', 'API Key（Header / Query）', 'API_KEY',       'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000283', 'default', 'integration_auth_type', 'Bearer Token（静态令牌）',  'BEARER',        'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000284', 'default', 'integration_auth_type', 'Basic Auth（用户名密码）',  'BASIC',         'warning', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000285', 'default', 'integration_auth_type', 'OAuth2 Client Credentials', 'OAUTH2_CLIENT', 'danger',  FALSE, 50, 'ACTIVE', '自动刷新令牌', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000291', 'default', 'integration_http_method', 'POST',   'POST',   'success', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000292', 'default', 'integration_http_method', 'GET',    'GET',    'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000293', 'default', 'integration_http_method', 'PUT',    'PUT',    'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000294', 'default', 'integration_http_method', 'DELETE', 'DELETE', 'danger',  FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000295', 'default', 'integration_http_method', 'PATCH',  'PATCH',  'info',    FALSE, 50, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000301', 'default', 'integration_trigger_source', '在线调试', 'DEBUG',    'info',    FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000302', 'default', 'integration_trigger_source', '工作流',   'WORKFLOW', 'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000303', 'default', 'integration_trigger_source', '定时任务', 'JOB',      'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000306', 'default', 'integration_trigger_source', '智能体',   'AGENT',    'primary', FALSE, 35, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000304', 'default', 'integration_trigger_source', '手动重放', 'RETRY',    'warning', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000305', 'default', 'integration_trigger_source', '内部调用', 'INTERNAL', 'info',    FALSE, 50, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000311', 'default', 'wf_category', '业务审批',   'APPROVAL',    'primary', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000312', 'default', 'wf_category', 'AI 编排',    'AI_PIPELINE', 'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000313', 'default', 'wf_category', '智能混合流', 'HYBRID',      'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000321', 'default', 'wf_def_status', '草稿',   'DRAFT',     'info',    TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000322', 'default', 'wf_def_status', '已发布', 'PUBLISHED', 'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000323', 'default', 'wf_def_status', '已停用', 'DISABLED',  'danger',  FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000331', 'default', 'wf_instance_status', '待审批',   'WAITING_HUMAN', 'warning', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000332', 'default', 'wf_instance_status', '执行中',   'RUNNING',       'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000333', 'default', 'wf_instance_status', '已完成',   'COMPLETED',     'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000334', 'default', 'wf_instance_status', '已驳回',   'REJECTED',      'danger',  FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000335', 'default', 'wf_instance_status', '已终止',   'CANCELLED',     'info',    FALSE, 50, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000336', 'default', 'wf_instance_status', '执行失败', 'FAILED',        'danger',  FALSE, 60, 'ACTIVE', '', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

-- =====================================================================
-- 11. workflow_center（统一 DAG 工作流引擎：业务审批流 + AI 节点编排，无物理外键）
-- =====================================================================
CREATE TABLE IF NOT EXISTS workflow_center.wf_definition (
    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id          UUID,
    cost_org_id     UUID,
    flow_code       VARCHAR(100) NOT NULL,
    flow_name       VARCHAR(128) NOT NULL,
    category        VARCHAR(64)  NOT NULL DEFAULT 'APPROVAL', -- APPROVAL / AI_PIPELINE / HYBRID
    icon            VARCHAR(64)  NOT NULL DEFAULT 'Share',
    description     VARCHAR(500) NOT NULL DEFAULT '',
    current_version INTEGER      NOT NULL DEFAULT 1,
    draft_graph     JSONB        NOT NULL DEFAULT '{"nodes":[],"edges":[]}'::jsonb,
    draft_form      JSONB        NOT NULL DEFAULT '[]'::jsonb,
    status          VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',    -- DRAFT / PUBLISHED / DISABLED
    created_by      VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_by      VARCHAR(64)  NOT NULL DEFAULT 'system',
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    deleted         BOOLEAN      NOT NULL DEFAULT FALSE
);

ALTER TABLE workflow_center.wf_definition ADD COLUMN IF NOT EXISTS cost_org_id UUID;

CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_definition_code
    ON workflow_center.wf_definition (tenant_id, flow_code)
    WHERE deleted = FALSE;

CREATE INDEX IF NOT EXISTS idx_wf_definition_status
    ON workflow_center.wf_definition (tenant_id, status, deleted);

CREATE TABLE IF NOT EXISTS workflow_center.wf_definition_version (
    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
    definition_id UUID         NOT NULL,
    version       INTEGER      NOT NULL,
    graph_json    JSONB        NOT NULL DEFAULT '{"nodes":[],"edges":[]}'::jsonb,
    form_schema   JSONB        NOT NULL DEFAULT '[]'::jsonb,
    published_by  VARCHAR(64)  NOT NULL DEFAULT 'system',
    published_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_def_version
    ON workflow_center.wf_definition_version (definition_id, version);

CREATE TABLE IF NOT EXISTS workflow_center.wf_instance (
    id               UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id        VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id           UUID,
    definition_id    UUID         NOT NULL,
    version          INTEGER      NOT NULL,
    flow_code        VARCHAR(100) NOT NULL,
    flow_name        VARCHAR(128) NOT NULL,
    title            VARCHAR(256) NOT NULL,
    biz_key          VARCHAR(128) NOT NULL DEFAULT '',
    request_id       VARCHAR(128),
    request_digest   VARCHAR(64),
    starter_id       VARCHAR(64)  NOT NULL,
    starter_name     VARCHAR(128) NOT NULL DEFAULT '',
    status           VARCHAR(32)  NOT NULL DEFAULT 'RUNNING', -- RUNNING / WAITING_HUMAN / WAITING_ACTION / COMPLETED / REJECTED / CANCELLED / FAILED
    current_node_ids JSONB        NOT NULL DEFAULT '[]'::jsonb,
    form_data           JSONB        NOT NULL DEFAULT '{}'::jsonb,
    variables           JSONB        NOT NULL DEFAULT '{}'::jsonb,
    frozen_dependencies JSONB        NOT NULL DEFAULT '{}'::jsonb,
    error_message       TEXT,
    started_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    finished_at      TIMESTAMPTZ,
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- 存量库幂等升级：补齐流程跨 Run 幂等键与在途实例版本冻结快照列（Wave 1 G2/G3，须先于下方唯一索引）
ALTER TABLE workflow_center.wf_instance
    ADD COLUMN IF NOT EXISTS request_id          VARCHAR(128),
    ADD COLUMN IF NOT EXISTS request_digest      VARCHAR(64),
    ADD COLUMN IF NOT EXISTS frozen_dependencies JSONB NOT NULL DEFAULT '{}'::jsonb;

CREATE INDEX IF NOT EXISTS idx_wf_instance_starter
    ON workflow_center.wf_instance (tenant_id, starter_id, started_at DESC);

CREATE INDEX IF NOT EXISTS idx_wf_instance_status
    ON workflow_center.wf_instance (tenant_id, status, started_at DESC);

CREATE UNIQUE INDEX IF NOT EXISTS uk_wf_instance_tenant_request_id
    ON workflow_center.wf_instance (tenant_id, request_id)
    WHERE request_id IS NOT NULL AND request_id <> '';

CREATE TABLE IF NOT EXISTS workflow_center.wf_node_execution (
    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
    instance_id   UUID         NOT NULL,
    node_id       VARCHAR(100) NOT NULL,
    node_name     VARCHAR(128) NOT NULL DEFAULT '',
    node_type     VARCHAR(32)  NOT NULL, -- START / END / APPROVAL / CONDITION / AI_LLM / ...
    status        VARCHAR(32)  NOT NULL DEFAULT 'RUNNING', -- RUNNING / WAITING / COMPLETED / REJECTED / FAILED / CANCELLED
    input_data    JSONB        NOT NULL DEFAULT '{}'::jsonb,
    output_data   JSONB        NOT NULL DEFAULT '{}'::jsonb,
    token_usage   JSONB        NOT NULL DEFAULT '{}'::jsonb,
    duration_ms   BIGINT       NOT NULL DEFAULT 0,
    error_message TEXT,
    started_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    finished_at   TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_wf_node_exec_inst
    ON workflow_center.wf_node_execution (instance_id, started_at ASC);

CREATE TABLE IF NOT EXISTS workflow_center.wf_task (
    id                UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id            UUID,
    instance_id       UUID         NOT NULL,
    node_execution_id UUID         NOT NULL,
    flow_name         VARCHAR(128) NOT NULL DEFAULT '',
    instance_title    VARCHAR(256) NOT NULL DEFAULT '',
    starter_name      VARCHAR(128) NOT NULL DEFAULT '',
    node_id           VARCHAR(100) NOT NULL,
    node_name         VARCHAR(128) NOT NULL DEFAULT '',
    assignee_id       VARCHAR(64)  NOT NULL,
    assignee_name     VARCHAR(128) NOT NULL DEFAULT '',
    approval_mode     VARCHAR(32)  NOT NULL DEFAULT 'ANY',     -- ANY / ALL / SEQUENTIAL
    sequence_order    INTEGER      NOT NULL DEFAULT 0,
    status            VARCHAR(32)  NOT NULL DEFAULT 'PENDING', -- PENDING / WAITING_TURN / APPROVED / REJECTED / TRANSFERRED / CANCELLED / EXPIRED
    comment           TEXT         NOT NULL DEFAULT '',
    action_id         UUID,
    remind_at         TIMESTAMPTZ,
    due_at            TIMESTAMPTZ,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    handled_at        TIMESTAMPTZ
);

-- 存量库幂等升级：补齐审批待办受控动作绑定与催办时间列（Wave 1 G1）
ALTER TABLE workflow_center.wf_task
    ADD COLUMN IF NOT EXISTS action_id UUID,
    ADD COLUMN IF NOT EXISTS remind_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS idx_wf_task_assignee
    ON workflow_center.wf_task (tenant_id, assignee_id, status, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_wf_task_instance
    ON workflow_center.wf_task (instance_id, node_execution_id);

-- 工作流受控外部写动作表（Wave 1 G1/G2：主键 id 即跨重试/跨 Run 稳定 action_id）
CREATE TABLE IF NOT EXISTS workflow_center.wf_controlled_action (
    id                  UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           VARCHAR(64)  NOT NULL DEFAULT 'default',
    org_id              UUID,
    instance_id         UUID         NOT NULL,
    node_execution_id         UUID,
    run_id                    VARCHAR(64),
    source_agent_app_id       UUID,
    source_agent_app_code     VARCHAR(128),
    source_agent_node_exec_id UUID,
    action_code               VARCHAR(128) NOT NULL,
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

-- 存量库幂等升级：补齐受控动作来源 Agent 与节点执行 ID 固化列（Wave 1 G1 P0）
ALTER TABLE workflow_center.wf_controlled_action
    ADD COLUMN IF NOT EXISTS source_agent_app_id       UUID,
    ADD COLUMN IF NOT EXISTS source_agent_app_code     VARCHAR(128),
    ADD COLUMN IF NOT EXISTS source_agent_node_exec_id UUID;

CREATE INDEX IF NOT EXISTS idx_wf_controlled_action_inst
    ON workflow_center.wf_controlled_action (tenant_id, instance_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_wf_controlled_action_status
    ON workflow_center.wf_controlled_action (status, updated_at ASC);

-- 受控动作确认生效后的本地回写 Outbox 补偿表（Wave 1 G2）
CREATE TABLE IF NOT EXISTS workflow_center.wf_outbox_event (
    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id     VARCHAR(64)  NOT NULL DEFAULT 'default',
    action_id     UUID         NOT NULL,
    instance_id   UUID         NOT NULL,
    event_type    VARCHAR(64)  NOT NULL DEFAULT 'ACTION_CONFIRMED_WRITEBACK',
    dedup_key     VARCHAR(128) NOT NULL,
    payload_json  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status        VARCHAR(32)  NOT NULL DEFAULT 'PENDING', -- PENDING / PROCESSING / DONE / FAILED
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

-- 受控动作本地回写防重账本表（Wave 1 G2：与 Outbox 同事务按 dedup_key 幂等落库）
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

CREATE TABLE IF NOT EXISTS workflow_center.wf_cc_record (
    id             UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id      VARCHAR(64)  NOT NULL DEFAULT 'default',
    instance_id    UUID         NOT NULL,
    node_id        VARCHAR(100) NOT NULL,
    flow_name      VARCHAR(128) NOT NULL DEFAULT '',
    instance_title VARCHAR(256) NOT NULL DEFAULT '',
    user_id        VARCHAR(64)  NOT NULL,
    user_name      VARCHAR(128) NOT NULL DEFAULT '',
    is_read        BOOLEAN      NOT NULL DEFAULT FALSE,
    read_at        TIMESTAMPTZ,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_wf_cc_user
    ON workflow_center.wf_cc_record (tenant_id, user_id, is_read, created_at DESC);

CREATE TABLE IF NOT EXISTS workflow_center.wf_listener_log (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    event_id VARCHAR(64) NOT NULL,
    instance_id UUID NOT NULL,
    node_id VARCHAR(100) NOT NULL,
    node_name VARCHAR(128) NOT NULL DEFAULT '',
    event_type VARCHAR(32) NOT NULL,
    target_type VARCHAR(32) NOT NULL DEFAULT 'SERVICE',
    target_service VARCHAR(128) NOT NULL DEFAULT '',
    handler_code VARCHAR(128) NOT NULL DEFAULT '',
    endpoint_code VARCHAR(128) NOT NULL DEFAULT '',
    exec_mode VARCHAR(16) NOT NULL DEFAULT 'SYNC',
    failure_policy VARCHAR(16) NOT NULL DEFAULT 'IGNORE',
    status VARCHAR(16) NOT NULL DEFAULT 'SUCCESS',
    request_payload TEXT NOT NULL DEFAULT '{}',
    response_payload TEXT NOT NULL DEFAULT '{}',
    error_message TEXT NOT NULL DEFAULT '',
    duration_ms BIGINT NOT NULL DEFAULT 0,
    retry_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_wf_listener_log_instance
    ON workflow_center.wf_listener_log (tenant_id, instance_id, created_at DESC);

-- 11.1 工作流中心一级目录、菜单与按钮权限种子数据
INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, link_type, link_url, icon, visible, status, sort_order)
VALUES
    ('menu:workflow',             '工作流中心', 'DIR',    '',                         '/workflow',             'Layout',                  'INTERNAL', '', 'Share',           TRUE, 'ACTIVE', 45),
    ('menu:workflow:definitions', '流程设计',   'MENU',   'menu:workflow',            '/workflow/definitions', 'WorkflowDefinitionsView', 'INTERNAL', '', 'Connection',      TRUE, 'ACTIVE', 451),
    ('wf:def:create',             '新增流程',   'BUTTON', 'menu:workflow:definitions','',                      '',                        'INTERNAL', '', '',                TRUE, 'ACTIVE', 4511),
    ('wf:def:edit',               '编辑流程',   'BUTTON', 'menu:workflow:definitions','',                      '',                        'INTERNAL', '', '',                TRUE, 'ACTIVE', 4512),
    ('wf:def:publish',            '发布流程',   'BUTTON', 'menu:workflow:definitions','',                      '',                        'INTERNAL', '', '',                TRUE, 'ACTIVE', 4513),
    ('wf:def:delete',             '删除流程',   'BUTTON', 'menu:workflow:definitions','',                      '',                        'INTERNAL', '', '',                TRUE, 'ACTIVE', 4514),
    ('menu:workflow:start',       '发起流程',   'MENU',   'menu:workflow',            '/workflow/start',       'WorkflowStartView',       'INTERNAL', '', 'Promotion',       TRUE, 'ACTIVE', 452),
    ('wf:instance:start',         '提交发起',   'BUTTON', 'menu:workflow:start',      '',                      '',                        'INTERNAL', '', '',                TRUE, 'ACTIVE', 4521),
    ('wf:action:execute',         '执行受控动作','BUTTON', 'menu:workflow:start',      '',                      '',                        'INTERNAL', '', '',                TRUE, 'ACTIVE', 4522),
    ('menu:workflow:tasks',       '我的待办',   'MENU',   'menu:workflow',            '/workflow/tasks',       'WorkflowTasksView',       'INTERNAL', '', 'Finished',        TRUE, 'ACTIVE', 453),
    ('wf:task:handle',            '审批办理',   'BUTTON', 'menu:workflow:tasks',      '',                      '',                        'INTERNAL', '', '',                TRUE, 'ACTIVE', 4531),
    ('menu:workflow:instances',   '流程监控',   'MENU',   'menu:workflow',            '/workflow/instances',   'WorkflowInstancesView',   'INTERNAL', '', 'DataBoard',       TRUE, 'ACTIVE', 454),
    ('wf:instance:terminate',     '终止实例',   'BUTTON', 'menu:workflow:instances',  '',                      '',                        'INTERNAL', '', '',                TRUE, 'ACTIVE', 4541)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code LIKE 'menu:workflow%' OR perm_code LIKE 'wf:%'
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
VALUES
    ('default', 'DEVELOPER', 'menu:workflow'),
    ('default', 'DEVELOPER', 'menu:workflow:start'),
    ('default', 'DEVELOPER', 'wf:instance:start'),
    ('default', 'DEVELOPER', 'wf:action:execute'),
    ('default', 'DEVELOPER', 'menu:workflow:tasks'),
    ('default', 'DEVELOPER', 'wf:task:handle'),
    ('default', 'GUEST',     'menu:workflow'),
    ('default', 'GUEST',     'menu:workflow:start'),
    ('default', 'GUEST',     'wf:instance:start'),
    ('default', 'GUEST',     'menu:workflow:tasks'),
    ('default', 'GUEST',     'wf:task:handle')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- 11.2 内置示范流程：采购智能审批流（演示 START -> AI_LLM -> CONDITION -> APPROVAL -> END 全链路）
INSERT INTO workflow_center.wf_definition
    (id, tenant_id, org_id, flow_code, flow_name, category, icon, description, current_version, draft_graph, draft_form, status, created_by, updated_by)
VALUES (
    '70000000-0000-0000-0000-000000000001',
    'default',
    '30000000-0000-0000-0000-000000000001',
    'smart_purchase_approval',
    '采购智能审批流',
    'HYBRID',
    'Share',
    '融合 AI 初审风险评估 + 条件金额分流 + 人工审批的标准示范流程',
    1,
    '{
      "nodes": [
        {"id": "start_1", "type": "START", "label": "发起采购申请", "position": {"x": 80, "y": 180}, "config": {}},
        {"id": "ai_1", "type": "AI_LLM", "label": "AI 合规与风险初审", "position": {"x": 320, "y": 180}, "config": {"modelDefinitionId": "", "systemPrompt": "你是企业采购合规审查专家。请评估采购申请的风险等级（LOW 或 HIGH），并给出简短审阅建议。严格返回 JSON：{\"riskLevel\":\"LOW|HIGH\",\"summary\":\"审阅摘要\"}。", "userPrompt": "采购物品：{{start.itemName}}\n预算金额：{{start.amount}} 元\n申请理由：{{start.reason}}", "outputJson": true}},
        {"id": "cond_1", "type": "CONDITION", "label": "金额与风险分流", "position": {"x": 580, "y": 180}, "config": {"branches": [{"id": "b_high", "label": "高额或高风险", "expression": "start.amount", "operator": "GTE", "value": "10000"}, {"id": "b_default", "label": "常规采购", "isDefault": true}]}},
        {"id": "approve_high", "type": "APPROVAL", "label": "高管与研发会签", "position": {"x": 860, "y": 80}, "config": {"approvalMode": "ALL", "assigneeIds": ["10000000-0000-0000-0000-000000000001", "10000000-0000-0000-0000-000000000002"], "assigneeNames": ["系统管理员", "研发工程师"]}},
        {"id": "approve_low", "type": "APPROVAL", "label": "主管快速审批", "position": {"x": 860, "y": 280}, "config": {"approvalMode": "ANY", "assigneeIds": ["10000000-0000-0000-0000-000000000001"], "assigneeNames": ["系统管理员"]}},
        {"id": "end_1", "type": "END", "label": "流程归档", "position": {"x": 1140, "y": 180}, "config": {}}
      ],
      "edges": [
        {"id": "e1", "source": "start_1", "target": "ai_1"},
        {"id": "e2", "source": "ai_1", "target": "cond_1"},
        {"id": "e3", "source": "cond_1", "target": "approve_high", "sourceHandle": "b_high", "label": "金额>=10000"},
        {"id": "e4", "source": "cond_1", "target": "approve_low", "sourceHandle": "b_default", "label": "常规采购"},
        {"id": "e5", "source": "approve_high", "target": "end_1"},
        {"id": "e6", "source": "approve_low", "target": "end_1"}
      ]
    }'::jsonb,
    '[
      {"field": "itemName", "label": "采购物品名称", "type": "text", "required": true, "placeholder": "如：GPU 训练服务器"},
      {"field": "amount", "label": "预算金额（元）", "type": "number", "required": true, "placeholder": "如：15000"},
      {"field": "reason", "label": "申请理由", "type": "textarea", "required": true, "placeholder": "请说明采购用途与必要性"}
    ]'::jsonb,
    'PUBLISHED',
    'system',
    'system'
) ON CONFLICT (id) DO NOTHING;

INSERT INTO workflow_center.wf_definition_version
    (id, tenant_id, definition_id, version, graph_json, form_schema, published_by)
SELECT
    '71000000-0000-0000-0000-000000000001',
    tenant_id,
    id,
    1,
    draft_graph,
    draft_form,
    'system'
FROM workflow_center.wf_definition
WHERE id = '70000000-0000-0000-0000-000000000001'
ON CONFLICT (definition_id, version) DO NOTHING;

-- ============================================================================
-- 12. 外部接口管理与多协议集成中心（integration_center）
-- ============================================================================
CREATE SCHEMA IF NOT EXISTS integration_center;

CREATE TABLE IF NOT EXISTS integration_center.int_system (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    org_id UUID,
    system_code VARCHAR(64) NOT NULL,
    system_name VARCHAR(128) NOT NULL,
    base_url VARCHAR(512) NOT NULL,
    default_protocol VARCHAR(32) NOT NULL DEFAULT 'REST',
    auth_type VARCHAR(32) NOT NULL DEFAULT 'NONE',
    auth_config_enc TEXT NOT NULL DEFAULT '',
    timeout_ms INT NOT NULL DEFAULT 15000,
    description VARCHAR(512) NOT NULL DEFAULT '',
    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
    controlled_write_action BOOLEAN NOT NULL DEFAULT FALSE,
    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_by VARCHAR(64) NOT NULL DEFAULT 'system',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    deleted BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_int_system_tenant_code
    ON integration_center.int_system (tenant_id, system_code)
    WHERE deleted = FALSE;

CREATE TABLE IF NOT EXISTS integration_center.int_endpoint (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    org_id UUID,
    system_id UUID NOT NULL,
    endpoint_code VARCHAR(100) NOT NULL,
    endpoint_name VARCHAR(128) NOT NULL,
    protocol VARCHAR(32) NOT NULL DEFAULT 'REST',
    http_method VARCHAR(16) NOT NULL DEFAULT 'POST',
    path VARCHAR(512) NOT NULL DEFAULT '',
    soap_action VARCHAR(256) NOT NULL DEFAULT '',
    content_type VARCHAR(128) NOT NULL DEFAULT '',
    headers_template TEXT NOT NULL DEFAULT '{}',
    query_template TEXT NOT NULL DEFAULT '{}',
    body_template TEXT NOT NULL DEFAULT '',
    success_rule TEXT NOT NULL DEFAULT '{}',
    extract_rules TEXT NOT NULL DEFAULT '{}',
    timeout_ms INT NOT NULL DEFAULT 0,
    description VARCHAR(512) NOT NULL DEFAULT '',
    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
    controlled_write_action BOOLEAN NOT NULL DEFAULT FALSE,
    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_by VARCHAR(64) NOT NULL DEFAULT 'system',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    deleted BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_int_endpoint_tenant_code
    ON integration_center.int_endpoint (tenant_id, endpoint_code)
    WHERE deleted = FALSE;

CREATE INDEX IF NOT EXISTS idx_int_endpoint_system
    ON integration_center.int_endpoint (tenant_id, system_id)
    WHERE deleted = FALSE;

CREATE TABLE IF NOT EXISTS integration_center.int_invoke_log (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    org_id UUID,
    system_id UUID,
    system_code VARCHAR(64) NOT NULL DEFAULT '',
    endpoint_id UUID,
    endpoint_code VARCHAR(100) NOT NULL DEFAULT '',
    endpoint_name VARCHAR(128) NOT NULL DEFAULT '',
    protocol VARCHAR(32) NOT NULL DEFAULT 'REST',
    caller_module VARCHAR(32) NOT NULL DEFAULT 'DEBUG',
    caller_ref_id VARCHAR(128) NOT NULL DEFAULT '',
    request_url VARCHAR(1024) NOT NULL DEFAULT '',
    http_method VARCHAR(16) NOT NULL DEFAULT 'POST',
    request_headers TEXT NOT NULL DEFAULT '{}',
    request_body TEXT NOT NULL DEFAULT '',
    request_params TEXT NOT NULL DEFAULT '{}',
    status_code INT NOT NULL DEFAULT 0,
    response_body TEXT NOT NULL DEFAULT '',
    extracted_data TEXT NOT NULL DEFAULT '{}',
    success BOOLEAN NOT NULL DEFAULT FALSE,
    error_message TEXT NOT NULL DEFAULT '',
    duration_ms BIGINT NOT NULL DEFAULT 0,
    sanitized_flag BOOLEAN,
    has_extra_headers BOOLEAN,
    created_by VARCHAR(64) NOT NULL DEFAULT 'system',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_int_invoke_log_tenant_time
    ON integration_center.int_invoke_log (tenant_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_int_invoke_log_endpoint
    ON integration_center.int_invoke_log (tenant_id, endpoint_code, created_at DESC);

ALTER TABLE integration_center.int_system ADD COLUMN IF NOT EXISTS org_id UUID;
ALTER TABLE integration_center.int_endpoint ADD COLUMN IF NOT EXISTS org_id UUID;
ALTER TABLE integration_center.int_endpoint ADD COLUMN IF NOT EXISTS controlled_write_action BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE integration_center.int_invoke_log ADD COLUMN IF NOT EXISTS org_id UUID;
ALTER TABLE integration_center.int_invoke_log ADD COLUMN IF NOT EXISTS sanitized_flag BOOLEAN;
ALTER TABLE integration_center.int_invoke_log ADD COLUMN IF NOT EXISTS has_extra_headers BOOLEAN;

INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, link_type, link_url, icon, visible, status, sort_order)
VALUES
    ('menu:integration',             '集成中心',     'DIR',    '',                             '/integration',           'Layout',                'INTERNAL', '', 'Connection', TRUE, 'ACTIVE', 46),
    ('menu:system:integration',      '外部接口管理', 'MENU',   'menu:integration',             '/integration/endpoints', 'IntegrationManageView', 'INTERNAL', '', 'Connection', TRUE, 'ACTIVE', 461),
    ('integration:system:manage',    '管理外部系统', 'BUTTON', 'menu:system:integration',      '',                       '',                      'INTERNAL', '', '',           TRUE, 'ACTIVE', 4611),
    ('integration:endpoint:manage',  '管理外部接口', 'BUTTON', 'menu:system:integration',      '',                       '',                      'INTERNAL', '', '',           TRUE, 'ACTIVE', 4612),
    ('integration:endpoint:debug',   '在线调试接口', 'BUTTON', 'menu:system:integration',      '',                       '',                      'INTERNAL', '', '',           TRUE, 'ACTIVE', 4613),
    ('menu:system:integration-logs', '接口调用日志', 'MENU',   'menu:integration',             '/integration/logs',      'IntegrationLogsView',   'INTERNAL', '', 'Tickets',    TRUE, 'ACTIVE', 462),
    ('integration:log:retry',        '重放调用记录', 'BUTTON', 'menu:system:integration-logs', '',                       '',                      'INTERNAL', '', '',           TRUE, 'ACTIVE', 4621)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code = 'menu:integration' OR perm_code LIKE 'menu:system:integration%' OR perm_code LIKE 'integration:%'
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- Token 配额管理数据字典与菜单权限种子
INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000036', 'default', 'ai_quota_scope_type',    'Token 配额维度', 'ACTIVE', TRUE, 'AI Token 配额规则生效维度', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000037', 'default', 'ai_quota_exceed_action', '配额超额策略',   'ACTIVE', TRUE, 'Token 达到上限后的处理动作', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000038', 'default', 'ai_usage_scene',         'Token 消费场景', 'ACTIVE', TRUE, 'AI Token 消耗归属业务场景',  'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000361', 'default', 'ai_quota_scope_type', '租户默认',     'TENANT_DEFAULT', 'info',    TRUE,  10, 'ACTIVE', '租户级兜底默认配额',       'system', 'system'),
    ('61000000-0000-0000-0000-000000000362', 'default', 'ai_quota_scope_type', '组织默认',     'ORG',            'primary', FALSE, 20, 'ACTIVE', '按用户激活组织生效的配额', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000363', 'default', 'ai_quota_scope_type', '角色配额',     'ROLE',           'warning', FALSE, 30, 'ACTIVE', '按角色编码生效的配额',     'system', 'system'),
    ('61000000-0000-0000-0000-000000000364', 'default', 'ai_quota_scope_type', '个人专属',     'USER',           'success', FALSE, 40, 'ACTIVE', '针对单个用户的最高优配额', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000365', 'default', 'ai_quota_scope_type', '工作流组织池', 'WORKFLOW_ORG',   'danger',  FALSE, 50, 'ACTIVE', '审批流 AI 节点组织业务池', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000371', 'default', 'ai_quota_exceed_action', '超额阻断',   'BLOCK', 'danger',  TRUE,  10, 'ACTIVE', '达到配额上限后拒绝请求', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000372', 'default', 'ai_quota_exceed_action', '仅告警放行', 'WARN',  'warning', FALSE, 20, 'ACTIVE', '达到配额上限仅记录告警', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000381', 'default', 'ai_usage_scene', '个人对话',   'CHAT',     'primary', TRUE,  10, 'ACTIVE', '用户 AI 对话流式消耗',     'system', 'system'),
    ('61000000-0000-0000-0000-000000000382', 'default', 'ai_usage_scene', '审批工作流', 'WORKFLOW', 'warning', FALSE, 20, 'ACTIVE', '工作流 AI 节点消耗',       'system', 'system'),
    ('61000000-0000-0000-0000-000000000383', 'default', 'ai_usage_scene', '后台任务',   'SYSTEM',   'info',    FALSE, 30, 'ACTIVE', '记忆提取或系统定时任务',   'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, link_type, link_url, icon, visible, status, sort_order)
VALUES
    ('menu:quotas',     'Token 配额管理', 'MENU',   'menu:ai',     '/ai/quotas', 'TokenQuotasView', 'INTERNAL', '', 'Coin', TRUE, 'ACTIVE', 26),
    ('ai:quota:read',   '查看配额与流水', 'BUTTON', 'menu:quotas', '',        '',                'INTERNAL', '', '',     TRUE, 'ACTIVE', 261),
    ('ai:quota:manage', '管理配额规则',   'BUTTON', 'menu:quotas', '',        '',                'INTERNAL', '', '',     TRUE, 'ACTIVE', 262)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code IN ('menu:quotas', 'ai:quota:read', 'ai:quota:manage')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- 登录日志数据字典与菜单权限种子
INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000039', 'default', 'audit_login_event_type', '登录事件类型', 'ACTIVE', TRUE, '审计中心登录日志事件分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000040', 'default', 'audit_login_status',     '登录结果状态', 'ACTIVE', TRUE, '审计中心登录结果状态',     'system', 'system'),
    ('60000000-0000-0000-0000-000000000041', 'default', 'audit_login_method',     '登录认证方式', 'ACTIVE', TRUE, '审计中心登录认证方式',     'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000391', 'default', 'audit_login_event_type', '用户登录', 'LOGIN',      'primary', TRUE,  10, 'ACTIVE', '账号登录认证事件',     'system', 'system'),
    ('61000000-0000-0000-0000-000000000392', 'default', 'audit_login_event_type', '主动登出', 'LOGOUT',     'info',    FALSE, 20, 'ACTIVE', '用户主动退出登录会话', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000393', 'default', 'audit_login_event_type', '切换组织', 'SWITCH_ORG', 'warning', FALSE, 30, 'ACTIVE', '切换当前激活组织身份', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000401', 'default', 'audit_login_status', '成功', 'SUCCESS', 'success', TRUE,  10, 'ACTIVE', '认证或会话操作成功', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000402', 'default', 'audit_login_status', '失败', 'FAILED',  'danger',  FALSE, 20, 'ACTIVE', '认证校验失败',       'system', 'system'),

    ('61000000-0000-0000-0000-000000000411', 'default', 'audit_login_method', '账号密码',    'PASSWORD', 'primary', TRUE,  10, 'ACTIVE', '用户名密码登录认证', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000412', 'default', 'audit_login_method', 'OAuth2 授权', 'OAUTH2',   'success', FALSE, 20, 'ACTIVE', '标准 OAuth2 授权登录', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, link_type, link_url, icon, visible, status, sort_order)
VALUES
    ('menu:audit:login-logs', '登录日志',     'MENU',   'menu:audit',            '/audit/login-logs', 'AuditLoginLogsView', 'INTERNAL', '', 'Key', TRUE, 'ACTIVE', 64),
    ('audit:login:export',    '导出登录日志', 'BUTTON', 'menu:audit:login-logs', '',                  '',                   'INTERNAL', '', '',    TRUE, 'ACTIVE', 641)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code IN ('menu:audit:login-logs', 'audit:login:export')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- 高优先级业务状态 / 类型 / 策略统一数据字典种子（数据权限、知识库、模型健康、集成状态、定时任务、审计状态、工作流策略与监听）
INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000042', 'default', 'sys_data_scope',              '数据权限范围',       'ACTIVE', TRUE, '角色五级组织数据权限可见范围',       'system', 'system'),
    ('60000000-0000-0000-0000-000000000043', 'default', 'kb_chunk_strategy',           '知识库切块策略',     'ACTIVE', TRUE, '知识库文档结构化解析切块方案',       'system', 'system'),
    ('60000000-0000-0000-0000-000000000044', 'default', 'kb_doc_parse_status',         '文档解析状态',       'ACTIVE', TRUE, '知识库文档异步解析与向量建索状态',   'system', 'system'),
    ('60000000-0000-0000-0000-000000000045', 'default', 'kb_doc_file_type',            '知识库文档类型',     'ACTIVE', TRUE, '知识库支持的文档文件格式筛选分类',   'system', 'system'),
    ('60000000-0000-0000-0000-000000000046', 'default', 'ai_provider_health_status',   '模型供应商健康状态', 'ACTIVE', TRUE, '大模型供应商连通性探活结果状态',     'system', 'system'),
    ('60000000-0000-0000-0000-000000000047', 'default', 'integration_status',          '外部集成启停状态',   'ACTIVE', TRUE, '外部系统与外部接口定义启停状态',     'system', 'system'),
    ('60000000-0000-0000-0000-000000000048', 'default', 'job_status',                  '定时任务运行状态',   'ACTIVE', TRUE, '分布式定时任务启停调度状态',         'system', 'system'),
    ('60000000-0000-0000-0000-000000000049', 'default', 'job_trigger_status',          '任务调度结果状态',   'ACTIVE', TRUE, '定时任务单次触发调度派发结果',       'system', 'system'),
    ('60000000-0000-0000-0000-000000000050', 'default', 'audit_alert_status',          '安全告警状态',       'ACTIVE', TRUE, '审计中心实时异常告警全生命周期状态', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000051', 'default', 'audit_trace_status',          'Agent 轨迹状态',     'ACTIVE', TRUE, 'Agent 审计步骤执行结果与拦截状态',   'system', 'system'),
    ('60000000-0000-0000-0000-000000000052', 'default', 'audit_archive_status',        '审计归档状态',       'ACTIVE', TRUE, '审计日志冷热分离归档执行状态',       'system', 'system'),
    ('60000000-0000-0000-0000-000000000053', 'default', 'wf_approval_mode',            '工作流审批方式',     'ACTIVE', TRUE, '人工审批节点多人会签/或签/依次审批', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000054', 'default', 'wf_reject_strategy',          '工作流驳回策略',     'ACTIVE', TRUE, '人工审批节点驳回退回目标路由策略',   'system', 'system'),
    ('60000000-0000-0000-0000-000000000055', 'default', 'wf_listener_event',           '工作流监听事件',     'ACTIVE', TRUE, '流程节点业务监听器触发时机类型',     'system', 'system'),
    ('60000000-0000-0000-0000-000000000056', 'default', 'wf_listener_exec_mode',       '监听器执行方式',     'ACTIVE', TRUE, '流程业务监听器同步或异步调用模式',   'system', 'system'),
    ('60000000-0000-0000-0000-000000000057', 'default', 'wf_listener_failure_policy',  '监听器失败策略',     'ACTIVE', TRUE, '流程业务监听器调用异常时的容错策略', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000421', 'default', 'sys_data_scope', '全部数据',     'ALL',           'danger',  FALSE, 10, 'ACTIVE', '可查看和操作本租户全部组织数据',               'system', 'system'),
    ('61000000-0000-0000-0000-000000000422', 'default', 'sys_data_scope', '本组织及下级', 'ORG_AND_CHILD', 'primary', TRUE,  20, 'ACTIVE', '可查看当前激活组织及其全部子孙组织数据',       'system', 'system'),
    ('61000000-0000-0000-0000-000000000423', 'default', 'sys_data_scope', '自定义组织',   'CUSTOM',        'warning', FALSE, 30, 'ACTIVE', '仅可查看勾选的指定组织数据',                   'system', 'system'),
    ('61000000-0000-0000-0000-000000000424', 'default', 'sys_data_scope', '仅本组织',     'ORG',           'success', FALSE, 40, 'ACTIVE', '仅可查看当前激活组织自身的数据',               'system', 'system'),
    ('61000000-0000-0000-0000-000000000425', 'default', 'sys_data_scope', '仅本人',       'SELF',          'info',    FALSE, 50, 'ACTIVE', '仅可查看在当前激活组织下由本人创建的数据',     'system', 'system'),

    ('61000000-0000-0000-0000-000000000431', 'default', 'kb_chunk_strategy', '语义分块（推荐）',     'RECURSIVE',    'primary', TRUE,  10, 'ACTIVE', '结构感知语义分块（推荐）',       'system', 'system'),
    ('61000000-0000-0000-0000-000000000432', 'default', 'kb_chunk_strategy', '父子分块',             'PARENT_CHILD', 'success', FALSE, 20, 'ACTIVE', '小块精准检索、大块上下文召回',   'system', 'system'),
    ('61000000-0000-0000-0000-000000000433', 'default', 'kb_chunk_strategy', 'Markdown 标题分块',    'MARKDOWN',     'info',    FALSE, 30, 'ACTIVE', '按 Markdown 标题层级切分',       'system', 'system'),
    ('61000000-0000-0000-0000-000000000434', 'default', 'kb_chunk_strategy', '段落 / 自定义分隔符',  'PARAGRAPH',    'warning', FALSE, 40, 'ACTIVE', '按空行或自定义分隔符切块',       'system', 'system'),
    ('61000000-0000-0000-0000-000000000435', 'default', 'kb_chunk_strategy', '固定字符滑窗',         'FIXED',        'info',    FALSE, 50, 'ACTIVE', '固定长度滑动窗口切块',           'system', 'system'),

    ('61000000-0000-0000-0000-000000000441', 'default', 'kb_doc_parse_status', '待解析',   'PENDING', 'info',    FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000442', 'default', 'kb_doc_parse_status', '解析中',   'PARSING', 'warning', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000443', 'default', 'kb_doc_parse_status', '已就绪',   'READY',   'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000444', 'default', 'kb_doc_parse_status', '解析失败', 'FAILED',  'danger',  FALSE, 40, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000451', 'default', 'kb_doc_file_type', 'PDF',           'pdf',  'danger',  FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000452', 'default', 'kb_doc_file_type', 'Word (docx)',   'docx', 'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000453', 'default', 'kb_doc_file_type', 'Excel (xlsx)',  'xlsx', 'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000454', 'default', 'kb_doc_file_type', 'PPT (pptx)',    'pptx', 'warning', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000455', 'default', 'kb_doc_file_type', 'Markdown',      'md',   'primary', FALSE, 50, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000456', 'default', 'kb_doc_file_type', '纯文本 (txt)',  'txt',  'info',    FALSE, 60, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000457', 'default', 'kb_doc_file_type', 'CSV',           'csv',  'success', FALSE, 70, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000458', 'default', 'kb_doc_file_type', 'JSON',          'json', 'warning', FALSE, 80, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000459', 'default', 'kb_doc_file_type', 'HTML',          'html', 'info',    FALSE, 90, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000461', 'default', 'ai_provider_health_status', '正常',   'UP',      'success', FALSE, 10, 'ACTIVE', '最近探活连通正常', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000462', 'default', 'ai_provider_health_status', '异常',   'DOWN',    'danger',  FALSE, 20, 'ACTIVE', '最近探活不可达',   'system', 'system'),
    ('61000000-0000-0000-0000-000000000463', 'default', 'ai_provider_health_status', '未检测', 'UNKNOWN', 'info',    TRUE,  30, 'ACTIVE', '尚未执行连通探活', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000471', 'default', 'integration_status', '启用', 'ENABLED',  'success', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000472', 'default', 'integration_status', '停用', 'DISABLED', 'info',    FALSE, 20, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000481', 'default', 'job_status', '运行中', '1', 'success', FALSE, 10, 'ACTIVE', '处于正常调度周期内', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000482', 'default', 'job_status', '已暂停', '0', 'info',    TRUE,  20, 'ACTIVE', '已暂停触发调度',     'system', 'system'),

    ('61000000-0000-0000-0000-000000000491', 'default', 'job_trigger_status', '待调度', 'PENDING', 'warning', FALSE, 10, 'ACTIVE', '调度派发初始化中', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000492', 'default', 'job_trigger_status', '成功',   'SUCCESS', 'success', FALSE, 20, 'ACTIVE', '',                 'system', 'system'),
    ('61000000-0000-0000-0000-000000000493', 'default', 'job_trigger_status', '失败',   'FAILED',  'danger',  FALSE, 30, 'ACTIVE', '',                 'system', 'system'),

    ('61000000-0000-0000-0000-000000000501', 'default', 'audit_alert_status', '待处置', 'OPEN',         'danger',  FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000502', 'default', 'audit_alert_status', '已确认', 'ACKNOWLEDGED', 'warning', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000503', 'default', 'audit_alert_status', '已解决', 'RESOLVED',     'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000504', 'default', 'audit_alert_status', '已忽略', 'IGNORED',      'info',    FALSE, 40, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000511', 'default', 'audit_trace_status', '正常',   'SUCCESS', 'success', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000512', 'default', 'audit_trace_status', '失败',   'FAILED',  'danger',  FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000513', 'default', 'audit_trace_status', '已拦截', 'BLOCKED', 'danger',  FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000521', 'default', 'audit_archive_status', '成功',   'SUCCESS', 'success', FALSE, 10, 'ACTIVE', '',                     'system', 'system'),
    ('61000000-0000-0000-0000-000000000522', 'default', 'audit_archive_status', '失败',   'FAILED',  'danger',  FALSE, 20, 'ACTIVE', '',                     'system', 'system'),
    ('61000000-0000-0000-0000-000000000523', 'default', 'audit_archive_status', '已跳过', 'SKIPPED', 'info',    FALSE, 30, 'ACTIVE', '无超过保留期的待归档数据', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000531', 'default', 'wf_approval_mode', '或签 / 单签', 'ANY',        'primary', TRUE,  10, 'ACTIVE', '任一审批人通过即可流转',     'system', 'system'),
    ('61000000-0000-0000-0000-000000000532', 'default', 'wf_approval_mode', '会签（全票）','ALL',        'warning', FALSE, 20, 'ACTIVE', '按比例或全员审批通过后流转', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000533', 'default', 'wf_approval_mode', '依次审批',    'SEQUENTIAL', 'success', FALSE, 30, 'ACTIVE', '按顺序逐级串行审批',         'system', 'system'),

    ('61000000-0000-0000-0000-000000000541', 'default', 'wf_reject_strategy', '驳回上一级',     'PREVIOUS',    'warning', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000542', 'default', 'wf_reject_strategy', '驳回到起始节点', 'START',       'primary', FALSE, 20, 'ACTIVE', '退回给发起人修改后重提', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000543', 'default', 'wf_reject_strategy', '驳回到指定节点', 'SPECIFIC',    'info',    FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000544', 'default', 'wf_reject_strategy', '用户自选',       'USER_SELECT', 'success', FALSE, 40, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000551', 'default', 'wf_listener_event', '节点进入前', 'NODE_ENTER',    'info',    FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000552', 'default', 'wf_listener_event', '节点完成后', 'NODE_COMPLETE', 'success', TRUE,  20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000553', 'default', 'wf_listener_event', '待办生成时', 'TASK_CREATED',  'primary', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000554', 'default', 'wf_listener_event', '审批同意时', 'TASK_APPROVED', 'success', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000555', 'default', 'wf_listener_event', '审批驳回时', 'TASK_REJECTED', 'danger',  FALSE, 50, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000561', 'default', 'wf_listener_exec_mode', '同步执行', 'SYNC',  'warning', TRUE,  10, 'ACTIVE', '支持业务阻断与变量回写', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000562', 'default', 'wf_listener_exec_mode', '异步执行', 'ASYNC', 'info',    FALSE, 20, 'ACTIVE', '不阻塞审批响应',         'system', 'system'),

    ('61000000-0000-0000-0000-000000000571', 'default', 'wf_listener_failure_policy', '阻断回滚',   'BLOCK',  'danger',  FALSE, 10, 'ACTIVE', '仅同步执行支持', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000572', 'default', 'wf_listener_failure_policy', '记录并继续', 'IGNORE', 'info',    TRUE,  20, 'ACTIVE', '',               'system', 'system'),
    ('61000000-0000-0000-0000-000000000573', 'default', 'wf_listener_failure_policy', '失败可重试', 'RETRY',  'warning', FALSE, 30, 'ACTIVE', '',               'system', 'system')
ON CONFLICT (id) DO NOTHING;

-- 链路追踪外链菜单（挂载在审计中心 menu:audit 下，默认外链跳转监控台）
INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, link_type, link_url, icon, visible, status, sort_order)
VALUES
    ('menu:audit:trace-monitor', '链路追踪', 'MENU', 'menu:audit', '/audit/trace-monitor', '', 'EXTERNAL', 'https://cudx.daoxincc.cn/skywalking', 'Connection', TRUE, 'ACTIVE', 65)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code = 'menu:audit:trace-monitor'
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- RAG 检索评测与归因数据字典及菜单权限种子
INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000058', 'default', 'rag_eval_run_status', '评测实验状态', 'ACTIVE', TRUE, 'RAG 检索评测实验异步运行状态', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000059', 'default', 'rag_eval_error_type', '检索归因类型', 'ACTIVE', TRUE, 'RAG 单条 Query 检索错误分析归因分类', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000063', 'default', 'kb_parse_mode',       '文档解析模式', 'ACTIVE', TRUE, '知识库 PDF/复杂文档结构化与多模态视觉解析模式', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000631', 'default', 'kb_parse_mode', '标准本地解析',         'STANDARD',       'info',    TRUE,  10, 'ACTIVE', '纯本地结构化解析，支持表格提取与分栏重排，零模型调用成本', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000632', 'default', 'kb_parse_mode', '智能多模态增强（推荐）', 'AUTO',           'primary', FALSE, 20, 'ACTIVE', '常规页本地解析，含图表/位图/扫描件的复杂页自动调用视觉大模型还原', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000633', 'default', 'kb_parse_mode', '全页视觉高精度解析',   'HIGH_PRECISION', 'success', FALSE, 30, 'ACTIVE', '全页启用视觉大模型深度版面解析（受单文档页数上限保护，不可用时自动降级本地）', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000581', 'default', 'rag_eval_run_status', '排队中', 'PENDING',   'info',    FALSE, 10, 'ACTIVE', '等待评测执行器调度', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000582', 'default', 'rag_eval_run_status', '评测中', 'RUNNING',   'primary', FALSE, 20, 'ACTIVE', '正在批量执行检索采样与指标计算', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000583', 'default', 'rag_eval_run_status', '已完成', 'COMPLETED', 'success', FALSE, 30, 'ACTIVE', '全部 Query 评测完成', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000584', 'default', 'rag_eval_run_status', '已取消', 'CANCELLED', 'warning', FALSE, 40, 'ACTIVE', '人工主动中止评测任务', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000585', 'default', 'rag_eval_run_status', '失败',   'FAILED',    'danger',  FALSE, 50, 'ACTIVE', '评测运行过程中发生异常', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000591', 'default', 'rag_eval_error_type', '命中达标',     'PASS',                  'success', FALSE, 10, 'ACTIVE', '常规题命中 Top-K 或域外题正确拒答', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000592', 'default', 'rag_eval_error_type', '召回错误',     'RECALL_MISS',           'danger',  FALSE, 20, 'ACTIVE', '向量路与全文路均未召回正例', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000593', 'default', 'rag_eval_error_type', '融合截断',     'FUSION_DROP',           'warning', FALSE, 30, 'ACTIVE', '单路命中但在融合截断至 Top-20 时被挤掉', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000594', 'default', 'rag_eval_error_type', '排序错误',     'RANKING_ERROR',         'danger',  FALSE, 40, 'ACTIVE', '正例进入 Top-20 但重排后跌出 Top-K 或未进 Top-1', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000595', 'default', 'rag_eval_error_type', '阈值误杀',     'THRESHOLD_ERROR',       'warning', FALSE, 50, 'ACTIVE', '正例排在前列但低于相关性阈值被过滤', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000596', 'default', 'rag_eval_error_type', '域外误召回',   'OOD_FALSE_POSITIVE',    'danger',  FALSE, 60, 'ACTIVE', '域外拒答题高于阈值错误返回候选', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000597', 'default', 'rag_eval_error_type', '疑似标注问题', 'SUSPECTED_LABEL_NOISE', 'primary', FALSE, 70, 'ACTIVE', 'Top-3 出现高精排分负例，疑似漏标或重复文档', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000598', 'default', 'rag_eval_error_type', '确认标注问题', 'LABEL_ISSUE',           'info',    FALSE, 80, 'ACTIVE', '人工复核确认为标注错误或遗漏', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, icon, visible, status, sort_order)
VALUES
    ('menu:knowledge:eval', '检索评测与归因', 'MENU',   'menu:ai',             '/knowledge/eval', 'KbEvalView', 'DataAnalysis', TRUE, 'ACTIVE', 21),
    ('kb:eval:view',        '查看检索评测',   'BUTTON', 'menu:knowledge:eval', '',                '',           '',             TRUE, 'ACTIVE', 214),
    ('kb:eval:manage',      '维护评测与标注', 'BUTTON', 'menu:knowledge:eval', '',                '',           '',             TRUE, 'ACTIVE', 215),
    ('kb:eval:run',         '执行评测实验',   'BUTTON', 'menu:knowledge:eval', '',                '',           '',             TRUE, 'ACTIVE', 216)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code IN ('menu:knowledge:eval', 'kb:eval:view', 'kb:eval:manage', 'kb:eval:run')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- =====================================================================
-- Agent 全链路可观测性（Agent Trace Explorer：Run 汇总 + 层级化 Span 树）
-- =====================================================================
CREATE TABLE IF NOT EXISTS agent_runtime.agent_trace_run (
    id                UUID           PRIMARY KEY DEFAULT uuidv7(),
    run_id            VARCHAR(64)    NOT NULL,
    trace_id          VARCHAR(64),
    tenant_id         VARCHAR(64)    NOT NULL DEFAULT 'default',
    org_id            UUID,
    user_id           VARCHAR(64),
    username          VARCHAR(128),
    session_id        VARCHAR(128),
    source_scene      VARCHAR(32)    NOT NULL DEFAULT 'CHAT',
    agent_app_id      UUID,
    agent_code        VARCHAR(128),
    agent_version     VARCHAR(64),
    prompt_version    VARCHAR(128),
    model_name        VARCHAR(128),
    provider_type     VARCHAR(64),
    status            VARCHAR(32)    NOT NULL DEFAULT 'RUNNING',
    error_message     TEXT,
    has_error         BOOLEAN        NOT NULL DEFAULT FALSE,
    has_hitl          BOOLEAN        NOT NULL DEFAULT FALSE,
    input_preview     TEXT,
    output_preview    TEXT,
    ttft_ms           BIGINT,
    total_duration_ms BIGINT         NOT NULL DEFAULT 0,
    prompt_tokens     BIGINT         NOT NULL DEFAULT 0,
    completion_tokens BIGINT         NOT NULL DEFAULT 0,
    cached_tokens     BIGINT         NOT NULL DEFAULT 0,
    total_tokens      BIGINT         NOT NULL DEFAULT 0,
    estimated_cost    NUMERIC(16, 6) NOT NULL DEFAULT 0,
    span_count        INT            NOT NULL DEFAULT 0,
    tool_call_count   INT            NOT NULL DEFAULT 0,
    tool_error_count  INT            NOT NULL DEFAULT 0,
    rag_call_count    INT            NOT NULL DEFAULT 0,
    rag_hit_count     INT            NOT NULL DEFAULT 0,
    metadata          JSONB          NOT NULL DEFAULT '{}'::jsonb,
    started_at        TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    ended_at          TIMESTAMPTZ,
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_trace_run_id
    ON agent_runtime.agent_trace_run (run_id);
CREATE INDEX IF NOT EXISTS idx_agent_trace_run_tenant_started
    ON agent_runtime.agent_trace_run (tenant_id, started_at DESC);
CREATE INDEX IF NOT EXISTS idx_agent_trace_run_agent
    ON agent_runtime.agent_trace_run (tenant_id, agent_code, started_at DESC);
CREATE INDEX IF NOT EXISTS idx_agent_trace_run_status
    ON agent_runtime.agent_trace_run (tenant_id, status, started_at DESC);
CREATE INDEX IF NOT EXISTS idx_agent_trace_run_user
    ON agent_runtime.agent_trace_run (tenant_id, user_id, started_at DESC);
CREATE INDEX IF NOT EXISTS idx_agent_trace_run_flags
    ON agent_runtime.agent_trace_run (tenant_id, has_error, has_hitl, started_at DESC);

CREATE TABLE IF NOT EXISTS agent_runtime.agent_trace_span (
    id                UUID           PRIMARY KEY DEFAULT uuidv7(),
    span_id           VARCHAR(64)    NOT NULL,
    parent_span_id    VARCHAR(64),
    run_id            VARCHAR(64)    NOT NULL,
    trace_id          VARCHAR(64),
    tenant_id         VARCHAR(64)    NOT NULL DEFAULT 'default',
    org_id            UUID,
    span_type         VARCHAR(32)    NOT NULL,
    span_name         VARCHAR(256)   NOT NULL,
    status            VARCHAR(32)    NOT NULL DEFAULT 'SUCCESS',
    seq_no            INT            NOT NULL DEFAULT 0,
    started_at        TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    ended_at          TIMESTAMPTZ,
    duration_ms       BIGINT         NOT NULL DEFAULT 0,
    ttft_ms           BIGINT,
    model_name        VARCHAR(128),
    prompt_version    VARCHAR(128),
    prompt_tokens     BIGINT         NOT NULL DEFAULT 0,
    completion_tokens BIGINT         NOT NULL DEFAULT 0,
    cached_tokens     BIGINT         NOT NULL DEFAULT 0,
    total_tokens      BIGINT         NOT NULL DEFAULT 0,
    estimated_cost    NUMERIC(16, 6) NOT NULL DEFAULT 0,
    tool_name         VARCHAR(128),
    idempotent_hit    BOOLEAN        NOT NULL DEFAULT FALSE,
    rag_hit_count     INT,
    error_code        VARCHAR(64),
    error_message     TEXT,
    input_payload     JSONB          NOT NULL DEFAULT '{}'::jsonb,
    output_payload    JSONB          NOT NULL DEFAULT '{}'::jsonb,
    metadata          JSONB          NOT NULL DEFAULT '{}'::jsonb,
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_trace_span_id
    ON agent_runtime.agent_trace_span (span_id);
CREATE INDEX IF NOT EXISTS idx_agent_trace_span_run
    ON agent_runtime.agent_trace_span (run_id, started_at ASC, seq_no ASC);
CREATE INDEX IF NOT EXISTS idx_agent_trace_span_tenant_type
    ON agent_runtime.agent_trace_span (tenant_id, span_type, started_at DESC);

-- Agent Trace Explorer 数据字典与菜单权限种子
INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000060', 'default', 'agent_trace_status',       '链路执行状态', 'ACTIVE', TRUE, 'Agent Trace Run/Span 运行状态', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000061', 'default', 'agent_trace_span_type',    'Span 节点类型', 'ACTIVE', TRUE, 'Agent Trace 层级化 Span 类型', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000062', 'default', 'agent_trace_source_scene', '链路触发场景', 'ACTIVE', TRUE, 'Agent Trace 执行来源场景',     'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000601', 'default', 'agent_trace_status', '运行中', 'RUNNING',   'primary', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000602', 'default', 'agent_trace_status', '成功',   'SUCCESS',   'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000603', 'default', 'agent_trace_status', '失败',   'ERROR',     'danger',  FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000604', 'default', 'agent_trace_status', '已取消', 'CANCELLED', 'warning', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000605', 'default', 'agent_trace_status', '已拦截', 'BLOCKED',   'danger',  FALSE, 50, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000611', 'default', 'agent_trace_span_type', '用户输入',   'USER_INPUT',     'info',    FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000612', 'default', 'agent_trace_span_type', '模型调用',   'LLM_CALL',       'primary', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000613', 'default', 'agent_trace_span_type', '知识库检索', 'RAG_RETRIEVAL',  'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000614', 'default', 'agent_trace_span_type', '工具调用',   'TOOL_CALL',      'warning', FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000615', 'default', 'agent_trace_span_type', '人工审批',   'HITL_APPROVAL',  'danger',  FALSE, 50, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000616', 'default', 'agent_trace_span_type', '记忆召回',   'MEMORY_RECALL',  'info',    FALSE, 60, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000617', 'default', 'agent_trace_span_type', '安全护栏',   'GUARDRAIL',      'danger',  FALSE, 70, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000618', 'default', 'agent_trace_span_type', '子智能体',   'SUB_AGENT',      'primary', FALSE, 80, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000619', 'default', 'agent_trace_span_type', '最终响应',   'FINAL_RESPONSE', 'success', FALSE, 90, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000621', 'default', 'agent_trace_source_scene', '对话工作台', 'CHAT',     'primary', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000622', 'default', 'agent_trace_source_scene', '工作流节点', 'WORKFLOW', 'warning', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000623', 'default', 'agent_trace_source_scene', '系统调用',   'SYSTEM',   'info',    FALSE, 30, 'ACTIVE', '', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, icon, visible, status, sort_order)
VALUES
    ('menu:ai:traces', '链路可观测',     'MENU',   'menu:ai',        '/ai/traces', 'AgentTracesView', 'Monitor', TRUE, 'ACTIVE', 27),
    ('ai:trace:view',  '查看链路与大盘', 'BUTTON', 'menu:ai:traces', '',           '',                '',        TRUE, 'ACTIVE', 271),
    ('ai:trace:export','导出评测用例',   'BUTTON', 'menu:ai:traces', '',           '',                '',        TRUE, 'ACTIVE', 272)
ON CONFLICT (perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'ADMIN', perm_code
FROM system_admin.sys_permission
WHERE perm_code IN ('menu:ai:traces', 'ai:trace:view', 'ai:trace:export')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT 'default', 'DEVELOPER', perm_code
FROM system_admin.sys_permission
WHERE perm_code IN ('menu:ai:traces', 'ai:trace:view')
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

-- =====================================================================
-- 全栈国际化（i18n）：菜单与数据字典多语言译文列及内置英文种子
-- =====================================================================
ALTER TABLE system_admin.sys_permission
    ADD COLUMN IF NOT EXISTS i18n_labels JSONB NOT NULL DEFAULT '{}'::jsonb;

ALTER TABLE system_admin.sys_dict_item
    ADD COLUMN IF NOT EXISTS i18n_labels JSONB NOT NULL DEFAULT '{}'::jsonb;

-- 预置内置菜单英文译文（幂等合并，不覆盖管理员手工修改）
UPDATE system_admin.sys_permission p
SET i18n_labels = COALESCE(p.i18n_labels, '{}'::jsonb) || jsonb_build_object('en-US', v.en_name)
FROM (VALUES
    ('menu:chat',                 'Chat Workspace'),
    ('menu:ai',                   'AI Center'),
    ('menu:knowledge',            'Knowledge Bases'),
    ('menu:knowledge:eval',       'RAG Evaluation'),
    ('menu:skills',               'Skills'),
    ('menu:models',               'Models'),
    ('menu:agents',               'Agent Apps'),
    ('menu:prompts',              'Prompt Studio'),
    ('menu:quotas',               'Token Quotas'),
    ('menu:ai:traces',            'Trace Explorer'),
    ('menu:workflow',             'Workflow'),
    ('menu:workflow:definitions', 'Process Designer'),
    ('menu:workflow:start',       'Start Process'),
    ('menu:workflow:tasks',       'My Tasks'),
    ('menu:workflow:instances',   'Process Monitor'),
    ('menu:jobs',                 'Scheduled Jobs'),
    ('menu:jobs:list',            'Job Management'),
    ('menu:jobs:logs',            'Job Logs'),
    ('menu:system',               'System'),
    ('menu:system:users',         'Users'),
    ('menu:system:roles',         'Roles & Access'),
    ('menu:system:menus',         'Menus'),
    ('menu:system:orgs',          'Organizations'),
    ('menu:system:files',         'Files'),
    ('menu:system:dicts',         'Dictionaries'),
    ('menu:system:integration',   'Integrations'),
    ('menu:system:integration-logs', 'Integration Logs'),
    ('menu:audit',                'Audit Center'),
    ('menu:audit:overview',       'Audit Overview'),
    ('menu:audit:data-changes',   'Data Change Logs'),
    ('menu:audit:agent-traces',   'Agent Audit Logs'),
    ('menu:audit:login-logs',     'Login Logs'),
    ('menu:audit:trace-monitor',  'Distributed Tracing')
) AS v(perm_code, en_name)
WHERE p.perm_code = v.perm_code
  AND NOT (COALESCE(p.i18n_labels, '{}'::jsonb) ? 'en-US');

-- 预置高频核心内置数据字典项英文译文（幂等合并）
UPDATE system_admin.sys_dict_item d
SET i18n_labels = COALESCE(d.i18n_labels, '{}'::jsonb) || jsonb_build_object('en-US', v.en_label)
FROM (VALUES
    ('sys_enable_status',        'ACTIVE',         'Active'),
    ('sys_enable_status',        'DISABLED',       'Disabled'),
    ('agent_trace_status',       'RUNNING',        'Running'),
    ('agent_trace_status',       'SUCCESS',        'Success'),
    ('agent_trace_status',       'ERROR',          'Error'),
    ('agent_trace_status',       'CANCELLED',      'Cancelled'),
    ('agent_trace_status',       'BLOCKED',        'Blocked'),
    ('agent_trace_span_type',    'USER_INPUT',     'User Input'),
    ('agent_trace_span_type',    'LLM_CALL',       'LLM Call'),
    ('agent_trace_span_type',    'RAG_RETRIEVAL',  'RAG Retrieval'),
    ('agent_trace_span_type',    'TOOL_CALL',      'Tool Call'),
    ('agent_trace_span_type',    'HITL_APPROVAL',  'HITL Approval'),
    ('agent_trace_span_type',    'MEMORY_RECALL',  'Memory Recall'),
    ('agent_trace_span_type',    'GUARDRAIL',      'Guardrail'),
    ('agent_trace_span_type',    'SUB_AGENT',      'Sub-Agent'),
    ('agent_trace_span_type',    'FINAL_RESPONSE', 'Final Response'),
    ('agent_trace_source_scene', 'CHAT',           'Chat Workspace'),
    ('agent_trace_source_scene', 'WORKFLOW',       'Workflow Node'),
    ('agent_trace_source_scene', 'SYSTEM',         'System Call'),
    ('rag_eval_run_status',      'PENDING',        'Pending'),
    ('rag_eval_run_status',      'RUNNING',        'Running'),
    ('rag_eval_run_status',      'COMPLETED',      'Completed'),
    ('rag_eval_run_status',      'CANCELLED',      'Cancelled'),
    ('rag_eval_run_status',      'FAILED',         'Failed'),
    ('ai_model_type',            'CHAT',           'Chat'),
    ('ai_model_type',            'EMBEDDING',      'Embedding'),
    ('ai_model_type',            'RERANK',         'Rerank'),
    ('ai_provider_type',         'OPENAI_COMPATIBLE', 'OpenAI Compatible'),
    ('ai_provider_type',         'OLLAMA',         'Ollama'),
    ('ai_provider_type',         'TEI',            'TEI'),
    ('ai_app_mode',              'REACT',          'ReAct Agent'),
    ('ai_app_mode',              'GRAPH',          'Graph Flow'),
    ('ai_app_mode',              'MULTI_AGENT',    'Multi-Agent')
) AS v(dict_code, item_value, en_label)
WHERE d.dict_code = v.dict_code
  AND d.item_value = v.item_value
  AND NOT (COALESCE(d.i18n_labels, '{}'::jsonb) ? 'en-US');

-- 补齐剩余 1 个顶级目录与全部 60 个按钮权限的英文译文（幂等合并）
UPDATE system_admin.sys_permission p
SET i18n_labels = COALESCE(p.i18n_labels, '{}'::jsonb) || jsonb_build_object('en-US', v.en_name)
FROM (VALUES
    ('menu:integration',           'Integration Center'),
    ('agent:manage',               'Manage & Publish Apps'),
    ('ai:quota:manage',            'Manage Quota Policies'),
    ('ai:quota:read',              'View Quotas & Usage'),
    ('ai:trace:export',            'Export Eval Cases'),
    ('ai:trace:view',              'View Traces & Metrics'),
    ('audit:alert:handle',         'Handle Alerts'),
    ('audit:archive:run',          'Run Cold Archive'),
    ('audit:export',               'Compliance Export'),
    ('audit:integrity:verify',     'Verify Integrity'),
    ('audit:login:export',         'Export Login Logs'),
    ('integration:endpoint:debug', 'Debug Endpoints'),
    ('integration:endpoint:manage','Manage Endpoints'),
    ('integration:log:retry',      'Replay Logs'),
    ('integration:system:manage',  'Manage External Systems'),
    ('job:info:create',            'Create Job'),
    ('job:info:delete',            'Delete Job'),
    ('job:info:toggle',            'Start / Pause Job'),
    ('job:info:trigger',           'Trigger Job'),
    ('job:info:update',            'Edit Job'),
    ('job:log:clean',              'Clean Job Logs'),
    ('job:log:kill',               'Kill Running Job'),
    ('kb:create',                  'Create Knowledge Base'),
    ('kb:delete',                  'Delete Knowledge Base'),
    ('kb:eval:manage',             'Manage Eval & Labels'),
    ('kb:eval:run',                'Run Eval Experiment'),
    ('kb:eval:view',               'View RAG Evaluation'),
    ('kb:manage',                  'Manage KB Documents'),
    ('model:manage',               'Manage Models & Providers'),
    ('prompt:manage',              'Manage Prompt Templates'),
    ('sys:dict:create',            'Create Dictionary'),
    ('sys:dict:delete',            'Delete Dictionary'),
    ('sys:dict:edit',              'Edit Dictionary'),
    ('sys:dict:refresh',           'Refresh Dict Cache'),
    ('sys:file:delete',            'Delete File'),
    ('sys:file:download',          'Download File'),
    ('sys:file:upload',            'Upload File'),
    ('sys:menu:create',            'Create Menu'),
    ('sys:menu:delete',            'Delete Menu'),
    ('sys:menu:edit',              'Edit Menu'),
    ('sys:menu:manage',            'Manage Menus'),
    ('sys:notify:send',            'Send Notification'),
    ('sys:org:create',             'Create Organization'),
    ('sys:org:delete',             'Delete Organization'),
    ('sys:org:edit',               'Edit Organization'),
    ('sys:role:create',            'Create Role'),
    ('sys:role:delete',            'Delete Role'),
    ('sys:role:edit',              'Edit Role Access'),
    ('sys:role:manage',            'Manage Role Permissions'),
    ('sys:skill:grant',            'Grant Role Skills'),
    ('sys:user:create',            'Create User'),
    ('sys:user:delete',            'Delete User'),
    ('sys:user:edit',              'Edit User'),
    ('sys:user:manage',            'Manage Users'),
    ('wf:def:create',              'Create Process'),
    ('wf:def:delete',              'Delete Process'),
    ('wf:def:edit',                'Edit Process'),
    ('wf:def:publish',             'Publish Process'),
    ('wf:instance:start',          'Start Process'),
    ('wf:action:execute',          'Execute Controlled Action'),
    ('wf:instance:terminate',      'Terminate Instance'),
    ('wf:task:handle',             'Handle Approval Task')
) AS v(perm_code, en_name)
WHERE p.perm_code = v.perm_code
  AND NOT (COALESCE(p.i18n_labels, '{}'::jsonb) ? 'en-US');

-- 补齐全部剩余 206 条内置数据字典项的英文译文（幂等合并）
UPDATE system_admin.sys_dict_item d
SET i18n_labels = COALESCE(d.i18n_labels, '{}'::jsonb) || jsonb_build_object('en-US', v.en_label)
FROM (VALUES
    ('ai_currency',               'CNY',               'CNY (¥)'),
    ('ai_currency',               'USD',               'USD ($)'),
    ('ai_memory_type',            'PROFILE',           'Profile'),
    ('ai_memory_type',            'FACT',              'Fact'),
    ('ai_memory_type',            'EPISODIC',          'Episodic'),
    ('ai_prompt_category',        'GENERAL',           'General'),
    ('ai_prompt_category',        'RAG',               'Knowledge QA'),
    ('ai_prompt_category',        'CODING',            'Coding'),
    ('ai_prompt_category',        'ANALYSIS',          'Data Analysis'),
    ('ai_provider_health_status', 'UP',                'Healthy'),
    ('ai_provider_health_status', 'DOWN',              'Unhealthy'),
    ('ai_provider_health_status', 'UNKNOWN',           'Unknown'),
    ('ai_quota_exceed_action',    'BLOCK',             'Block'),
    ('ai_quota_exceed_action',    'WARN',              'Warn Only'),
    ('ai_quota_scope_type',       'TENANT_DEFAULT',    'Tenant Default'),
    ('ai_quota_scope_type',       'ORG',               'Organization'),
    ('ai_quota_scope_type',       'ROLE',              'Role'),
    ('ai_quota_scope_type',       'USER',              'User'),
    ('ai_quota_scope_type',       'WORKFLOW_ORG',      'Workflow Org Pool'),
    ('ai_usage_scene',            'CHAT',              'Chat'),
    ('ai_usage_scene',            'WORKFLOW',          'Workflow'),
    ('ai_usage_scene',            'SYSTEM',            'System Task'),
    ('ai_visibility_scope',       'TENANT',            'Tenant-wide'),
    ('ai_visibility_scope',       'ORG',               'Org & Sub-orgs'),
    ('ai_visibility_scope',       'PRIVATE',           'Private'),
    ('audit_agent_event_type',    'USER_INPUT',        'User Input'),
    ('audit_agent_event_type',    'LLM_CALL',          'LLM Call'),
    ('audit_agent_event_type',    'TOOL_CALL',         'Tool Call'),
    ('audit_agent_event_type',    'MCP_CALL',          'MCP Call'),
    ('audit_agent_event_type',    'HITL_APPROVAL',     'HITL Approval'),
    ('audit_agent_event_type',    'HANDOFF',           'Agent Handoff'),
    ('audit_agent_event_type',    'GUARDRAIL',         'Guardrail'),
    ('audit_alert_handle_status', 'ACKNOWLEDGED',      'Acknowledged'),
    ('audit_alert_handle_status', 'RESOLVED',          'Resolved'),
    ('audit_alert_handle_status', 'IGNORED',           'Ignored'),
    ('audit_alert_status',        'OPEN',              'Open'),
    ('audit_alert_status',        'ACKNOWLEDGED',      'Acknowledged'),
    ('audit_alert_status',        'RESOLVED',          'Resolved'),
    ('audit_alert_status',        'IGNORED',           'Ignored'),
    ('audit_archive_status',      'SUCCESS',           'Success'),
    ('audit_archive_status',      'FAILED',            'Failed'),
    ('audit_archive_status',      'SKIPPED',           'Skipped'),
    ('audit_biz_module',          'system',            'System'),
    ('audit_biz_module',          'file-storage',      'File Storage'),
    ('audit_biz_module',          'platform',          'Platform Admin'),
    ('audit_biz_module',          'retrieval',         'Knowledge Base'),
    ('audit_biz_module',          'agent',             'Agent'),
    ('audit_change_action',       'CREATE',            'Create'),
    ('audit_change_action',       'UPDATE',            'Update'),
    ('audit_change_action',       'DELETE',            'Delete'),
    ('audit_login_event_type',    'LOGIN',             'Login'),
    ('audit_login_event_type',    'LOGOUT',            'Logout'),
    ('audit_login_event_type',    'SWITCH_ORG',        'Switch Org'),
    ('audit_login_method',        'PASSWORD',          'Password'),
    ('audit_login_method',        'OAUTH2',            'OAuth2'),
    ('audit_login_status',        'SUCCESS',           'Success'),
    ('audit_login_status',        'FAILED',            'Failed'),
    ('audit_operator_type',       'USER',              'User'),
    ('audit_operator_type',       'AGENT',             'Agent'),
    ('audit_operator_type',       'SYSTEM',            'System'),
    ('audit_risk_level',          'LOW',               'Low'),
    ('audit_risk_level',          'MEDIUM',            'Medium'),
    ('audit_risk_level',          'HIGH',              'High'),
    ('audit_risk_level',          'CRITICAL',          'Critical'),
    ('audit_trace_status',        'SUCCESS',           'Success'),
    ('audit_trace_status',        'FAILED',            'Failed'),
    ('audit_trace_status',        'BLOCKED',           'Blocked'),
    ('file_access_level',         'PRIVATE',           'Private'),
    ('file_access_level',         'PUBLIC',            'Public'),
    ('file_biz_type',             'GENERAL',           'General'),
    ('file_biz_type',             'AVATAR',            'Avatar'),
    ('file_biz_type',             'KB_DOC',            'KB Document'),
    ('file_biz_type',             'CHAT_ATTACHMENT',   'Chat Attachment'),
    ('file_biz_type',             'AUDIT_ARCHIVE',     'Audit Archive'),
    ('integration_auth_type',     'NONE',              'No Auth'),
    ('integration_auth_type',     'API_KEY',           'API Key (Header / Query)'),
    ('integration_auth_type',     'BEARER',            'Bearer Token'),
    ('integration_auth_type',     'BASIC',             'Basic Auth'),
    ('integration_auth_type',     'OAUTH2_CLIENT',     'OAuth2 Client Credentials'),
    ('integration_http_method',   'POST',              'POST'),
    ('integration_http_method',   'GET',               'GET'),
    ('integration_http_method',   'PUT',               'PUT'),
    ('integration_http_method',   'DELETE',            'DELETE'),
    ('integration_http_method',   'PATCH',             'PATCH'),
    ('integration_protocol',      'REST',              'REST (HTTP / JSON)'),
    ('integration_protocol',      'SOAP_1_1',          'SOAP 1.1'),
    ('integration_protocol',      'SOAP_1_2',          'SOAP 1.2'),
    ('integration_status',        'ENABLED',           'Enabled'),
    ('integration_status',        'DISABLED',          'Disabled'),
    ('integration_trigger_source','DEBUG',             'Debug'),
    ('integration_trigger_source','WORKFLOW',          'Workflow'),
    ('integration_trigger_source','JOB',               'Scheduled Job'),
    ('integration_trigger_source','AGENT',             'Agent'),
    ('integration_trigger_source','RETRY',             'Manual Replay'),
    ('integration_trigger_source','INTERNAL',          'Internal'),
    ('job_block_strategy',        'DISCARD_LATER',     'Discard Later'),
    ('job_block_strategy',        'SERIAL',            'Serial Execution'),
    ('job_block_strategy',        'COVER_EARLY',       'Cover Early'),
    ('job_exec_status',           'WAITING',           'Waiting'),
    ('job_exec_status',           'RUNNING',           'Running'),
    ('job_exec_status',           'SUCCESS',           'Success'),
    ('job_exec_status',           'FAILED',            'Failed'),
    ('job_exec_status',           'TIMEOUT',           'Timeout'),
    ('job_exec_status',           'KILLED',            'Killed'),
    ('job_executor_type',         'BEAN',              'Service Bean'),
    ('job_executor_type',         'HTTP',              'HTTP Webhook'),
    ('job_group',                 'platform',          'Platform'),
    ('job_group',                 'ai',                'AI'),
    ('job_group',                 'biz',               'Business'),
    ('job_misfire_strategy',      'IGNORE',            'Ignore'),
    ('job_misfire_strategy',      'FIRE_ONCE_NOW',     'Fire Once Now'),
    ('job_route_strategy',        'ROUND_ROBIN',       'Round Robin'),
    ('job_route_strategy',        'RANDOM',            'Random'),
    ('job_route_strategy',        'FIRST',             'First'),
    ('job_route_strategy',        'FAILOVER',          'Failover'),
    ('job_route_strategy',        'SHARDING_BROADCAST','Sharding Broadcast'),
    ('job_schedule_type',         'CRON',              'CRON Expression'),
    ('job_schedule_type',         'FIX_RATE',          'Fixed Rate (sec)'),
    ('job_schedule_type',         'ONCE',              'One-time'),
    ('job_status',                '1',                 'Running'),
    ('job_status',                '0',                 'Paused'),
    ('job_trigger_status',        'PENDING',           'Pending'),
    ('job_trigger_status',        'SUCCESS',           'Success'),
    ('job_trigger_status',        'FAILED',            'Failed'),
    ('job_trigger_type',          'CRON',              'Scheduled'),
    ('job_trigger_type',          'MANUAL',            'Manual'),
    ('job_trigger_type',          'RETRY',             'Retry'),
    ('job_trigger_type',          'API',               'API'),
    ('kb_chunk_strategy',         'RECURSIVE',         'Recursive Semantic (Recommended)'),
    ('kb_chunk_strategy',         'PARENT_CHILD',      'Parent-Child'),
    ('kb_chunk_strategy',         'MARKDOWN',          'Markdown Headings'),
    ('kb_chunk_strategy',         'PARAGRAPH',         'Paragraph / Custom'),
    ('kb_chunk_strategy',         'FIXED',             'Fixed Window'),
    ('kb_parse_mode',             'STANDARD',          'Standard Local'),
    ('kb_parse_mode',             'AUTO',              'Smart Multimodal (Recommended)'),
    ('kb_parse_mode',             'HIGH_PRECISION',    'Full-Page Vision Precision'),
    ('kb_doc_file_type',          'pdf',               'PDF'),
    ('kb_doc_file_type',          'docx',              'Word (docx)'),
    ('kb_doc_file_type',          'xlsx',              'Excel (xlsx)'),
    ('kb_doc_file_type',          'pptx',              'PPT (pptx)'),
    ('kb_doc_file_type',          'md',                'Markdown'),
    ('kb_doc_file_type',          'txt',               'Plain Text (txt)'),
    ('kb_doc_file_type',          'csv',               'CSV'),
    ('kb_doc_file_type',          'json',              'JSON'),
    ('kb_doc_file_type',          'html',              'HTML'),
    ('kb_doc_parse_status',       'PENDING',           'Pending'),
    ('kb_doc_parse_status',       'PARSING',           'Parsing'),
    ('kb_doc_parse_status',       'READY',             'Ready'),
    ('kb_doc_parse_status',       'FAILED',            'Failed'),
    ('rag_eval_error_type',       'PASS',              'Pass'),
    ('rag_eval_error_type',       'RECALL_MISS',       'Recall Miss'),
    ('rag_eval_error_type',       'FUSION_DROP',       'Fusion Drop'),
    ('rag_eval_error_type',       'RANKING_ERROR',     'Ranking Error'),
    ('rag_eval_error_type',       'THRESHOLD_ERROR',   'Threshold Cutoff'),
    ('rag_eval_error_type',       'OOD_FALSE_POSITIVE','OOD False Positive'),
    ('rag_eval_error_type',       'SUSPECTED_LABEL_NOISE','Suspected Label Noise'),
    ('rag_eval_error_type',       'LABEL_ISSUE',       'Confirmed Label Issue'),
    ('sys_common_status',         'ACTIVE',            'Active'),
    ('sys_common_status',         'DISABLED',          'Disabled'),
    ('sys_data_scope',            'ALL',               'All Data'),
    ('sys_data_scope',            'ORG_AND_CHILD',     'Org & Sub-orgs'),
    ('sys_data_scope',            'CUSTOM',            'Custom Orgs'),
    ('sys_data_scope',            'ORG',               'Own Org Only'),
    ('sys_data_scope',            'SELF',              'Self Only'),
    ('sys_menu_link_type',        'INTERNAL',          'Internal Page'),
    ('sys_menu_link_type',        'IFRAME',            'Embedded (iframe)'),
    ('sys_menu_link_type',        'EXTERNAL',          'External Window'),
    ('sys_notice_category',       'SYSTEM',            'System Notice'),
    ('sys_notice_category',       'AUDIT_ALERT',       'Audit Alert'),
    ('sys_notice_category',       'APPROVAL',          'Approval'),
    ('sys_notice_category',       'AGENT_TASK',        'Agent Task'),
    ('sys_notice_category',       'SECURITY',          'Security Alert'),
    ('sys_notice_level',          'INFO',              'Info'),
    ('sys_notice_level',          'SUCCESS',           'Success'),
    ('sys_notice_level',          'WARNING',           'Warning'),
    ('sys_notice_level',          'URGENT',            'Urgent'),
    ('sys_notice_level',          'ERROR',             'Critical'),
    ('sys_perm_type',             'DIR',               'Directory'),
    ('sys_perm_type',             'MENU',              'Menu'),
    ('sys_perm_type',             'BUTTON',            'Button'),
    ('wf_approval_mode',          'ANY',               'Any Approver'),
    ('wf_approval_mode',          'ALL',               'All Approvers'),
    ('wf_approval_mode',          'SEQUENTIAL',        'Sequential'),
    ('wf_category',               'APPROVAL',          'Approval'),
    ('wf_category',               'AI_PIPELINE',       'AI Pipeline'),
    ('wf_category',               'HYBRID',            'Hybrid Flow'),
    ('wf_def_status',             'DRAFT',             'Draft'),
    ('wf_def_status',             'PUBLISHED',         'Published'),
    ('wf_def_status',             'DISABLED',          'Disabled'),
    ('wf_instance_status',        'WAITING_HUMAN',     'Pending Approval'),
    ('wf_instance_status',        'RUNNING',           'Running'),
    ('wf_instance_status',        'COMPLETED',         'Completed'),
    ('wf_instance_status',        'REJECTED',          'Rejected'),
    ('wf_instance_status',        'CANCELLED',         'Terminated'),
    ('wf_instance_status',        'FAILED',            'Failed'),
    ('wf_listener_event',         'NODE_ENTER',        'Before Node Enter'),
    ('wf_listener_event',         'NODE_COMPLETE',     'After Node Complete'),
    ('wf_listener_event',         'TASK_CREATED',      'On Task Created'),
    ('wf_listener_event',         'TASK_APPROVED',     'On Task Approved'),
    ('wf_listener_event',         'TASK_REJECTED',     'On Task Rejected'),
    ('wf_listener_exec_mode',     'SYNC',              'Synchronous'),
    ('wf_listener_exec_mode',     'ASYNC',             'Asynchronous'),
    ('wf_listener_failure_policy','BLOCK',             'Block & Rollback'),
    ('wf_listener_failure_policy','IGNORE',            'Log & Continue'),
    ('wf_listener_failure_policy','RETRY',             'Retryable'),
    ('wf_reject_strategy',        'PREVIOUS',          'Previous Step'),
    ('wf_reject_strategy',        'START',             'Back to Start'),
    ('wf_reject_strategy',        'SPECIFIC',          'Specific Node'),
    ('wf_reject_strategy',        'USER_SELECT',       'Approver Choice')
) AS v(dict_code, item_value, en_label)
WHERE d.dict_code = v.dict_code
  AND d.item_value = v.item_value
  AND NOT (COALESCE(d.i18n_labels, '{}'::jsonb) ? 'en-US');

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

COMMIT;