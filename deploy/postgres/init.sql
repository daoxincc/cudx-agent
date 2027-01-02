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

COMMENT ON TABLE platform_admin.model_provider IS '模型供应商配置表';
COMMENT ON COLUMN platform_admin.model_provider.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.model_provider.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.model_provider.name IS '供应商名称';
COMMENT ON COLUMN platform_admin.model_provider.provider_type IS '供应商协议类型（OPENAI_COMPATIBLE / OLLAMA / TEI）';
COMMENT ON COLUMN platform_admin.model_provider.base_url IS '供应商 API 基础地址';
COMMENT ON COLUMN platform_admin.model_provider.health_check_path IS '自定义健康检查相对路径（留空按协议默认探测）';
COMMENT ON COLUMN platform_admin.model_provider.api_key IS '供应商 API 密钥（密文或凭据）';
COMMENT ON COLUMN platform_admin.model_provider.extra_headers IS '额外自定义请求头（JSONB）';
COMMENT ON COLUMN platform_admin.model_provider.timeout_ms IS '调用超时时间（毫秒）';
COMMENT ON COLUMN platform_admin.model_provider.max_retries IS '失败最大重试次数';
COMMENT ON COLUMN platform_admin.model_provider.enabled IS '是否启用';
COMMENT ON COLUMN platform_admin.model_provider.health_status IS '最近一次健康检查状态（UNKNOWN / HEALTHY / UNHEALTHY）';
COMMENT ON COLUMN platform_admin.model_provider.last_checked_at IS '最近一次健康检查时间';
COMMENT ON COLUMN platform_admin.model_provider.created_at IS '创建时间';
COMMENT ON COLUMN platform_admin.model_provider.updated_at IS '更新时间';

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

COMMENT ON TABLE platform_admin.model_definition IS '模型定义与计费限流配置表';
COMMENT ON COLUMN platform_admin.model_definition.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.model_definition.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.model_definition.provider_id IS '所属模型供应商 ID';
COMMENT ON COLUMN platform_admin.model_definition.model_name IS '底层模型标识名称';
COMMENT ON COLUMN platform_admin.model_definition.display_name IS '前端展示名称';
COMMENT ON COLUMN platform_admin.model_definition.model_type IS '模型能力类型（CHAT / EMBEDDING / RERANK）';
COMMENT ON COLUMN platform_admin.model_definition.supports_tool_calling IS '是否支持工具调用（Function Calling）';
COMMENT ON COLUMN platform_admin.model_definition.supports_thinking IS '是否支持深度思考（Reasoning）';
COMMENT ON COLUMN platform_admin.model_definition.context_window IS '最大上下文窗口大小（Token 数）';
COMMENT ON COLUMN platform_admin.model_definition.max_output_tokens IS '单次最大输出 Token 上限';
COMMENT ON COLUMN platform_admin.model_definition.default_params IS '默认推理参数配置（JSONB，如 temperature、top_p）';
COMMENT ON COLUMN platform_admin.model_definition.input_price_per_1k IS '每千输入 Token 单价';
COMMENT ON COLUMN platform_admin.model_definition.output_price_per_1k IS '每千输出 Token 单价';
COMMENT ON COLUMN platform_admin.model_definition.cached_price_per_1k IS '每千缓存命中 Token 单价';
COMMENT ON COLUMN platform_admin.model_definition.currency IS '计费币种（如 CNY / USD）';
COMMENT ON COLUMN platform_admin.model_definition.rate_limit_rpm IS '每分钟请求数限流阈值（RPM，0 表示不限）';
COMMENT ON COLUMN platform_admin.model_definition.rate_limit_tpm IS '每分钟 Token 数限流阈值（TPM，0 表示不限）';
COMMENT ON COLUMN platform_admin.model_definition.is_default IS '是否为同类型默认模型';
COMMENT ON COLUMN platform_admin.model_definition.enabled IS '是否启用';
COMMENT ON COLUMN platform_admin.model_definition.config_revision IS '模型配置修订版本号（每次变更递增）';
COMMENT ON COLUMN platform_admin.model_definition.created_at IS '创建时间';
COMMENT ON COLUMN platform_admin.model_definition.updated_at IS '更新时间';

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

COMMENT ON TABLE platform_admin.model_config_snapshot IS '不可变模型与供应商配置快照表';
COMMENT ON COLUMN platform_admin.model_config_snapshot.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.model_config_snapshot.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.model_config_snapshot.model_definition_id IS '关联模型定义 ID';
COMMENT ON COLUMN platform_admin.model_config_snapshot.config_revision IS '对应模型配置修订版本号';
COMMENT ON COLUMN platform_admin.model_config_snapshot.provider_id IS '关联模型供应商 ID';
COMMENT ON COLUMN platform_admin.model_config_snapshot.provider_type IS '供应商协议类型';
COMMENT ON COLUMN platform_admin.model_config_snapshot.base_url IS '供应商 API 基础地址快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.api_key_enc IS '加密后的供应商 API 密钥快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.model_name IS '底层模型标识名称快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.model_type IS '模型能力类型快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.supports_tool_calling IS '是否支持工具调用快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.supports_thinking IS '是否支持深度思考快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.context_window IS '上下文窗口大小快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.max_output_tokens IS '最大输出 Token 上限快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.timeout_ms IS '调用超时时间快照（毫秒）';
COMMENT ON COLUMN platform_admin.model_config_snapshot.max_retries IS '失败最大重试次数快照';
COMMENT ON COLUMN platform_admin.model_config_snapshot.config_digest IS '配置内容 SHA-256 摘要';
COMMENT ON COLUMN platform_admin.model_config_snapshot.created_at IS '快照创建时间';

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

COMMENT ON TABLE platform_admin.release_candidate_bundle IS '不可变候选发布包表（试点唯一生效配置入口）';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.pilot_code IS '试点编码';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.bundle_version IS '发布包版本号（同试点单调递增）';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.agent_app_id IS '绑定 Agent 应用 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.agent_app_version_id IS '绑定 Agent 应用版本 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.workflow_definition_id IS '绑定工作流定义 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.workflow_version IS '绑定工作流版本号';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.model_definition_id IS '绑定模型定义 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.model_snapshot_id IS '绑定不可变模型配置快照 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.model_config_revision IS '绑定模型配置修订号';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.prompt_snapshot IS '提示词内容快照';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.action_contract_digest IS '受控动作契约摘要';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.bundle_fingerprint IS '发布包全量指纹（SHA-256）';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.status IS '发布包状态（CANDIDATE / EVAL_PASSED / EVAL_FAILED / ACTIVE / ROLLED_BACK）';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.last_eval_run_id IS '最近一次评测批次 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.eval_pass_rate IS '最近一次评测通过率（0~1）';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.activated_at IS '激活生效时间';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.activated_by IS '激活操作人用户 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.created_by IS '创建人用户 ID';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.created_at IS '创建时间';
COMMENT ON COLUMN platform_admin.release_candidate_bundle.updated_at IS '更新时间';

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

COMMENT ON TABLE platform_admin.eval_run IS '发布门禁评测运行记录表';
COMMENT ON COLUMN platform_admin.eval_run.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.eval_run.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.eval_run.bundle_id IS '关联候选发布包 ID';
COMMENT ON COLUMN platform_admin.eval_run.bundle_fingerprint IS '评测时绑定的发布包指纹';
COMMENT ON COLUMN platform_admin.eval_run.total_cases IS '评测用例总数';
COMMENT ON COLUMN platform_admin.eval_run.passed_cases IS '通过用例数';
COMMENT ON COLUMN platform_admin.eval_run.pass_rate IS '评测通过率（0~1）';
COMMENT ON COLUMN platform_admin.eval_run.threshold IS '门禁通过率阈值';
COMMENT ON COLUMN platform_admin.eval_run.passed IS '是否通过发布门禁';
COMMENT ON COLUMN platform_admin.eval_run.detail_json IS '逐用例评测明细（JSONB）';
COMMENT ON COLUMN platform_admin.eval_run.created_by IS '触发人用户 ID';
COMMENT ON COLUMN platform_admin.eval_run.created_at IS '创建时间';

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

COMMENT ON TABLE platform_admin.agent_trace_receipt IS '链路 Trace 与外部动作回执事后补记关联表';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.trace_id IS '全链路追踪 ID';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.run_id IS 'Agent 运行批次 ID';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.bundle_id IS '关联生效发布包 ID';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.agent_version_id IS '关联 Agent 应用版本 ID';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.model_snapshot_id IS '关联模型配置快照 ID';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.action_id IS '关联受控外部写动作 ID';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.external_receipt_id IS '外部系统返回的业务回执编号';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.created_at IS '创建时间';
COMMENT ON COLUMN platform_admin.agent_trace_receipt.updated_at IS '更新时间';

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

COMMENT ON TABLE platform_admin.prompt_template IS 'Prompt 提示词模板主表';
COMMENT ON COLUMN platform_admin.prompt_template.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.prompt_template.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.prompt_template.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN platform_admin.prompt_template.code IS '模板唯一编码（租户内唯一）';
COMMENT ON COLUMN platform_admin.prompt_template.name IS '模板名称';
COMMENT ON COLUMN platform_admin.prompt_template.category IS '模板分类';
COMMENT ON COLUMN platform_admin.prompt_template.description IS '模板用途描述';
COMMENT ON COLUMN platform_admin.prompt_template.published_version_id IS '当前已发布的版本 ID';
COMMENT ON COLUMN platform_admin.prompt_template.status IS '模板状态（ACTIVE / ARCHIVED）';
COMMENT ON COLUMN platform_admin.prompt_template.created_by IS '创建人用户 ID';
COMMENT ON COLUMN platform_admin.prompt_template.created_at IS '创建时间';
COMMENT ON COLUMN platform_admin.prompt_template.updated_at IS '更新时间';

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

COMMENT ON TABLE platform_admin.prompt_version IS 'Prompt 不可变版本快照表';
COMMENT ON COLUMN platform_admin.prompt_version.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.prompt_version.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.prompt_version.template_id IS '所属 Prompt 模板 ID';
COMMENT ON COLUMN platform_admin.prompt_version.version_no IS '递增版本号';
COMMENT ON COLUMN platform_admin.prompt_version.system_prompt IS '系统提示词（System Prompt）正文';
COMMENT ON COLUMN platform_admin.prompt_version.user_prompt_template IS '用户提示词模板正文';
COMMENT ON COLUMN platform_admin.prompt_version.variables_schema IS '模板变量定义（JSONB 数组）';
COMMENT ON COLUMN platform_admin.prompt_version.model_params IS '推荐模型推理参数（JSONB）';
COMMENT ON COLUMN platform_admin.prompt_version.change_log IS '版本变更说明';
COMMENT ON COLUMN platform_admin.prompt_version.published_at IS '版本发布时间';
COMMENT ON COLUMN platform_admin.prompt_version.created_by IS '创建人用户 ID';
COMMENT ON COLUMN platform_admin.prompt_version.created_at IS '创建时间';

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

COMMENT ON TABLE platform_admin.agent_app IS '企业级 Agent 应用主表';
COMMENT ON COLUMN platform_admin.agent_app.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.agent_app.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.agent_app.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN platform_admin.agent_app.app_code IS '应用唯一编码（租户内唯一）';
COMMENT ON COLUMN platform_admin.agent_app.name IS '应用名称';
COMMENT ON COLUMN platform_admin.agent_app.icon IS '应用图标标识';
COMMENT ON COLUMN platform_admin.agent_app.description IS '应用功能描述';
COMMENT ON COLUMN platform_admin.agent_app.mode IS '编排运行模式（REACT / GRAPH / MULTI_AGENT）';
COMMENT ON COLUMN platform_admin.agent_app.visibility IS '可见性范围（PRIVATE / ORG / TENANT）';
COMMENT ON COLUMN platform_admin.agent_app.published_version_id IS '当前线上已发布版本 ID';
COMMENT ON COLUMN platform_admin.agent_app.status IS '应用状态（ACTIVE / DISABLED）';
COMMENT ON COLUMN platform_admin.agent_app.created_by IS '创建人用户 ID';
COMMENT ON COLUMN platform_admin.agent_app.created_at IS '创建时间';
COMMENT ON COLUMN platform_admin.agent_app.updated_at IS '更新时间';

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

COMMENT ON TABLE platform_admin.agent_app_version IS 'Agent 应用版本快照表（草稿可编辑，已发布版本不可变）';
COMMENT ON COLUMN platform_admin.agent_app_version.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.agent_app_version.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.agent_app_version.app_id IS '所属 Agent 应用 ID';
COMMENT ON COLUMN platform_admin.agent_app_version.version_no IS '版本号（草稿为 0，正式发布从 1 递增）';
COMMENT ON COLUMN platform_admin.agent_app_version.is_draft IS '是否为草稿版本';
COMMENT ON COLUMN platform_admin.agent_app_version.model_definition_id IS '绑定模型定义 ID';
COMMENT ON COLUMN platform_admin.agent_app_version.prompt_version_id IS '绑定 Prompt 版本 ID';
COMMENT ON COLUMN platform_admin.agent_app_version.system_prompt_override IS '自定义覆写系统提示词';
COMMENT ON COLUMN platform_admin.agent_app_version.tool_ids IS '绑定工具标识列表（历史冗余 JSONB，以资产关联表为准）';
COMMENT ON COLUMN platform_admin.agent_app_version.mcp_server_ids IS '绑定 MCP 服务标识列表（历史冗余 JSONB，以资产关联表为准）';
COMMENT ON COLUMN platform_admin.agent_app_version.skill_names IS '绑定技能名称列表（历史冗余 JSONB，以资产关联表为准）';
COMMENT ON COLUMN platform_admin.agent_app_version.kb_ids IS '绑定知识库 ID 列表（历史冗余 JSONB，以资产关联表为准）';
COMMENT ON COLUMN platform_admin.agent_app_version.memory_config IS '对话记忆与摘要策略配置（JSONB）';
COMMENT ON COLUMN platform_admin.agent_app_version.guardrail_config IS '安全护栏与联网搜索等策略配置（JSONB）';
COMMENT ON COLUMN platform_admin.agent_app_version.graph_dsl IS '图编排或多智能体编排 DSL 定义（JSONB）';
COMMENT ON COLUMN platform_admin.agent_app_version.opening_statement IS '对话开场白文案';
COMMENT ON COLUMN platform_admin.agent_app_version.suggested_questions IS '推荐引导问题列表（JSONB 数组）';
COMMENT ON COLUMN platform_admin.agent_app_version.published_at IS '版本发布时间';
COMMENT ON COLUMN platform_admin.agent_app_version.created_by IS '创建人用户 ID';
COMMENT ON COLUMN platform_admin.agent_app_version.created_at IS '创建时间';
COMMENT ON COLUMN platform_admin.agent_app_version.updated_at IS '更新时间';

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

COMMENT ON TABLE platform_admin.agent_app_version_renumber_log IS 'Agent 应用历史重复正式版本重编号审计映射表';
COMMENT ON COLUMN platform_admin.agent_app_version_renumber_log.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.agent_app_version_renumber_log.app_id IS '所属 Agent 应用 ID';
COMMENT ON COLUMN platform_admin.agent_app_version_renumber_log.version_id IS '被重编号的 Agent 应用版本 ID';
COMMENT ON COLUMN platform_admin.agent_app_version_renumber_log.old_version_no IS '重编号前的旧版本号';
COMMENT ON COLUMN platform_admin.agent_app_version_renumber_log.new_version_no IS '重编号后的新版本号';
COMMENT ON COLUMN platform_admin.agent_app_version_renumber_log.migrated_at IS '重编号迁移时间';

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

COMMENT ON TABLE platform_admin.agent_app_version_asset IS 'Agent 应用版本多对多资产绑定表（3NF）';
COMMENT ON COLUMN platform_admin.agent_app_version_asset.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.agent_app_version_asset.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.agent_app_version_asset.app_id IS '所属 Agent 应用 ID';
COMMENT ON COLUMN platform_admin.agent_app_version_asset.version_id IS '所属 Agent 应用版本 ID';
COMMENT ON COLUMN platform_admin.agent_app_version_asset.asset_type IS '绑定资产类型（KB / TOOL / MCP / SKILL）';
COMMENT ON COLUMN platform_admin.agent_app_version_asset.asset_id IS '绑定资产唯一标识';
COMMENT ON COLUMN platform_admin.agent_app_version_asset.sort_order IS '排序序号（升序）';
COMMENT ON COLUMN platform_admin.agent_app_version_asset.created_at IS '创建时间';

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

COMMENT ON TABLE platform_admin.role_asset_grant IS '角色与 AI 资产白名单授权关联表';
COMMENT ON COLUMN platform_admin.role_asset_grant.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.role_asset_grant.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.role_asset_grant.role_code IS '角色编码';
COMMENT ON COLUMN platform_admin.role_asset_grant.asset_type IS '资产类型（AGENT / TOOL / MCP / KB / SKILL）';
COMMENT ON COLUMN platform_admin.role_asset_grant.asset_id IS '被授权资产唯一标识';
COMMENT ON COLUMN platform_admin.role_asset_grant.created_by IS '授权操作人用户 ID';
COMMENT ON COLUMN platform_admin.role_asset_grant.created_at IS '授权创建时间';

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

COMMENT ON TABLE platform_admin.ai_token_quota_policy IS 'AI Token 多级配额与超限控制规则表';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.scope_type IS '配额生效范围类型（TENANT / ORG / ROLE / USER / WORKFLOW_ORG）';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.target_id IS '配额目标对象 ID';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.target_name IS '配额目标对象名称快照';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.daily_token_limit IS '每日 Token 上限（-1 表示不限制）';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.monthly_token_limit IS '每月 Token 上限（-1 表示不限制）';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.monthly_cost_limit IS '每月估算费用上限（-1 表示不限制）';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.exceed_action IS '超限处置策略（BLOCK / WARN）';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.warn_threshold_pct IS '预警百分比阈值（如 80 表示 80%）';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.status IS '规则状态（ACTIVE / DISABLED）';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.remark IS '备注说明';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.created_by IS '创建人用户 ID';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.created_at IS '创建时间';
COMMENT ON COLUMN platform_admin.ai_token_quota_policy.updated_at IS '更新时间';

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

COMMENT ON TABLE platform_admin.ai_token_usage_ledger IS 'AI Token 日/月周期用量汇总账本表';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.usage_scene IS '使用场景（CHAT / WORKFLOW / EVAL 等）';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.owner_type IS '归属主体类型（USER / ORG / TENANT）';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.owner_id IS '归属主体 ID';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.owner_name IS '归属主体名称快照';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.period_type IS '统计周期类型（DAY / MONTH）';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.period_key IS '统计周期标识（如 YYYY-MM-DD 或 YYYY-MM）';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.prompt_tokens IS '累计输入 Token 数';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.completion_tokens IS '累计输出 Token 数';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.cached_tokens IS '累计缓存命中 Token 数';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.total_tokens IS '累计总 Token 数';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.estimated_cost IS '累计估算费用';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.request_count IS '累计调用次数';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.warned IS '当前周期是否已触发过超阈值预警';
COMMENT ON COLUMN platform_admin.ai_token_usage_ledger.updated_at IS '最后更新时间';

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

COMMENT ON TABLE platform_admin.ai_token_usage_log IS 'AI Token 逐笔消耗明细流水表';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.tenant_id IS '租户 ID';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.usage_scene IS '使用场景（CHAT / WORKFLOW / EVAL 等）';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.cost_org_id IS '成本归属组织机构 ID';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.cost_org_name IS '成本归属组织机构名称快照';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.user_id IS '触发用户 ID';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.username IS '触发用户名快照';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.biz_type IS '关联业务类型（如 AGENT_APP / WORKFLOW）';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.biz_id IS '关联业务对象 ID';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.biz_name IS '关联业务对象名称快照';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.run_id IS '关联运行批次 ID（防重幂等键）';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.trace_id IS '全链路追踪 ID';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.model_definition_id IS '关联模型定义 ID';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.model_name IS '调用模型名称快照';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.provider_type IS '供应商协议类型快照';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.prompt_tokens IS '本次输入 Token 数';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.completion_tokens IS '本次输出 Token 数';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.cached_tokens IS '本次缓存命中 Token 数';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.total_tokens IS '本次总 Token 数';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.estimated_cost IS '本次估算费用';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.latency_ms IS '模型调用耗时（毫秒）';
COMMENT ON COLUMN platform_admin.ai_token_usage_log.created_at IS '记录创建时间';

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

COMMENT ON TABLE system_admin.sys_user IS '系统用户基础信息表';
COMMENT ON COLUMN system_admin.sys_user.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_user.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_user.username IS '登录用户名（全局唯一）';
COMMENT ON COLUMN system_admin.sys_user.password_hash IS '密码摘要（PBKDF2WithHmacSHA256）';
COMMENT ON COLUMN system_admin.sys_user.nickname IS '用户显示昵称';
COMMENT ON COLUMN system_admin.sys_user.email IS '电子邮箱';
COMMENT ON COLUMN system_admin.sys_user.status IS '账号状态（ACTIVE / DISABLED）';
COMMENT ON COLUMN system_admin.sys_user.last_active_org_id IS '上次激活的组织机构 ID（重登优先恢复）';
COMMENT ON COLUMN system_admin.sys_user.created_at IS '创建时间';
COMMENT ON COLUMN system_admin.sys_user.updated_at IS '更新时间';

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

COMMENT ON TABLE system_admin.sys_role IS '系统角色与数据权限范围定义表';
COMMENT ON COLUMN system_admin.sys_role.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_role.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_role.role_code IS '角色唯一编码';
COMMENT ON COLUMN system_admin.sys_role.role_name IS '角色名称';
COMMENT ON COLUMN system_admin.sys_role.description IS '角色描述';
COMMENT ON COLUMN system_admin.sys_role.is_admin IS '是否为系统管理员角色';
COMMENT ON COLUMN system_admin.sys_role.data_scope IS '数据权限范围（ALL / CUSTOM / ORG_AND_CHILD / ORG / SELF）';
COMMENT ON COLUMN system_admin.sys_role.created_at IS '创建时间';
COMMENT ON COLUMN system_admin.sys_role.updated_at IS '更新时间';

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

COMMENT ON TABLE system_admin.sys_permission IS '系统目录、菜单与按钮权限资源表';
COMMENT ON COLUMN system_admin.sys_permission.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_permission.perm_code IS '权限唯一标识编码';
COMMENT ON COLUMN system_admin.sys_permission.perm_name IS '权限或菜单默认显示名称';
COMMENT ON COLUMN system_admin.sys_permission.perm_type IS '权限节点类型（DIR / MENU / BUTTON）';
COMMENT ON COLUMN system_admin.sys_permission.parent_code IS '父级权限编码（根节点为空串）';
COMMENT ON COLUMN system_admin.sys_permission.route_path IS '前端路由路径';
COMMENT ON COLUMN system_admin.sys_permission.component IS '前端视图组件标识';
COMMENT ON COLUMN system_admin.sys_permission.link_type IS '链接打开方式（INTERNAL / IFRAME / EXTERNAL）';
COMMENT ON COLUMN system_admin.sys_permission.link_url IS '外链或内嵌 IFRAME 目标地址';
COMMENT ON COLUMN system_admin.sys_permission.i18n_labels IS '多语言显示名称映射（JSONB，如 {"en-US":"..."}）';
COMMENT ON COLUMN system_admin.sys_permission.icon IS '菜单图标名称';
COMMENT ON COLUMN system_admin.sys_permission.visible IS '是否在侧边栏菜单可见';
COMMENT ON COLUMN system_admin.sys_permission.status IS '权限状态（ACTIVE / DISABLED）';
COMMENT ON COLUMN system_admin.sys_permission.sort_order IS '排序序号（升序）';
COMMENT ON COLUMN system_admin.sys_permission.created_at IS '创建时间';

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

COMMENT ON TABLE system_admin.sys_user_assignment IS '用户-组织-角色任职关联表（支持多组织兼职）';
COMMENT ON COLUMN system_admin.sys_user_assignment.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_user_assignment.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_user_assignment.user_id IS '用户 ID';
COMMENT ON COLUMN system_admin.sys_user_assignment.org_id IS '任职组织机构 ID';
COMMENT ON COLUMN system_admin.sys_user_assignment.role_code IS '任职角色编码';
COMMENT ON COLUMN system_admin.sys_user_assignment.position_title IS '岗位或职务头衔';
COMMENT ON COLUMN system_admin.sys_user_assignment.is_primary IS '是否为主任职组织';
COMMENT ON COLUMN system_admin.sys_user_assignment.status IS '任职状态（ACTIVE / DISABLED）';
COMMENT ON COLUMN system_admin.sys_user_assignment.created_at IS '创建时间';
COMMENT ON COLUMN system_admin.sys_user_assignment.updated_at IS '更新时间';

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

COMMENT ON TABLE system_admin.sys_role_org_scope IS '角色自定义数据权限组织范围关联表';
COMMENT ON COLUMN system_admin.sys_role_org_scope.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_role_org_scope.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_role_org_scope.role_code IS '角色编码';
COMMENT ON COLUMN system_admin.sys_role_org_scope.org_id IS '授权可见的组织机构 ID';
COMMENT ON COLUMN system_admin.sys_role_org_scope.created_at IS '创建时间';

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

COMMENT ON TABLE system_admin.sys_role_permission IS '角色与菜单按钮权限关联表';
COMMENT ON COLUMN system_admin.sys_role_permission.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_role_permission.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_role_permission.role_code IS '角色编码';
COMMENT ON COLUMN system_admin.sys_role_permission.perm_code IS '授权权限标识编码';
COMMENT ON COLUMN system_admin.sys_role_permission.created_at IS '创建时间';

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

COMMENT ON TABLE system_admin.sys_role_skill_grant IS '角色与 AI 技能授权关联表';
COMMENT ON COLUMN system_admin.sys_role_skill_grant.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_role_skill_grant.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_role_skill_grant.role_code IS '角色编码';
COMMENT ON COLUMN system_admin.sys_role_skill_grant.skill_name IS '被授权技能名称';
COMMENT ON COLUMN system_admin.sys_role_skill_grant.created_by IS '授权操作人用户 ID';
COMMENT ON COLUMN system_admin.sys_role_skill_grant.created_at IS '授权创建时间';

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

COMMENT ON TABLE system_admin.sys_org IS '组织机构树表';
COMMENT ON COLUMN system_admin.sys_org.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_org.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_org.org_code IS '组织机构唯一编码';
COMMENT ON COLUMN system_admin.sys_org.org_name IS '组织机构名称';
COMMENT ON COLUMN system_admin.sys_org.parent_id IS '上级组织机构 ID（根节点为空）';
COMMENT ON COLUMN system_admin.sys_org.parent_ids IS '祖先路径 ID 列表（逗号分隔，根节点为空串）';
COMMENT ON COLUMN system_admin.sys_org.leader_id IS '组织负责人用户 ID';
COMMENT ON COLUMN system_admin.sys_org.phone IS '联系电话';
COMMENT ON COLUMN system_admin.sys_org.email IS '联系邮箱';
COMMENT ON COLUMN system_admin.sys_org.sort_order IS '排序序号（升序）';
COMMENT ON COLUMN system_admin.sys_org.status IS '组织状态（ACTIVE / DISABLED）';
COMMENT ON COLUMN system_admin.sys_org.remark IS '备注说明';
COMMENT ON COLUMN system_admin.sys_org.created_at IS '创建时间';
COMMENT ON COLUMN system_admin.sys_org.updated_at IS '更新时间';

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

COMMENT ON TABLE agent_runtime.chat_session IS '对话会话主表';
COMMENT ON COLUMN agent_runtime.chat_session.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN agent_runtime.chat_session.tenant_id IS '租户 ID';
COMMENT ON COLUMN agent_runtime.chat_session.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN agent_runtime.chat_session.user_id IS '所属用户 ID';
COMMENT ON COLUMN agent_runtime.chat_session.title IS '会话标题';
COMMENT ON COLUMN agent_runtime.chat_session.agent_app_id IS '关联 Agent 应用 ID';
COMMENT ON COLUMN agent_runtime.chat_session.agent_version_id IS '关联 Agent 应用版本 ID';
COMMENT ON COLUMN agent_runtime.chat_session.model_definition_id IS '当前选用模型定义 ID';
COMMENT ON COLUMN agent_runtime.chat_session.web_search_enabled IS '是否开启联网搜索';
COMMENT ON COLUMN agent_runtime.chat_session.rolling_summary IS '会话历史滚动摘要内容';
COMMENT ON COLUMN agent_runtime.chat_session.summary_until_msg_id IS '滚动摘要覆盖的最后一条消息 ID';
COMMENT ON COLUMN agent_runtime.chat_session.is_pinned IS '是否置顶会话';
COMMENT ON COLUMN agent_runtime.chat_session.pinned_at IS '置顶操作时间';
COMMENT ON COLUMN agent_runtime.chat_session.created_at IS '创建时间';
COMMENT ON COLUMN agent_runtime.chat_session.updated_at IS '更新时间';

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

COMMENT ON TABLE agent_runtime.chat_message IS '对话消息明细表';
COMMENT ON COLUMN agent_runtime.chat_message.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN agent_runtime.chat_message.session_id IS '所属会话 ID';
COMMENT ON COLUMN agent_runtime.chat_message.role IS '消息角色（USER / ASSISTANT / TOOL / SYSTEM）';
COMMENT ON COLUMN agent_runtime.chat_message.content IS '消息正文内容';
COMMENT ON COLUMN agent_runtime.chat_message.thinking_content IS '模型深度思考过程内容';
COMMENT ON COLUMN agent_runtime.chat_message.thought_steps IS '工具调用与推理轨迹步骤（JSONB 数组）';
COMMENT ON COLUMN agent_runtime.chat_message.citations IS '知识库与联网引用来源列表（JSONB 数组）';
COMMENT ON COLUMN agent_runtime.chat_message.attachments IS '消息附件元数据列表（JSONB 数组）';
COMMENT ON COLUMN agent_runtime.chat_message.prompt_tokens IS '输入 Token 消耗数';
COMMENT ON COLUMN agent_runtime.chat_message.completion_tokens IS '输出 Token 消耗数';
COMMENT ON COLUMN agent_runtime.chat_message.cached_tokens IS '缓存命中 Token 数';
COMMENT ON COLUMN agent_runtime.chat_message.status IS '消息生成状态（STREAMING / DONE / CANCELLED / ERROR）';
COMMENT ON COLUMN agent_runtime.chat_message.created_at IS '消息创建时间';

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

COMMENT ON TABLE agent_runtime.agent_run IS 'Agent 对话运行实例与分布式心跳表';
COMMENT ON COLUMN agent_runtime.agent_run.run_id IS '运行批次主键 ID';
COMMENT ON COLUMN agent_runtime.agent_run.tenant_id IS '租户 ID';
COMMENT ON COLUMN agent_runtime.agent_run.user_id IS '发起用户 ID';
COMMENT ON COLUMN agent_runtime.agent_run.session_id IS '所属对话会话 ID';
COMMENT ON COLUMN agent_runtime.agent_run.user_msg_id IS '关联用户提问消息 ID';
COMMENT ON COLUMN agent_runtime.agent_run.assistant_msg_id IS '关联助手回复消息 ID';
COMMENT ON COLUMN agent_runtime.agent_run.node_id IS '当前执行实例节点标识';
COMMENT ON COLUMN agent_runtime.agent_run.status IS '运行状态（RUNNING / WAITING_APPROVAL / DONE / CANCELLED / ERROR）';
COMMENT ON COLUMN agent_runtime.agent_run.error_message IS '失败异常信息';
COMMENT ON COLUMN agent_runtime.agent_run.heartbeat_at IS '最近一次运行心跳时间';
COMMENT ON COLUMN agent_runtime.agent_run.started_at IS '运行开始时间';
COMMENT ON COLUMN agent_runtime.agent_run.finished_at IS '运行结束时间';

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

COMMENT ON TABLE agent_runtime.graph_checkpoint IS '图编排运行时检查点状态快照表';
COMMENT ON COLUMN agent_runtime.graph_checkpoint.thread_id IS '执行线程或会话标识';
COMMENT ON COLUMN agent_runtime.graph_checkpoint.checkpoint_id IS '检查点唯一标识';
COMMENT ON COLUMN agent_runtime.graph_checkpoint.parent_checkpoint_id IS '上游父检查点标识';
COMMENT ON COLUMN agent_runtime.graph_checkpoint.node_name IS '生成该检查点的图节点名称';
COMMENT ON COLUMN agent_runtime.graph_checkpoint.state_payload IS '图状态数据快照（JSONB）';
COMMENT ON COLUMN agent_runtime.graph_checkpoint.metadata IS '检查点扩展元数据（JSONB）';
COMMENT ON COLUMN agent_runtime.graph_checkpoint.created_at IS '创建时间';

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

COMMENT ON TABLE agent_runtime.tool_execution_record IS 'Agent 工具调用幂等与人工审批记录表';
COMMENT ON COLUMN agent_runtime.tool_execution_record.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN agent_runtime.tool_execution_record.tenant_id IS '租户 ID';
COMMENT ON COLUMN agent_runtime.tool_execution_record.idempotency_key IS '工具调用幂等防重键（租户内唯一）';
COMMENT ON COLUMN agent_runtime.tool_execution_record.run_id IS '所属 Agent 运行批次 ID';
COMMENT ON COLUMN agent_runtime.tool_execution_record.session_id IS '所属对话会话 ID';
COMMENT ON COLUMN agent_runtime.tool_execution_record.user_id IS '触发用户 ID';
COMMENT ON COLUMN agent_runtime.tool_execution_record.endpoint_code IS '目标集成接口或工具编码';
COMMENT ON COLUMN agent_runtime.tool_execution_record.http_method IS '目标调用 HTTP 方法';
COMMENT ON COLUMN agent_runtime.tool_execution_record.params_json IS '工具调用入参（JSONB）';
COMMENT ON COLUMN agent_runtime.tool_execution_record.status IS '执行状态（PENDING_APPROVAL / APPROVED / REJECTED / RUNNING / SUCCEEDED / FAILED）';
COMMENT ON COLUMN agent_runtime.tool_execution_record.result_payload IS '工具返回结果载荷';
COMMENT ON COLUMN agent_runtime.tool_execution_record.approved_by IS '审批人用户 ID';
COMMENT ON COLUMN agent_runtime.tool_execution_record.approved_at IS '审批处理时间';
COMMENT ON COLUMN agent_runtime.tool_execution_record.reject_reason IS '审批拒绝原因';
COMMENT ON COLUMN agent_runtime.tool_execution_record.created_at IS '创建时间';
COMMENT ON COLUMN agent_runtime.tool_execution_record.updated_at IS '更新时间';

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

COMMENT ON TABLE agent_runtime.long_term_memory IS 'Agent 长期记忆存储表（支持向量语义召回）';
COMMENT ON COLUMN agent_runtime.long_term_memory.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN agent_runtime.long_term_memory.tenant_id IS '租户 ID';
COMMENT ON COLUMN agent_runtime.long_term_memory.user_id IS '记忆归属用户 ID';
COMMENT ON COLUMN agent_runtime.long_term_memory.agent_id IS '关联 Agent 标识';
COMMENT ON COLUMN agent_runtime.long_term_memory.scope IS '记忆作用域（USER / WORKSPACE / SESSION）';
COMMENT ON COLUMN agent_runtime.long_term_memory.category IS '记忆类别（PROFILE / FACT / EPISODIC）';
COMMENT ON COLUMN agent_runtime.long_term_memory.content IS '记忆正文内容';
COMMENT ON COLUMN agent_runtime.long_term_memory.embedding IS '记忆内容语义向量';
COMMENT ON COLUMN agent_runtime.long_term_memory.importance IS '记忆重要度评分（0~1）';
COMMENT ON COLUMN agent_runtime.long_term_memory.source_session_id IS '提取来源会话 ID';
COMMENT ON COLUMN agent_runtime.long_term_memory.access_count IS '累计命中访问次数';
COMMENT ON COLUMN agent_runtime.long_term_memory.last_accessed_at IS '最近一次召回访问时间';
COMMENT ON COLUMN agent_runtime.long_term_memory.expires_at IS '记忆过期时间（为空表示永不过期）';
COMMENT ON COLUMN agent_runtime.long_term_memory.status IS '记忆状态（ACTIVE / ARCHIVED / DELETED）';
COMMENT ON COLUMN agent_runtime.long_term_memory.created_at IS '创建时间';
COMMENT ON COLUMN agent_runtime.long_term_memory.updated_at IS '更新时间';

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

COMMENT ON TABLE retrieval.knowledge_base IS '企业知识库配置主表';
COMMENT ON COLUMN retrieval.knowledge_base.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN retrieval.knowledge_base.tenant_id IS '租户 ID';
COMMENT ON COLUMN retrieval.knowledge_base.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN retrieval.knowledge_base.user_id IS '创建人或归属用户 ID';
COMMENT ON COLUMN retrieval.knowledge_base.name IS '知识库名称';
COMMENT ON COLUMN retrieval.knowledge_base.description IS '知识库简介与用途说明';
COMMENT ON COLUMN retrieval.knowledge_base.embedding_model_id IS '绑定向量化（Embedding）模型 ID';
COMMENT ON COLUMN retrieval.knowledge_base.rerank_model_id IS '绑定重排（Rerank）模型 ID';
COMMENT ON COLUMN retrieval.knowledge_base.embedding_dim IS '向量维度（如 768 / 1024 / 1536）';
COMMENT ON COLUMN retrieval.knowledge_base.visibility_scope IS '可见性范围（PRIVATE / ORG / TENANT）';
COMMENT ON COLUMN retrieval.knowledge_base.chunk_strategy IS '文档分块策略（RECURSIVE / MARKDOWN / PARAGRAPH / FIXED / PARENT_CHILD）';
COMMENT ON COLUMN retrieval.knowledge_base.chunk_delimiter IS '自定义分段分隔符';
COMMENT ON COLUMN retrieval.knowledge_base.chunk_size IS '单分块目标字符长度';
COMMENT ON COLUMN retrieval.knowledge_base.chunk_overlap IS '相邻分块重叠字符长度';
COMMENT ON COLUMN retrieval.knowledge_base.ingestion_config IS '文档解析与入库增强配置（JSONB）';
COMMENT ON COLUMN retrieval.knowledge_base.retrieval_config IS '混合检索、重排与过滤阈值配置（JSONB）';
COMMENT ON COLUMN retrieval.knowledge_base.created_at IS '创建时间';
COMMENT ON COLUMN retrieval.knowledge_base.updated_at IS '更新时间';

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

COMMENT ON TABLE retrieval.document_file IS '知识库与对话临时附件文档元数据表';
COMMENT ON COLUMN retrieval.document_file.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN retrieval.document_file.tenant_id IS '租户 ID';
COMMENT ON COLUMN retrieval.document_file.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN retrieval.document_file.user_id IS '上传人用户 ID';
COMMENT ON COLUMN retrieval.document_file.kb_id IS '所属知识库 ID（临时对话附件为空）';
COMMENT ON COLUMN retrieval.document_file.session_id IS '临时对话附件关联会话 ID（知识库文档为空）';
COMMENT ON COLUMN retrieval.document_file.file_name IS '原始文件名称';
COMMENT ON COLUMN retrieval.document_file.file_type IS '文件类型或扩展名';
COMMENT ON COLUMN retrieval.document_file.file_size IS '文件大小（字节）';
COMMENT ON COLUMN retrieval.document_file.file_object_id IS '关联统一文件服务对象 ID';
COMMENT ON COLUMN retrieval.document_file.storage_path IS '文件存储路径';
COMMENT ON COLUMN retrieval.document_file.content_hash IS '文件内容摘要（用于去重校验）';
COMMENT ON COLUMN retrieval.document_file.parse_status IS '解析入库状态（PENDING / PARSING / READY / FAILED）';
COMMENT ON COLUMN retrieval.document_file.chunk_count IS '已切分生成的分块总数';
COMMENT ON COLUMN retrieval.document_file.error_message IS '解析失败原因说明';
COMMENT ON COLUMN retrieval.document_file.created_at IS '创建时间';
COMMENT ON COLUMN retrieval.document_file.updated_at IS '更新时间';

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
    embedding_model_id UUID,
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
-- 旧表没有模型历史，仅首次升级时以当前绑定为基线。曾切换过模型的库需重新向量化。
DO $migration$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'retrieval' AND table_name = 'document_chunk' AND column_name = 'embedding_model_id'
    ) THEN
        ALTER TABLE retrieval.document_chunk ADD COLUMN embedding_model_id UUID;
        UPDATE retrieval.document_chunk c
        SET embedding_model_id = kb.embedding_model_id
        FROM retrieval.knowledge_base kb
        WHERE c.tenant_id = kb.tenant_id AND c.kb_id = kb.id
          AND c.embedding IS NOT NULL AND kb.embedding_model_id IS NOT NULL;
    END IF;
END;
$migration$;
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

COMMENT ON TABLE retrieval.document_chunk IS '文档分块与混合检索索引表（支持向量、全文与三元组检索）';
COMMENT ON COLUMN retrieval.document_chunk.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN retrieval.document_chunk.tenant_id IS '租户 ID';
COMMENT ON COLUMN retrieval.document_chunk.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN retrieval.document_chunk.kb_id IS '所属知识库 ID';
COMMENT ON COLUMN retrieval.document_chunk.doc_id IS '所属文档文件 ID';
COMMENT ON COLUMN retrieval.document_chunk.session_id IS '关联临时对话会话 ID';
COMMENT ON COLUMN retrieval.document_chunk.parent_chunk_id IS '父分块 ID（父子分块模式下子块指向父块）';
COMMENT ON COLUMN retrieval.document_chunk.chunk_type IS '分块类型（STANDARD / PARENT / CHILD）';
COMMENT ON COLUMN retrieval.document_chunk.chunk_index IS '文档内顺序分块编号';
COMMENT ON COLUMN retrieval.document_chunk.content IS '分块原文展示内容';
COMMENT ON COLUMN retrieval.document_chunk.index_content IS '用于向量化与全文检索的增强索引文本';
COMMENT ON COLUMN retrieval.document_chunk.metadata IS '分块元数据（JSONB，如页码、标题层级等）';
COMMENT ON COLUMN retrieval.document_chunk.embedding IS '分块语义向量';
COMMENT ON COLUMN retrieval.document_chunk.embedding_model_id IS '切片生成向量时绑定的模型标识，默认模型或无向量时为空';
COMMENT ON COLUMN retrieval.document_chunk.embedding_dim IS '语义向量维度';
COMMENT ON COLUMN retrieval.document_chunk.token_count IS '分块估算 Token 数';
COMMENT ON COLUMN retrieval.document_chunk.content_tsv IS '全文检索词向量（TSVECTOR）';
COMMENT ON COLUMN retrieval.document_chunk.created_at IS '创建时间';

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

COMMENT ON TABLE retrieval.rag_eval_dataset IS 'RAG 检索评测数据集主表';
COMMENT ON COLUMN retrieval.rag_eval_dataset.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN retrieval.rag_eval_dataset.tenant_id IS '租户 ID';
COMMENT ON COLUMN retrieval.rag_eval_dataset.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN retrieval.rag_eval_dataset.user_id IS '创建人用户 ID';
COMMENT ON COLUMN retrieval.rag_eval_dataset.kb_id IS '关联目标知识库 ID';
COMMENT ON COLUMN retrieval.rag_eval_dataset.name IS '评测集名称';
COMMENT ON COLUMN retrieval.rag_eval_dataset.description IS '评测集描述说明';
COMMENT ON COLUMN retrieval.rag_eval_dataset.query_count IS '评测集包含的 Query 总数';
COMMENT ON COLUMN retrieval.rag_eval_dataset.ood_count IS '其中域外拒答（OOD）用例数';
COMMENT ON COLUMN retrieval.rag_eval_dataset.created_at IS '创建时间';
COMMENT ON COLUMN retrieval.rag_eval_dataset.updated_at IS '更新时间';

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

COMMENT ON TABLE retrieval.rag_eval_query IS 'RAG 检索评测 Query 与标准答案标注表';
COMMENT ON COLUMN retrieval.rag_eval_query.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN retrieval.rag_eval_query.tenant_id IS '租户 ID';
COMMENT ON COLUMN retrieval.rag_eval_query.dataset_id IS '所属评测数据集 ID';
COMMENT ON COLUMN retrieval.rag_eval_query.query_text IS '评测查询问题文本';
COMMENT ON COLUMN retrieval.rag_eval_query.is_ood IS '是否为域外无答案（OOD）测试问题';
COMMENT ON COLUMN retrieval.rag_eval_query.gold_doc_ids IS '标准答案文档 ID 列表（JSONB 数组）';
COMMENT ON COLUMN retrieval.rag_eval_query.gold_doc_names IS '标准答案文档名称列表（JSONB 数组）';
COMMENT ON COLUMN retrieval.rag_eval_query.gold_chunk_ids IS '标准答案分块 ID 列表（JSONB 数组）';
COMMENT ON COLUMN retrieval.rag_eval_query.tags IS '用例分类标签列表（JSONB 数组）';
COMMENT ON COLUMN retrieval.rag_eval_query.remark IS '标注备注说明';
COMMENT ON COLUMN retrieval.rag_eval_query.created_at IS '创建时间';
COMMENT ON COLUMN retrieval.rag_eval_query.updated_at IS '更新时间';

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

COMMENT ON TABLE retrieval.rag_eval_run IS 'RAG 检索评测实验运行批次表';
COMMENT ON COLUMN retrieval.rag_eval_run.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN retrieval.rag_eval_run.tenant_id IS '租户 ID';
COMMENT ON COLUMN retrieval.rag_eval_run.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN retrieval.rag_eval_run.user_id IS '发起人用户 ID';
COMMENT ON COLUMN retrieval.rag_eval_run.dataset_id IS '关联评测数据集 ID';
COMMENT ON COLUMN retrieval.rag_eval_run.kb_id IS '关联知识库 ID';
COMMENT ON COLUMN retrieval.rag_eval_run.run_name IS '实验运行批次名称';
COMMENT ON COLUMN retrieval.rag_eval_run.status IS '运行状态（PENDING / RUNNING / COMPLETED / CANCELLED / FAILED）';
COMMENT ON COLUMN retrieval.rag_eval_run.total_count IS '本次评测总用例数';
COMMENT ON COLUMN retrieval.rag_eval_run.completed_count IS '已完成评测用例数';
COMMENT ON COLUMN retrieval.rag_eval_run.trace_top_n IS '记录候选归因明细的 Top-N 数量';
COMMENT ON COLUMN retrieval.rag_eval_run.config_snapshot IS '评测时检索与重排参数快照（JSONB）';
COMMENT ON COLUMN retrieval.rag_eval_run.summary_metrics IS '汇总评测指标（JSONB，如 Hit@K、MRR、NDCG）';
COMMENT ON COLUMN retrieval.rag_eval_run.error_message IS '运行失败错误信息';
COMMENT ON COLUMN retrieval.rag_eval_run.started_at IS '评测开始时间';
COMMENT ON COLUMN retrieval.rag_eval_run.finished_at IS '评测结束时间';
COMMENT ON COLUMN retrieval.rag_eval_run.created_at IS '创建时间';
COMMENT ON COLUMN retrieval.rag_eval_run.updated_at IS '更新时间';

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

COMMENT ON TABLE retrieval.rag_eval_result IS 'RAG 检索评测逐条用例结果与候选归因明细表';
COMMENT ON COLUMN retrieval.rag_eval_result.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN retrieval.rag_eval_result.tenant_id IS '租户 ID';
COMMENT ON COLUMN retrieval.rag_eval_result.run_id IS '所属评测运行批次 ID';
COMMENT ON COLUMN retrieval.rag_eval_result.dataset_id IS '所属评测数据集 ID';
COMMENT ON COLUMN retrieval.rag_eval_result.query_id IS '关联评测 Query ID';
COMMENT ON COLUMN retrieval.rag_eval_result.query_text IS '评测问题文本快照';
COMMENT ON COLUMN retrieval.rag_eval_result.is_ood IS '是否为域外无答案（OOD）问题';
COMMENT ON COLUMN retrieval.rag_eval_result.gold_doc_ids IS '标准答案文档 ID 快照（JSONB）';
COMMENT ON COLUMN retrieval.rag_eval_result.gold_doc_names IS '标准答案文档名称快照（JSONB）';
COMMENT ON COLUMN retrieval.rag_eval_result.hit_at_1 IS 'Hit@1 命中指标';
COMMENT ON COLUMN retrieval.rag_eval_result.hit_at_5 IS 'Hit@5 命中指标';
COMMENT ON COLUMN retrieval.rag_eval_result.recall_at_10 IS 'Recall@10 召回率指标';
COMMENT ON COLUMN retrieval.rag_eval_result.mrr_at_10 IS 'MRR@10 平均倒数排名指标';
COMMENT ON COLUMN retrieval.rag_eval_result.ndcg_at_10 IS 'NDCG@10 归一化折损累计增益指标';
COMMENT ON COLUMN retrieval.rag_eval_result.ood_rejected IS '域外问题是否成功拒答';
COMMENT ON COLUMN retrieval.rag_eval_result.latency_ms IS '单条检索耗时（毫秒）';
COMMENT ON COLUMN retrieval.rag_eval_result.auto_error_type IS '系统自动归因的错误类型（PASS 或具体召回/重排错误类型）';
COMMENT ON COLUMN retrieval.rag_eval_result.human_error_type IS '人工复核标注的错误类型';
COMMENT ON COLUMN retrieval.rag_eval_result.human_note IS '人工复核备注';
COMMENT ON COLUMN retrieval.rag_eval_result.reviewed IS '是否已完成人工复核';
COMMENT ON COLUMN retrieval.rag_eval_result.route_metrics IS '各召回通道耗时与命中统计（JSONB）';
COMMENT ON COLUMN retrieval.rag_eval_result.gold_trace IS '标准答案在各检索阶段的排名轨迹（JSONB）';
COMMENT ON COLUMN retrieval.rag_eval_result.top_candidates IS 'Top-N 候选分块详情与打分快照（JSONB）';
COMMENT ON COLUMN retrieval.rag_eval_result.created_at IS '创建时间';
COMMENT ON COLUMN retrieval.rag_eval_result.updated_at IS '更新时间';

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

COMMENT ON TABLE audit_center.audit_data_change IS '关键业务数据变更防篡改审计日志表';
COMMENT ON COLUMN audit_center.audit_data_change.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN audit_center.audit_data_change.seq_no IS '全局单调递增审计序列号（用于哈希链顺序校验）';
COMMENT ON COLUMN audit_center.audit_data_change.tenant_id IS '租户 ID';
COMMENT ON COLUMN audit_center.audit_data_change.org_id IS '操作人所属组织机构 ID';
COMMENT ON COLUMN audit_center.audit_data_change.biz_module IS '业务模块标识';
COMMENT ON COLUMN audit_center.audit_data_change.biz_table IS '变更业务表名或实体标识';
COMMENT ON COLUMN audit_center.audit_data_change.biz_id IS '变更业务记录主键 ID';
COMMENT ON COLUMN audit_center.audit_data_change.action IS '操作动作类型（CREATE / UPDATE / DELETE 等）';
COMMENT ON COLUMN audit_center.audit_data_change.actor_type IS '操作主体类型（USER / AGENT / SYSTEM）';
COMMENT ON COLUMN audit_center.audit_data_change.actor_id IS '操作主体 ID';
COMMENT ON COLUMN audit_center.audit_data_change.actor_name IS '操作主体名称';
COMMENT ON COLUMN audit_center.audit_data_change.actor_role IS '操作主体角色列表';
COMMENT ON COLUMN audit_center.audit_data_change.trace_id IS '全链路追踪 ID';
COMMENT ON COLUMN audit_center.audit_data_change.session_id IS '关联会话 ID';
COMMENT ON COLUMN audit_center.audit_data_change.client_ip IS '客户端来源 IP 地址';
COMMENT ON COLUMN audit_center.audit_data_change.request_uri IS '触发变更的请求路径';
COMMENT ON COLUMN audit_center.audit_data_change.before_data IS '变更前数据快照（JSON 文本）';
COMMENT ON COLUMN audit_center.audit_data_change.after_data IS '变更后数据快照（JSON 文本）';
COMMENT ON COLUMN audit_center.audit_data_change.executed_sql IS '执行的 SQL 或操作摘要';
COMMENT ON COLUMN audit_center.audit_data_change.affected_rows IS '受影响记录行数';
COMMENT ON COLUMN audit_center.audit_data_change.reason IS '变更原因说明';
COMMENT ON COLUMN audit_center.audit_data_change.ticket_no IS '关联审批单号或工单号';
COMMENT ON COLUMN audit_center.audit_data_change.prev_hash IS '上一条审计记录的防篡改哈希值';
COMMENT ON COLUMN audit_center.audit_data_change.record_hash IS '当前审计记录的防篡改哈希值';
COMMENT ON COLUMN audit_center.audit_data_change.archived IS '是否已冷归档';
COMMENT ON COLUMN audit_center.audit_data_change.created_at IS '审计记录创建时间';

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

COMMENT ON TABLE audit_center.audit_agent_trace IS 'Agent 全链路执行与合规防篡改审计轨迹表';
COMMENT ON COLUMN audit_center.audit_agent_trace.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN audit_center.audit_agent_trace.seq_no IS '全局单调递增审计序列号（用于哈希链校验）';
COMMENT ON COLUMN audit_center.audit_agent_trace.tenant_id IS '租户 ID';
COMMENT ON COLUMN audit_center.audit_agent_trace.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN audit_center.audit_agent_trace.session_id IS '关联对话会话 ID';
COMMENT ON COLUMN audit_center.audit_agent_trace.turn_id IS '对话轮次 ID';
COMMENT ON COLUMN audit_center.audit_agent_trace.step_id IS '执行步骤 ID';
COMMENT ON COLUMN audit_center.audit_agent_trace.step_type IS '轨迹步骤类型（LLM / TOOL / HANDOFF / GUARDRAIL / APPROVAL 等）';
COMMENT ON COLUMN audit_center.audit_agent_trace.trace_id IS '全链路追踪 ID';
COMMENT ON COLUMN audit_center.audit_agent_trace.actor_id IS '发起用户 ID';
COMMENT ON COLUMN audit_center.audit_agent_trace.actor_name IS '发起用户名称';
COMMENT ON COLUMN audit_center.audit_agent_trace.agent_name IS '当前执行 Agent 名称';
COMMENT ON COLUMN audit_center.audit_agent_trace.source_agent IS '多智能体交接源 Agent';
COMMENT ON COLUMN audit_center.audit_agent_trace.target_agent IS '多智能体交接目标 Agent';
COMMENT ON COLUMN audit_center.audit_agent_trace.handoff_summary IS '多智能体交接摘要';
COMMENT ON COLUMN audit_center.audit_agent_trace.handoff_status IS '交接状态';
COMMENT ON COLUMN audit_center.audit_agent_trace.tool_name IS '调用工具名称';
COMMENT ON COLUMN audit_center.audit_agent_trace.tool_args IS '工具调用入参摘要';
COMMENT ON COLUMN audit_center.audit_agent_trace.tool_result IS '工具返回结果摘要';
COMMENT ON COLUMN audit_center.audit_agent_trace.risk_level IS '风险等级（LOW / MEDIUM / HIGH / CRITICAL）';
COMMENT ON COLUMN audit_center.audit_agent_trace.model_name IS '调用模型名称';
COMMENT ON COLUMN audit_center.audit_agent_trace.prompt_version IS '使用 Prompt 版本标识';
COMMENT ON COLUMN audit_center.audit_agent_trace.model_params IS '模型推理参数摘要';
COMMENT ON COLUMN audit_center.audit_agent_trace.input_tokens IS '输入 Token 数';
COMMENT ON COLUMN audit_center.audit_agent_trace.output_tokens IS '输出 Token 数';
COMMENT ON COLUMN audit_center.audit_agent_trace.total_tokens IS '总 Token 数';
COMMENT ON COLUMN audit_center.audit_agent_trace.estimated_cost IS '估算调用费用';
COMMENT ON COLUMN audit_center.audit_agent_trace.latency_ms IS '步骤执行耗时（毫秒）';
COMMENT ON COLUMN audit_center.audit_agent_trace.status IS '步骤执行状态（SUCCESS / FAILED / BLOCKED 等）';
COMMENT ON COLUMN audit_center.audit_agent_trace.error_message IS '失败错误信息';
COMMENT ON COLUMN audit_center.audit_agent_trace.approval_status IS '人工审批状态';
COMMENT ON COLUMN audit_center.audit_agent_trace.approver_id IS '审批人用户 ID';
COMMENT ON COLUMN audit_center.audit_agent_trace.approver_name IS '审批人名称';
COMMENT ON COLUMN audit_center.audit_agent_trace.approval_comment IS '审批意见';
COMMENT ON COLUMN audit_center.audit_agent_trace.guardrail_type IS '触发的安全护栏类型';
COMMENT ON COLUMN audit_center.audit_agent_trace.blocked IS '是否被安全护栏拦截';
COMMENT ON COLUMN audit_center.audit_agent_trace.guardrail_detail IS '安全护栏检测详情';
COMMENT ON COLUMN audit_center.audit_agent_trace.input_summary IS '输入内容脱敏摘要';
COMMENT ON COLUMN audit_center.audit_agent_trace.output_summary IS '输出内容脱敏摘要';
COMMENT ON COLUMN audit_center.audit_agent_trace.prev_hash IS '上一条审计记录的防篡改哈希值';
COMMENT ON COLUMN audit_center.audit_agent_trace.record_hash IS '当前审计记录的防篡改哈希值';
COMMENT ON COLUMN audit_center.audit_agent_trace.archived IS '是否已冷归档';
COMMENT ON COLUMN audit_center.audit_agent_trace.created_at IS '审计记录创建时间';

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

COMMENT ON TABLE audit_center.audit_login_log IS '用户登录与登出安全审计日志表';
COMMENT ON COLUMN audit_center.audit_login_log.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN audit_center.audit_login_log.tenant_id IS '租户 ID';
COMMENT ON COLUMN audit_center.audit_login_log.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN audit_center.audit_login_log.user_id IS '用户 ID';
COMMENT ON COLUMN audit_center.audit_login_log.username IS '登录用户名';
COMMENT ON COLUMN audit_center.audit_login_log.event_type IS '认证事件类型（LOGIN / LOGOUT / REFRESH 等）';
COMMENT ON COLUMN audit_center.audit_login_log.login_method IS '认证方式（PASSWORD / OAUTH2 / SSO 等）';
COMMENT ON COLUMN audit_center.audit_login_log.client_id IS 'OAuth2 客户端标识';
COMMENT ON COLUMN audit_center.audit_login_log.status IS '认证结果状态（SUCCESS / FAILED）';
COMMENT ON COLUMN audit_center.audit_login_log.failure_reason IS '登录失败原因';
COMMENT ON COLUMN audit_center.audit_login_log.client_ip IS '客户端来源 IP 地址';
COMMENT ON COLUMN audit_center.audit_login_log.user_agent IS '原始浏览器 User-Agent';
COMMENT ON COLUMN audit_center.audit_login_log.browser IS '解析后的浏览器名称';
COMMENT ON COLUMN audit_center.audit_login_log.os IS '解析后的操作系统名称';
COMMENT ON COLUMN audit_center.audit_login_log.trace_id IS '全链路追踪 ID';
COMMENT ON COLUMN audit_center.audit_login_log.archived IS '是否已冷归档';
COMMENT ON COLUMN audit_center.audit_login_log.created_at IS '记录创建时间';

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

COMMENT ON TABLE audit_center.audit_alert IS '审计风控实时告警记录表';
COMMENT ON COLUMN audit_center.audit_alert.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN audit_center.audit_alert.tenant_id IS '租户 ID';
COMMENT ON COLUMN audit_center.audit_alert.alert_type IS '告警类型（如 TOKEN_SPIKE / TOOL_FAILURE / GUARDRAIL / LOGIN_BRUTE）';
COMMENT ON COLUMN audit_center.audit_alert.severity IS '告警严重级别（LOW / MEDIUM / HIGH / CRITICAL）';
COMMENT ON COLUMN audit_center.audit_alert.title IS '告警标题';
COMMENT ON COLUMN audit_center.audit_alert.detail IS '告警详细说明';
COMMENT ON COLUMN audit_center.audit_alert.trace_id IS '关联全链路追踪 ID';
COMMENT ON COLUMN audit_center.audit_alert.session_id IS '关联会话 ID';
COMMENT ON COLUMN audit_center.audit_alert.actor_name IS '触发告警的操作主体名称';
COMMENT ON COLUMN audit_center.audit_alert.status IS '告警处置状态（OPEN / ACKNOWLEDGED / RESOLVED / IGNORED）';
COMMENT ON COLUMN audit_center.audit_alert.handled_by IS '处置人用户标识';
COMMENT ON COLUMN audit_center.audit_alert.handled_comment IS '处置备注说明';
COMMENT ON COLUMN audit_center.audit_alert.handled_at IS '处置完成时间';
COMMENT ON COLUMN audit_center.audit_alert.created_at IS '告警产生时间';

CREATE TABLE IF NOT EXISTS audit_center.audit_archive_log (
    id           UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id    VARCHAR(64)  NOT NULL,
    audit_type   VARCHAR(64)  NOT NULL,
    cutoff_time  TIMESTAMPTZ  NOT NULL,
    record_count BIGINT       NOT NULL DEFAULT 0,
    archive_path VARCHAR(512),
    file_sha256  VARCHAR(64),
    triggered_by VARCHAR(128) NOT NULL DEFAULT 'system',
    status       VARCHAR(32)  NOT NULL DEFAULT 'SUCCESS',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- 历史归档可能混合多个租户，旧批次保留空归属，禁止分配给默认租户。
ALTER TABLE audit_center.audit_archive_log ADD COLUMN IF NOT EXISTS tenant_id VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_audit_archive_log_tenant_created
    ON audit_center.audit_archive_log (tenant_id, created_at DESC);

COMMENT ON COLUMN audit_center.audit_archive_log.tenant_id IS '归档批次所属租户，历史混合批次为空';
COMMENT ON TABLE audit_center.audit_archive_log IS '审计日志冷热分层归档批次记录表';
COMMENT ON COLUMN audit_center.audit_archive_log.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN audit_center.audit_archive_log.audit_type IS '归档审计日志类型（DATA_CHANGE / AGENT_TRACE / LOGIN_LOG）';
COMMENT ON COLUMN audit_center.audit_archive_log.cutoff_time IS '本次归档截止时间点';
COMMENT ON COLUMN audit_center.audit_archive_log.record_count IS '本次归档记录条数';
COMMENT ON COLUMN audit_center.audit_archive_log.archive_path IS '归档文件存储路径';
COMMENT ON COLUMN audit_center.audit_archive_log.file_sha256 IS '归档文件 SHA-256 完整性校验值';
COMMENT ON COLUMN audit_center.audit_archive_log.triggered_by IS '触发归档的操作人或任务标识';
COMMENT ON COLUMN audit_center.audit_archive_log.status IS '归档执行状态（SUCCESS / FAILED）';
COMMENT ON COLUMN audit_center.audit_archive_log.created_at IS '归档记录创建时间';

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

COMMENT ON TABLE audit_center.audit_policy_config IS '租户级审计风控告警阈值与冷热留存策略配置表';
COMMENT ON COLUMN audit_center.audit_policy_config.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN audit_center.audit_policy_config.tenant_id IS '租户 ID（每租户唯一）';
COMMENT ON COLUMN audit_center.audit_policy_config.session_token_spike_threshold IS '单会话 Token 突增告警阈值';
COMMENT ON COLUMN audit_center.audit_policy_config.tool_failure_window_minutes IS '工具连续失败检测滑动窗口（分钟）';
COMMENT ON COLUMN audit_center.audit_policy_config.tool_failure_threshold IS '窗口内工具失败次数告警阈值';
COMMENT ON COLUMN audit_center.audit_policy_config.guardrail_window_minutes IS '安全护栏触发检测滑动窗口（分钟）';
COMMENT ON COLUMN audit_center.audit_policy_config.guardrail_threshold IS '窗口内护栏拦截次数告警阈值';
COMMENT ON COLUMN audit_center.audit_policy_config.login_failure_window_minutes IS '登录失败爆破检测滑动窗口（分钟）';
COMMENT ON COLUMN audit_center.audit_policy_config.login_failure_threshold IS '窗口内登录失败次数告警阈值';
COMMENT ON COLUMN audit_center.audit_policy_config.hot_retention_days IS '热数据在线留存天数';
COMMENT ON COLUMN audit_center.audit_policy_config.updated_by IS '最后更新操作人';
COMMENT ON COLUMN audit_center.audit_policy_config.updated_at IS '最后更新时间';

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

COMMENT ON TABLE file_storage.file_object IS '统一对象存储文件元数据表';
COMMENT ON COLUMN file_storage.file_object.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN file_storage.file_object.tenant_id IS '租户 ID';
COMMENT ON COLUMN file_storage.file_object.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN file_storage.file_object.bucket_name IS '存储桶名称';
COMMENT ON COLUMN file_storage.file_object.object_key IS '对象存储路径键（桶内唯一）';
COMMENT ON COLUMN file_storage.file_object.original_name IS '原始上传文件名';
COMMENT ON COLUMN file_storage.file_object.extension IS '文件扩展名（不含点号）';
COMMENT ON COLUMN file_storage.file_object.content_type IS '文件 MIME 类型';
COMMENT ON COLUMN file_storage.file_object.size_bytes IS '文件字节大小';
COMMENT ON COLUMN file_storage.file_object.sha256 IS '文件内容 SHA-256 摘要';
COMMENT ON COLUMN file_storage.file_object.biz_type IS '业务归属分类（如 GENERAL / KB / CHAT / AVATAR）';
COMMENT ON COLUMN file_storage.file_object.access_level IS '访问权限级别（PRIVATE / PUBLIC）';
COMMENT ON COLUMN file_storage.file_object.upload_status IS '上传状态（INIT / READY / FAILED）';
COMMENT ON COLUMN file_storage.file_object.uploader_id IS '上传人用户 ID';
COMMENT ON COLUMN file_storage.file_object.uploader_name IS '上传人显示名称';
COMMENT ON COLUMN file_storage.file_object.remark IS '文件备注说明';
COMMENT ON COLUMN file_storage.file_object.deleted IS '逻辑删除标记';
COMMENT ON COLUMN file_storage.file_object.created_at IS '创建时间';
COMMENT ON COLUMN file_storage.file_object.updated_at IS '更新时间';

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

COMMENT ON TABLE file_storage.file_biz_relation IS '文件对象与业务单据多对多关联表';
COMMENT ON COLUMN file_storage.file_biz_relation.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN file_storage.file_biz_relation.tenant_id IS '租户 ID';
COMMENT ON COLUMN file_storage.file_biz_relation.file_id IS '关联文件对象 ID';
COMMENT ON COLUMN file_storage.file_biz_relation.biz_type IS '业务模块或单据类型';
COMMENT ON COLUMN file_storage.file_biz_relation.biz_id IS '业务单据主键 ID';
COMMENT ON COLUMN file_storage.file_biz_relation.biz_field IS '业务单据附件字段分组标识';
COMMENT ON COLUMN file_storage.file_biz_relation.sort_order IS '排序序号（升序）';
COMMENT ON COLUMN file_storage.file_biz_relation.created_by IS '创建人用户 ID';
COMMENT ON COLUMN file_storage.file_biz_relation.created_at IS '创建时间';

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

COMMENT ON TABLE file_storage.file_gc_task IS '底层存储对象延迟物理清理与故障补偿任务表';
COMMENT ON COLUMN file_storage.file_gc_task.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN file_storage.file_gc_task.bucket_name IS '待清理对象所在存储桶名称';
COMMENT ON COLUMN file_storage.file_gc_task.object_key IS '待清理对象存储路径键';
COMMENT ON COLUMN file_storage.file_gc_task.status IS '任务状态（PENDING / PROCESSING / DONE / FAILED）';
COMMENT ON COLUMN file_storage.file_gc_task.retry_count IS '已重试次数';
COMMENT ON COLUMN file_storage.file_gc_task.next_retry_at IS '下次可调度重试时间';
COMMENT ON COLUMN file_storage.file_gc_task.lease_owner IS '当前认领执行的实例标识';
COMMENT ON COLUMN file_storage.file_gc_task.lease_until IS '执行租约过期时间';
COMMENT ON COLUMN file_storage.file_gc_task.last_error IS '最近一次清理失败错误信息';
COMMENT ON COLUMN file_storage.file_gc_task.created_at IS '任务创建时间';
COMMENT ON COLUMN file_storage.file_gc_task.updated_at IS '任务更新时间';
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
    login_captcha_mode            VARCHAR(16)   NOT NULL DEFAULT 'ALWAYS',
    login_captcha_fail_threshold  INTEGER       NOT NULL DEFAULT 3,
    require_proof_key             BOOLEAN       NOT NULL DEFAULT FALSE,
    require_authorization_consent BOOLEAN       NOT NULL DEFAULT FALSE,
    enabled                       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at                    TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at                    TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_oauth2_registered_client_id
    ON auth_center.oauth2_registered_client (client_id);

COMMENT ON TABLE auth_center.oauth2_registered_client IS 'OAuth2 / OIDC 注册客户端配置表';
COMMENT ON COLUMN auth_center.oauth2_registered_client.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.client_id IS '客户端唯一标识';
COMMENT ON COLUMN auth_center.oauth2_registered_client.client_id_issued_at IS '客户端标识签发时间';
COMMENT ON COLUMN auth_center.oauth2_registered_client.client_secret IS '客户端密钥（加密存储）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.client_secret_expires_at IS '客户端密钥过期时间';
COMMENT ON COLUMN auth_center.oauth2_registered_client.client_name IS '客户端展示名称';
COMMENT ON COLUMN auth_center.oauth2_registered_client.client_authentication_methods IS '允许的客户端认证方式（逗号分隔）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.authorization_grant_types IS '允许的 OAuth2 授权模式（逗号分隔）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.redirect_uris IS '授权回调白名单地址（逗号分隔）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.post_logout_redirect_uris IS '登出后重定向白名单地址（逗号分隔）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.scopes IS '允许申请的权限范围（逗号分隔）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.access_token_ttl_seconds IS '访问令牌有效期（秒）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.refresh_token_ttl_seconds IS '刷新令牌有效期（秒）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.login_captcha_mode IS '登录人机验证模式（ALWAYS 每次必验 / ADAPTIVE 连续失败触发 / DISABLED 关闭）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.login_captcha_fail_threshold IS '自适应人机验证触发阈值（同账号或来源 IP 连续登录失败次数）';
COMMENT ON COLUMN auth_center.oauth2_registered_client.require_proof_key IS '是否强制启用 PKCE 校验';
COMMENT ON COLUMN auth_center.oauth2_registered_client.require_authorization_consent IS '是否需要用户手动确认授权同意页';
COMMENT ON COLUMN auth_center.oauth2_registered_client.enabled IS '是否启用该客户端';
COMMENT ON COLUMN auth_center.oauth2_registered_client.created_at IS '创建时间';
COMMENT ON COLUMN auth_center.oauth2_registered_client.updated_at IS '更新时间';

CREATE TABLE IF NOT EXISTS auth_center.oauth2_authorization_consent (
    id                   UUID          PRIMARY KEY DEFAULT uuidv7(),
    registered_client_id VARCHAR(100)  NOT NULL,
    principal_name       VARCHAR(200)  NOT NULL,
    authorities          VARCHAR(1000) NOT NULL,
    created_at           TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_oauth2_consent_client_principal
    ON auth_center.oauth2_authorization_consent (registered_client_id, principal_name);

COMMENT ON TABLE auth_center.oauth2_authorization_consent IS 'OAuth2 用户授权同意记录表';
COMMENT ON COLUMN auth_center.oauth2_authorization_consent.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN auth_center.oauth2_authorization_consent.registered_client_id IS '关联 OAuth2 注册客户端 ID';
COMMENT ON COLUMN auth_center.oauth2_authorization_consent.principal_name IS '已授权主体用户名';
COMMENT ON COLUMN auth_center.oauth2_authorization_consent.authorities IS '用户同意授予的权限范围列表（逗号分隔）';
COMMENT ON COLUMN auth_center.oauth2_authorization_consent.created_at IS '授权创建时间';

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

COMMENT ON TABLE notify_center.notify_message IS '站内信与系统通知消息主体表';
COMMENT ON COLUMN notify_center.notify_message.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN notify_center.notify_message.tenant_id IS '租户 ID';
COMMENT ON COLUMN notify_center.notify_message.org_id IS '关联组织机构 ID';
COMMENT ON COLUMN notify_center.notify_message.biz_event_id IS '业务事件幂等防重标识（租户内唯一）';
COMMENT ON COLUMN notify_center.notify_message.category IS '消息分类（SYSTEM / AUDIT_ALERT / APPROVAL / AGENT_TASK / SECURITY）';
COMMENT ON COLUMN notify_center.notify_message.level IS '重要级别（INFO / WARNING / URGENT）';
COMMENT ON COLUMN notify_center.notify_message.channel IS '发送通道（INBOX / EMAIL / WEBHOOK）';
COMMENT ON COLUMN notify_center.notify_message.title IS '消息标题';
COMMENT ON COLUMN notify_center.notify_message.content IS '消息正文内容';
COMMENT ON COLUMN notify_center.notify_message.biz_type IS '关联业务类型';
COMMENT ON COLUMN notify_center.notify_message.biz_id IS '关联业务对象 ID';
COMMENT ON COLUMN notify_center.notify_message.link_url IS '前端点击跳转链接路径';
COMMENT ON COLUMN notify_center.notify_message.sender_id IS '发送人用户 ID（系统通知可为空）';
COMMENT ON COLUMN notify_center.notify_message.sender_name IS '发送人展示名称';
COMMENT ON COLUMN notify_center.notify_message.extra_json IS '扩展元数据（JSON 文本）';
COMMENT ON COLUMN notify_center.notify_message.created_at IS '消息创建时间';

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

COMMENT ON TABLE notify_center.notify_recipient IS '站内信接收人与已读状态投递表';
COMMENT ON COLUMN notify_center.notify_recipient.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN notify_center.notify_recipient.tenant_id IS '租户 ID';
COMMENT ON COLUMN notify_center.notify_recipient.message_id IS '关联消息主体 ID';
COMMENT ON COLUMN notify_center.notify_recipient.recipient_id IS '接收人用户 ID';
COMMENT ON COLUMN notify_center.notify_recipient.is_read IS '是否已读';
COMMENT ON COLUMN notify_center.notify_recipient.read_at IS '标记已读时间';
COMMENT ON COLUMN notify_center.notify_recipient.deleted IS '逻辑删除标记';
COMMENT ON COLUMN notify_center.notify_recipient.created_at IS '投递创建时间';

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

COMMENT ON TABLE job_center.job_info IS '分布式定时任务配置主表';
COMMENT ON COLUMN job_center.job_info.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN job_center.job_info.tenant_id IS '租户 ID';
COMMENT ON COLUMN job_center.job_info.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN job_center.job_info.owner_user_id IS '任务负责人用户 ID';
COMMENT ON COLUMN job_center.job_info.job_code IS '任务唯一编码（租户内未删除唯一）';
COMMENT ON COLUMN job_center.job_info.job_name IS '任务名称';
COMMENT ON COLUMN job_center.job_info.job_group IS '任务分组（platform / ai / biz）';
COMMENT ON COLUMN job_center.job_info.executor_type IS '执行器类型（BEAN / HTTP）';
COMMENT ON COLUMN job_center.job_info.service_name IS '目标微服务名称（BEAN 模式）';
COMMENT ON COLUMN job_center.job_info.handler_name IS '处理器名称（@CudxJob 名称或 HTTP URL）';
COMMENT ON COLUMN job_center.job_info.job_param IS '任务执行参数（JSON 文本）';
COMMENT ON COLUMN job_center.job_info.schedule_type IS '调度类型（CRON / FIX_RATE / ONCE）';
COMMENT ON COLUMN job_center.job_info.schedule_conf IS '调度配置（Cron 表达式 / 间隔秒数 / 单次执行时间）';
COMMENT ON COLUMN job_center.job_info.route_strategy IS '路由策略（ROUND_ROBIN / RANDOM / FIRST / FAILOVER / SHARDING_BROADCAST）';
COMMENT ON COLUMN job_center.job_info.block_strategy IS '阻塞处理策略（DISCARD_LATER / SERIAL / COVER_EARLY）';
COMMENT ON COLUMN job_center.job_info.misfire_strategy IS '过期补偿策略（IGNORE / FIRE_ONCE_NOW）';
COMMENT ON COLUMN job_center.job_info.timeout_seconds IS '执行超时时间（秒）';
COMMENT ON COLUMN job_center.job_info.retry_count IS '失败最大重试次数';
COMMENT ON COLUMN job_center.job_info.alarm_user_ids IS '告警接收人用户 ID 列表（逗号分隔）';
COMMENT ON COLUMN job_center.job_info.status IS '调度状态（0=暂停 / 1=运行中）';
COMMENT ON COLUMN job_center.job_info.schedule_version IS '调度配置与启停版本号（并发防失写乐观校验）';
COMMENT ON COLUMN job_center.job_info.last_trigger_time IS '上次触发时间';
COMMENT ON COLUMN job_center.job_info.next_trigger_time IS '下次计划触发时间';
COMMENT ON COLUMN job_center.job_info.remark IS '任务备注说明';
COMMENT ON COLUMN job_center.job_info.created_by IS '创建人用户 ID';
COMMENT ON COLUMN job_center.job_info.created_at IS '创建时间';
COMMENT ON COLUMN job_center.job_info.updated_by IS '最后更新人用户 ID';
COMMENT ON COLUMN job_center.job_info.updated_at IS '最后更新时间';
COMMENT ON COLUMN job_center.job_info.deleted IS '逻辑删除标记';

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
    schedule_version  INTEGER,
    timeout_seconds   INTEGER,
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

ALTER TABLE job_center.job_log ADD COLUMN IF NOT EXISTS timeout_seconds INTEGER;
ALTER TABLE job_center.job_log ADD COLUMN IF NOT EXISTS schedule_version INTEGER;

CREATE INDEX IF NOT EXISTS idx_job_log_job_time
    ON job_center.job_log (job_id, trigger_time DESC);

CREATE INDEX IF NOT EXISTS idx_job_log_status_time
    ON job_center.job_log (handle_status, trigger_time);

COMMENT ON TABLE job_center.job_log IS '分布式定时任务调度与执行明细日志表';
COMMENT ON COLUMN job_center.job_log.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN job_center.job_log.tenant_id IS '租户 ID';
COMMENT ON COLUMN job_center.job_log.job_id IS '关联定时任务 ID';
COMMENT ON COLUMN job_center.job_log.job_code IS '任务编码快照';
COMMENT ON COLUMN job_center.job_log.job_name IS '任务名称快照';
COMMENT ON COLUMN job_center.job_log.trigger_type IS '触发方式（CRON / MANUAL / RETRY / API）';
COMMENT ON COLUMN job_center.job_log.trigger_user_id IS '手动触发操作人用户 ID';
COMMENT ON COLUMN job_center.job_log.trace_id IS '全链路追踪 ID';
COMMENT ON COLUMN job_center.job_log.executor_address IS '实际执行节点地址';
COMMENT ON COLUMN job_center.job_log.handler_name IS '执行处理器名称快照';
COMMENT ON COLUMN job_center.job_log.job_param IS '本次执行参数快照';
COMMENT ON COLUMN job_center.job_log.shard_index IS '分片广播当前分片索引';
COMMENT ON COLUMN job_center.job_log.shard_total IS '分片广播总分片数';
COMMENT ON COLUMN job_center.job_log.retry_attempt IS '当前第几次重试（0 表示首次）';
COMMENT ON COLUMN job_center.job_log.schedule_version IS '派发时的调度配置与启停版本号，历史日志为空时不自动重试';
COMMENT ON COLUMN job_center.job_log.timeout_seconds IS '本次派发的执行超时秒数，历史日志为空时沿用任务定义';
COMMENT ON COLUMN job_center.job_log.trigger_time IS '调度触发时间';
COMMENT ON COLUMN job_center.job_log.trigger_status IS '调度投递状态（PENDING / SUCCESS / FAILED）';
COMMENT ON COLUMN job_center.job_log.trigger_msg IS '调度投递结果说明';
COMMENT ON COLUMN job_center.job_log.handle_start_time IS '执行器开始执行时间';
COMMENT ON COLUMN job_center.job_log.handle_end_time IS '执行器结束执行时间';
COMMENT ON COLUMN job_center.job_log.duration_ms IS '业务执行耗时（毫秒）';
COMMENT ON COLUMN job_center.job_log.handle_status IS '业务执行状态（WAITING / RUNNING / SUCCESS / FAILED / TIMEOUT / KILLED）';
COMMENT ON COLUMN job_center.job_log.handle_msg IS '业务执行输出或错误详情';
COMMENT ON COLUMN job_center.job_log.created_at IS '日志创建时间';

CREATE TABLE IF NOT EXISTS job_center.job_plan (
    id UUID PRIMARY KEY DEFAULT uuidv7(),
    tenant_id VARCHAR(64) NOT NULL,
    job_id UUID NOT NULL,
    schedule_version INTEGER NOT NULL,
    executor_type VARCHAR(20) NOT NULL,
    due_time TIMESTAMPTZ NOT NULL
);
ALTER TABLE job_center.job_plan ADD COLUMN IF NOT EXISTS source_log_id UUID;
COMMENT ON COLUMN job_center.job_plan.source_log_id IS '重试依赖的原始失败日志编号，常规计划为空';
CREATE UNIQUE INDEX IF NOT EXISTS idx_job_plan_source ON job_center.job_plan (source_log_id)
    WHERE source_log_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_job_plan_due ON job_center.job_plan (due_time, id);
COMMENT ON TABLE job_center.job_plan IS '待派发的持久化调度计划';
COMMENT ON COLUMN job_center.job_plan.id IS '调度计划主键';
COMMENT ON COLUMN job_center.job_plan.tenant_id IS '租户编号';
COMMENT ON COLUMN job_center.job_plan.job_id IS '任务编号';
COMMENT ON COLUMN job_center.job_plan.schedule_version IS '预读时的调度版本';
COMMENT ON COLUMN job_center.job_plan.executor_type IS '派发线程池选择所用的执行器类型';
COMMENT ON COLUMN job_center.job_plan.due_time IS '数据库时钟下的计划派发时间';

CREATE TABLE IF NOT EXISTS job_center.job_scheduler_lock (
    lock_name    VARCHAR(64) PRIMARY KEY,
    locked_until TIMESTAMPTZ NOT NULL,
    locked_by    VARCHAR(128) NOT NULL
);

COMMENT ON TABLE job_center.job_scheduler_lock IS '分布式定时任务调度器互斥租约锁表';
COMMENT ON COLUMN job_center.job_scheduler_lock.lock_name IS '锁名称主键';
COMMENT ON COLUMN job_center.job_scheduler_lock.locked_until IS '锁租约到期时间';
COMMENT ON COLUMN job_center.job_scheduler_lock.locked_by IS '持锁调度实例标识';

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
     '{}',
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

COMMENT ON TABLE system_admin.sys_dict_type IS '平台数据字典类型主表';
COMMENT ON COLUMN system_admin.sys_dict_type.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_dict_type.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_dict_type.dict_code IS '字典类型唯一编码';
COMMENT ON COLUMN system_admin.sys_dict_type.dict_name IS '字典类型名称';
COMMENT ON COLUMN system_admin.sys_dict_type.status IS '字典状态（ACTIVE / DISABLED）';
COMMENT ON COLUMN system_admin.sys_dict_type.system_built_in IS '是否为系统内置字典（内置字典受删除保护）';
COMMENT ON COLUMN system_admin.sys_dict_type.remark IS '备注说明';
COMMENT ON COLUMN system_admin.sys_dict_type.created_by IS '创建人用户 ID';
COMMENT ON COLUMN system_admin.sys_dict_type.created_at IS '创建时间';
COMMENT ON COLUMN system_admin.sys_dict_type.updated_by IS '最后更新人用户 ID';
COMMENT ON COLUMN system_admin.sys_dict_type.updated_at IS '最后更新时间';
COMMENT ON COLUMN system_admin.sys_dict_type.deleted IS '逻辑删除标记';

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

COMMENT ON TABLE system_admin.sys_dict_item IS '平台数据字典项明细表';
COMMENT ON COLUMN system_admin.sys_dict_item.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN system_admin.sys_dict_item.tenant_id IS '租户 ID';
COMMENT ON COLUMN system_admin.sys_dict_item.dict_code IS '所属字典类型编码';
COMMENT ON COLUMN system_admin.sys_dict_item.item_label IS '字典项默认展示文本';
COMMENT ON COLUMN system_admin.sys_dict_item.item_value IS '字典项实际存储值';
COMMENT ON COLUMN system_admin.sys_dict_item.tag_type IS '前端标签语义色（primary / success / warning / danger / info / 空）';
COMMENT ON COLUMN system_admin.sys_dict_item.css_class IS '自定义样式类名';
COMMENT ON COLUMN system_admin.sys_dict_item.is_default IS '是否为默认选中项';
COMMENT ON COLUMN system_admin.sys_dict_item.sort_order IS '排序序号（升序）';
COMMENT ON COLUMN system_admin.sys_dict_item.status IS '字典项状态（ACTIVE / DISABLED）';
COMMENT ON COLUMN system_admin.sys_dict_item.remark IS '备注说明';
COMMENT ON COLUMN system_admin.sys_dict_item.created_by IS '创建人用户 ID';
COMMENT ON COLUMN system_admin.sys_dict_item.created_at IS '创建时间';
COMMENT ON COLUMN system_admin.sys_dict_item.updated_by IS '最后更新人用户 ID';
COMMENT ON COLUMN system_admin.sys_dict_item.updated_at IS '最后更新时间';
COMMENT ON COLUMN system_admin.sys_dict_item.deleted IS '逻辑删除标记';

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

COMMENT ON TABLE workflow_center.wf_definition IS '统一 DAG 工作流定义主表';
COMMENT ON COLUMN workflow_center.wf_definition.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_definition.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_definition.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN workflow_center.wf_definition.cost_org_id IS 'AI Token 成本归属组织机构 ID';
COMMENT ON COLUMN workflow_center.wf_definition.flow_code IS '流程唯一编码（租户内未删除唯一）';
COMMENT ON COLUMN workflow_center.wf_definition.flow_name IS '流程名称';
COMMENT ON COLUMN workflow_center.wf_definition.category IS '流程分类（APPROVAL / AI_PIPELINE / HYBRID）';
COMMENT ON COLUMN workflow_center.wf_definition.icon IS '流程展示图标';
COMMENT ON COLUMN workflow_center.wf_definition.description IS '流程用途描述';
COMMENT ON COLUMN workflow_center.wf_definition.current_version IS '当前最新已发布版本号';
COMMENT ON COLUMN workflow_center.wf_definition.draft_graph IS '草稿态流程拓扑图定义（JSONB）';
COMMENT ON COLUMN workflow_center.wf_definition.draft_form IS '草稿态发起表单结构定义（JSONB）';
COMMENT ON COLUMN workflow_center.wf_definition.status IS '流程状态（DRAFT / PUBLISHED / DISABLED）';
COMMENT ON COLUMN workflow_center.wf_definition.created_by IS '创建人用户 ID';
COMMENT ON COLUMN workflow_center.wf_definition.created_at IS '创建时间';
COMMENT ON COLUMN workflow_center.wf_definition.updated_by IS '最后更新人用户 ID';
COMMENT ON COLUMN workflow_center.wf_definition.updated_at IS '最后更新时间';
COMMENT ON COLUMN workflow_center.wf_definition.deleted IS '逻辑删除标记';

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

COMMENT ON TABLE workflow_center.wf_definition_version IS '工作流不可变已发布版本快照表';
COMMENT ON COLUMN workflow_center.wf_definition_version.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_definition_version.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_definition_version.definition_id IS '所属工作流定义 ID';
COMMENT ON COLUMN workflow_center.wf_definition_version.version IS '发布版本号';
COMMENT ON COLUMN workflow_center.wf_definition_version.graph_json IS '已发布流程拓扑图快照（JSONB）';
COMMENT ON COLUMN workflow_center.wf_definition_version.form_schema IS '已发布发起表单结构快照（JSONB）';
COMMENT ON COLUMN workflow_center.wf_definition_version.published_by IS '发布人用户 ID';
COMMENT ON COLUMN workflow_center.wf_definition_version.published_at IS '发布时间';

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

COMMENT ON TABLE workflow_center.wf_instance IS '工作流运行实例主表';
COMMENT ON COLUMN workflow_center.wf_instance.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_instance.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_instance.org_id IS '发起所属组织机构 ID';
COMMENT ON COLUMN workflow_center.wf_instance.definition_id IS '关联工作流定义 ID';
COMMENT ON COLUMN workflow_center.wf_instance.version IS '发起时锁定的流程版本号';
COMMENT ON COLUMN workflow_center.wf_instance.flow_code IS '流程编码快照';
COMMENT ON COLUMN workflow_center.wf_instance.flow_name IS '流程名称快照';
COMMENT ON COLUMN workflow_center.wf_instance.title IS '流程实例标题';
COMMENT ON COLUMN workflow_center.wf_instance.biz_key IS '外部关联业务单据号';
COMMENT ON COLUMN workflow_center.wf_instance.request_id IS '流程发起幂等请求 ID（租户内唯一）';
COMMENT ON COLUMN workflow_center.wf_instance.request_digest IS '发起请求参数摘要（用于幂等冲突校验）';
COMMENT ON COLUMN workflow_center.wf_instance.starter_id IS '流程发起人用户 ID';
COMMENT ON COLUMN workflow_center.wf_instance.starter_name IS '流程发起人名称快照';
COMMENT ON COLUMN workflow_center.wf_instance.status IS '实例运行状态（RUNNING / WAITING_HUMAN / WAITING_ACTION / COMPLETED / REJECTED / CANCELLED / FAILED）';
COMMENT ON COLUMN workflow_center.wf_instance.current_node_ids IS '当前活跃节点 ID 列表（JSONB 数组）';
COMMENT ON COLUMN workflow_center.wf_instance.form_data IS '发起表单填写数据（JSONB）';
COMMENT ON COLUMN workflow_center.wf_instance.variables IS '流程上下文运行变量（JSONB）';
COMMENT ON COLUMN workflow_center.wf_instance.frozen_dependencies IS '在途实例冻结的外部依赖与版本快照（JSONB）';
COMMENT ON COLUMN workflow_center.wf_instance.error_message IS '异常终止错误信息';
COMMENT ON COLUMN workflow_center.wf_instance.started_at IS '流程发起时间';
COMMENT ON COLUMN workflow_center.wf_instance.finished_at IS '流程结束时间';
COMMENT ON COLUMN workflow_center.wf_instance.updated_at IS '最后更新时间';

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

COMMENT ON TABLE workflow_center.wf_node_execution IS '工作流节点执行轨迹明细表';
COMMENT ON COLUMN workflow_center.wf_node_execution.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_node_execution.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_node_execution.instance_id IS '所属流程实例 ID';
COMMENT ON COLUMN workflow_center.wf_node_execution.node_id IS '拓扑图节点 ID';
COMMENT ON COLUMN workflow_center.wf_node_execution.node_name IS '节点名称快照';
COMMENT ON COLUMN workflow_center.wf_node_execution.node_type IS '节点类型（START / END / APPROVAL / CONDITION / AI_LLM 等）';
COMMENT ON COLUMN workflow_center.wf_node_execution.status IS '节点执行状态（RUNNING / WAITING / COMPLETED / REJECTED / FAILED / CANCELLED）';
COMMENT ON COLUMN workflow_center.wf_node_execution.input_data IS '节点输入上下文快照（JSONB）';
COMMENT ON COLUMN workflow_center.wf_node_execution.output_data IS '节点输出结果快照（JSONB）';
COMMENT ON COLUMN workflow_center.wf_node_execution.token_usage IS 'AI 节点 Token 消耗统计（JSONB）';
COMMENT ON COLUMN workflow_center.wf_node_execution.duration_ms IS '节点执行耗时（毫秒）';
COMMENT ON COLUMN workflow_center.wf_node_execution.error_message IS '节点执行失败错误信息';
COMMENT ON COLUMN workflow_center.wf_node_execution.started_at IS '节点开始执行时间';
COMMENT ON COLUMN workflow_center.wf_node_execution.finished_at IS '节点结束执行时间';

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

COMMENT ON TABLE workflow_center.wf_task IS '工作流人工审批待办任务表';
COMMENT ON COLUMN workflow_center.wf_task.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_task.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_task.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN workflow_center.wf_task.instance_id IS '所属流程实例 ID';
COMMENT ON COLUMN workflow_center.wf_task.node_execution_id IS '所属节点执行记录 ID';
COMMENT ON COLUMN workflow_center.wf_task.flow_name IS '流程名称快照';
COMMENT ON COLUMN workflow_center.wf_task.instance_title IS '流程实例标题快照';
COMMENT ON COLUMN workflow_center.wf_task.starter_name IS '发起人名称快照';
COMMENT ON COLUMN workflow_center.wf_task.node_id IS '审批节点 ID';
COMMENT ON COLUMN workflow_center.wf_task.node_name IS '审批节点名称';
COMMENT ON COLUMN workflow_center.wf_task.assignee_id IS '审批办理人用户 ID';
COMMENT ON COLUMN workflow_center.wf_task.assignee_name IS '审批办理人名称快照';
COMMENT ON COLUMN workflow_center.wf_task.approval_mode IS '多人审批模式（ANY=或签 / ALL=会签 / SEQUENTIAL=依次审批）';
COMMENT ON COLUMN workflow_center.wf_task.sequence_order IS '依次审批顺序序号';
COMMENT ON COLUMN workflow_center.wf_task.status IS '待办任务状态（PENDING / WAITING_TURN / APPROVED / REJECTED / TRANSFERRED / CANCELLED / EXPIRED）';
COMMENT ON COLUMN workflow_center.wf_task.comment IS '审批意见';
COMMENT ON COLUMN workflow_center.wf_task.action_id IS '关联受控外部写动作 ID（若为动作审批）';
COMMENT ON COLUMN workflow_center.wf_task.remind_at IS '最近一次催办时间';
COMMENT ON COLUMN workflow_center.wf_task.due_at IS '审批超时截止时间';
COMMENT ON COLUMN workflow_center.wf_task.created_at IS '待办创建时间';
COMMENT ON COLUMN workflow_center.wf_task.handled_at IS '审批办理完成时间';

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

COMMENT ON TABLE workflow_center.wf_controlled_action IS '工作流受控外部写动作状态与幂等执行表';
COMMENT ON COLUMN workflow_center.wf_controlled_action.id IS '主键 ID（即跨重试/跨 Run 稳定 action_id，UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_controlled_action.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.instance_id IS '所属流程实例 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.node_execution_id IS '关联节点执行记录 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.run_id IS '关联 Agent 运行批次 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.source_agent_app_id IS '发起动作的来源 Agent 应用 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.source_agent_app_code IS '发起动作的来源 Agent 应用编码';
COMMENT ON COLUMN workflow_center.wf_controlled_action.source_agent_node_exec_id IS '发起动作的来源 Agent 节点执行记录 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.action_code IS '受控写动作契约编码';
COMMENT ON COLUMN workflow_center.wf_controlled_action.action_version IS '受控写动作契约版本';
COMMENT ON COLUMN workflow_center.wf_controlled_action.endpoint_code IS '目标外部集成接口编码';
COMMENT ON COLUMN workflow_center.wf_controlled_action.biz_object_id IS '目标业务对象 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.biz_object_version IS '目标业务对象版本号（用于乐观并发校验）';
COMMENT ON COLUMN workflow_center.wf_controlled_action.normalized_params IS '规范化后的执行入参快照（JSONB）';
COMMENT ON COLUMN workflow_center.wf_controlled_action.params_hash IS '规范化入参 SHA-256 摘要';
COMMENT ON COLUMN workflow_center.wf_controlled_action.starter_id IS '动作发起人用户 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.approver_id IS '审批通过人用户 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.approved_at IS '审批通过时间';
COMMENT ON COLUMN workflow_center.wf_controlled_action.status IS '动作状态机状态（PENDING_APPROVAL / APPROVED / EXECUTING / CONFIRMED_EFFECTIVE / FAILED / NEEDS_RECONCILE / REJECTED 等）';
COMMENT ON COLUMN workflow_center.wf_controlled_action.external_receipt_id IS '外部系统返回的业务回执编号';
COMMENT ON COLUMN workflow_center.wf_controlled_action.external_message IS '外部系统返回摘要或错误信息';
COMMENT ON COLUMN workflow_center.wf_controlled_action.writeback_status IS '本地业务回写补偿状态（PENDING / DONE / FAILED）';
COMMENT ON COLUMN workflow_center.wf_controlled_action.reconcile_assignee IS '待人工对账核销处理人用户 ID';
COMMENT ON COLUMN workflow_center.wf_controlled_action.attempt_count IS '已尝试调用外部系统次数';
COMMENT ON COLUMN workflow_center.wf_controlled_action.lease_owner IS '当前执行租约持有实例标识';
COMMENT ON COLUMN workflow_center.wf_controlled_action.lease_until IS '执行租约过期时间';
COMMENT ON COLUMN workflow_center.wf_controlled_action.created_at IS '创建时间';
COMMENT ON COLUMN workflow_center.wf_controlled_action.updated_at IS '更新时间';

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

COMMENT ON TABLE workflow_center.wf_outbox_event IS '受控动作确认生效后的本地回写 Outbox 事务补偿表';
COMMENT ON COLUMN workflow_center.wf_outbox_event.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_outbox_event.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_outbox_event.action_id IS '关联受控外部写动作 ID';
COMMENT ON COLUMN workflow_center.wf_outbox_event.instance_id IS '关联流程实例 ID';
COMMENT ON COLUMN workflow_center.wf_outbox_event.event_type IS 'Outbox 事件类型';
COMMENT ON COLUMN workflow_center.wf_outbox_event.dedup_key IS '事件幂等去重键（租户内唯一）';
COMMENT ON COLUMN workflow_center.wf_outbox_event.payload_json IS '事件载荷数据（JSONB）';
COMMENT ON COLUMN workflow_center.wf_outbox_event.status IS '投递补偿状态（PENDING / PROCESSING / DONE / FAILED）';
COMMENT ON COLUMN workflow_center.wf_outbox_event.retry_count IS '已重试次数';
COMMENT ON COLUMN workflow_center.wf_outbox_event.next_retry_at IS '下次可调度重试时间';
COMMENT ON COLUMN workflow_center.wf_outbox_event.last_error IS '最近一次执行失败错误信息';
COMMENT ON COLUMN workflow_center.wf_outbox_event.created_at IS '创建时间';
COMMENT ON COLUMN workflow_center.wf_outbox_event.updated_at IS '更新时间';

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

COMMENT ON TABLE workflow_center.wf_action_writeback_ledger IS '受控动作本地回写幂等防重账本表';
COMMENT ON COLUMN workflow_center.wf_action_writeback_ledger.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_action_writeback_ledger.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_action_writeback_ledger.dedup_key IS '回写防重唯一键（租户内唯一）';
COMMENT ON COLUMN workflow_center.wf_action_writeback_ledger.action_id IS '关联受控外部写动作 ID';
COMMENT ON COLUMN workflow_center.wf_action_writeback_ledger.instance_id IS '关联流程实例 ID';
COMMENT ON COLUMN workflow_center.wf_action_writeback_ledger.external_receipt_id IS '外部系统业务回执编号';
COMMENT ON COLUMN workflow_center.wf_action_writeback_ledger.payload_json IS '回写业务载荷快照（JSONB）';
COMMENT ON COLUMN workflow_center.wf_action_writeback_ledger.created_at IS '入账时间';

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

COMMENT ON TABLE workflow_center.wf_cc_record IS '工作流抄送记录表';
COMMENT ON COLUMN workflow_center.wf_cc_record.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_cc_record.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_cc_record.instance_id IS '所属流程实例 ID';
COMMENT ON COLUMN workflow_center.wf_cc_record.node_id IS '触发抄送的节点 ID';
COMMENT ON COLUMN workflow_center.wf_cc_record.flow_name IS '流程名称快照';
COMMENT ON COLUMN workflow_center.wf_cc_record.instance_title IS '流程实例标题快照';
COMMENT ON COLUMN workflow_center.wf_cc_record.user_id IS '抄送接收人用户 ID';
COMMENT ON COLUMN workflow_center.wf_cc_record.user_name IS '抄送接收人名称快照';
COMMENT ON COLUMN workflow_center.wf_cc_record.is_read IS '是否已读';
COMMENT ON COLUMN workflow_center.wf_cc_record.read_at IS '标记已读时间';
COMMENT ON COLUMN workflow_center.wf_cc_record.created_at IS '抄送创建时间';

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

COMMENT ON TABLE workflow_center.wf_listener_log IS '工作流事件监听器回调执行日志表';
COMMENT ON COLUMN workflow_center.wf_listener_log.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_listener_log.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_listener_log.event_id IS '监听事件唯一标识';
COMMENT ON COLUMN workflow_center.wf_listener_log.instance_id IS '所属流程实例 ID';
COMMENT ON COLUMN workflow_center.wf_listener_log.node_id IS '触发事件的节点 ID';
COMMENT ON COLUMN workflow_center.wf_listener_log.node_name IS '触发事件的节点名称';
COMMENT ON COLUMN workflow_center.wf_listener_log.event_type IS '监听事件类型（如 NODE_ENTER / NODE_LEAVE / FLOW_END）';
COMMENT ON COLUMN workflow_center.wf_listener_log.target_type IS '回调目标类型（SERVICE / ENDPOINT）';
COMMENT ON COLUMN workflow_center.wf_listener_log.target_service IS '目标内部微服务名';
COMMENT ON COLUMN workflow_center.wf_listener_log.handler_code IS '内部服务监听器处理器编码';
COMMENT ON COLUMN workflow_center.wf_listener_log.endpoint_code IS '外部集成接口编码';
COMMENT ON COLUMN workflow_center.wf_listener_log.exec_mode IS '执行模式（SYNC / ASYNC）';
COMMENT ON COLUMN workflow_center.wf_listener_log.failure_policy IS '失败策略（IGNORE / FAIL_FLOW / RETRY）';
COMMENT ON COLUMN workflow_center.wf_listener_log.status IS '执行结果状态（IN_PROGRESS / SUCCESS / FAILED）';
COMMENT ON COLUMN workflow_center.wf_listener_log.request_payload IS '请求载荷（JSON 文本）';
COMMENT ON COLUMN workflow_center.wf_listener_log.response_payload IS '响应载荷（JSON 文本）';
COMMENT ON COLUMN workflow_center.wf_listener_log.error_message IS '失败错误信息';
COMMENT ON COLUMN workflow_center.wf_listener_log.duration_ms IS '回调执行耗时（毫秒）';
COMMENT ON COLUMN workflow_center.wf_listener_log.retry_count IS '重试次数';
COMMENT ON COLUMN workflow_center.wf_listener_log.created_at IS '日志创建时间';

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

ALTER TABLE integration_center.int_system ADD COLUMN IF NOT EXISTS org_id UUID;
ALTER TABLE integration_center.int_system ADD COLUMN IF NOT EXISTS controlled_write_action BOOLEAN NOT NULL DEFAULT FALSE;

CREATE UNIQUE INDEX IF NOT EXISTS uk_int_system_tenant_code
    ON integration_center.int_system (tenant_id, system_code)
    WHERE deleted = FALSE;

COMMENT ON TABLE integration_center.int_system IS '外部集成系统连接配置表';
COMMENT ON COLUMN integration_center.int_system.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN integration_center.int_system.tenant_id IS '租户 ID';
COMMENT ON COLUMN integration_center.int_system.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN integration_center.int_system.system_code IS '外部系统唯一编码（租户内未删除唯一）';
COMMENT ON COLUMN integration_center.int_system.system_name IS '外部系统名称';
COMMENT ON COLUMN integration_center.int_system.base_url IS '外部系统基础服务地址';
COMMENT ON COLUMN integration_center.int_system.default_protocol IS '默认通信协议（REST / SOAP / GRAPHQL 等）';
COMMENT ON COLUMN integration_center.int_system.auth_type IS '认证方式（NONE / API_KEY / BEARER / BASIC / OAUTH2 等）';
COMMENT ON COLUMN integration_center.int_system.auth_config_enc IS '加密存储的认证配置（JSON 密文）';
COMMENT ON COLUMN integration_center.int_system.timeout_ms IS '默认调用超时时间（毫秒）';
COMMENT ON COLUMN integration_center.int_system.description IS '系统用途描述';
COMMENT ON COLUMN integration_center.int_system.status IS '系统状态（ENABLED / DISABLED）';
COMMENT ON COLUMN integration_center.int_system.controlled_write_action IS '是否默认归属受控外部写动作体系';
COMMENT ON COLUMN integration_center.int_system.created_by IS '创建人用户 ID';
COMMENT ON COLUMN integration_center.int_system.created_at IS '创建时间';
COMMENT ON COLUMN integration_center.int_system.updated_by IS '最后更新人用户 ID';
COMMENT ON COLUMN integration_center.int_system.updated_at IS '最后更新时间';
COMMENT ON COLUMN integration_center.int_system.deleted IS '逻辑删除标记';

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

ALTER TABLE integration_center.int_endpoint ADD COLUMN IF NOT EXISTS org_id UUID;
ALTER TABLE integration_center.int_endpoint ADD COLUMN IF NOT EXISTS controlled_write_action BOOLEAN NOT NULL DEFAULT FALSE;

CREATE UNIQUE INDEX IF NOT EXISTS uk_int_endpoint_tenant_code
    ON integration_center.int_endpoint (tenant_id, endpoint_code)
    WHERE deleted = FALSE;

CREATE INDEX IF NOT EXISTS idx_int_endpoint_system
    ON integration_center.int_endpoint (tenant_id, system_id)
    WHERE deleted = FALSE;

COMMENT ON TABLE integration_center.int_endpoint IS '外部集成接口端点定义表';
COMMENT ON COLUMN integration_center.int_endpoint.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN integration_center.int_endpoint.tenant_id IS '租户 ID';
COMMENT ON COLUMN integration_center.int_endpoint.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN integration_center.int_endpoint.system_id IS '所属外部系统 ID';
COMMENT ON COLUMN integration_center.int_endpoint.endpoint_code IS '接口唯一编码（租户内未删除唯一）';
COMMENT ON COLUMN integration_center.int_endpoint.endpoint_name IS '接口名称';
COMMENT ON COLUMN integration_center.int_endpoint.protocol IS '接口协议类型（REST / SOAP / GRAPHQL 等）';
COMMENT ON COLUMN integration_center.int_endpoint.http_method IS 'HTTP 请求方法（GET / POST / PUT / DELETE 等）';
COMMENT ON COLUMN integration_center.int_endpoint.path IS '相对请求路径';
COMMENT ON COLUMN integration_center.int_endpoint.soap_action IS 'SOAP 协议 SOAPAction 头';
COMMENT ON COLUMN integration_center.int_endpoint.content_type IS '请求 Content-Type';
COMMENT ON COLUMN integration_center.int_endpoint.headers_template IS '请求头参数模板（JSON 文本）';
COMMENT ON COLUMN integration_center.int_endpoint.query_template IS 'URL 查询参数模板（JSON 文本）';
COMMENT ON COLUMN integration_center.int_endpoint.body_template IS '请求体内容模板';
COMMENT ON COLUMN integration_center.int_endpoint.success_rule IS '响应成功判定规则（JSON 文本）';
COMMENT ON COLUMN integration_center.int_endpoint.extract_rules IS '响应字段提取规则（JSON 文本）';
COMMENT ON COLUMN integration_center.int_endpoint.timeout_ms IS '接口级超时时间（毫秒，0 表示沿用系统默认）';
COMMENT ON COLUMN integration_center.int_endpoint.description IS '接口功能描述';
COMMENT ON COLUMN integration_center.int_endpoint.status IS '接口状态（ENABLED / DISABLED）';
COMMENT ON COLUMN integration_center.int_endpoint.controlled_write_action IS '是否受控写动作（需经审批与幂等保护）';
COMMENT ON COLUMN integration_center.int_endpoint.created_by IS '创建人用户 ID';
COMMENT ON COLUMN integration_center.int_endpoint.created_at IS '创建时间';
COMMENT ON COLUMN integration_center.int_endpoint.updated_by IS '最后更新人用户 ID';
COMMENT ON COLUMN integration_center.int_endpoint.updated_at IS '最后更新时间';
COMMENT ON COLUMN integration_center.int_endpoint.deleted IS '逻辑删除标记';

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

ALTER TABLE integration_center.int_invoke_log ADD COLUMN IF NOT EXISTS org_id UUID;
ALTER TABLE integration_center.int_invoke_log ADD COLUMN IF NOT EXISTS sanitized_flag BOOLEAN;
ALTER TABLE integration_center.int_invoke_log ADD COLUMN IF NOT EXISTS has_extra_headers BOOLEAN;

COMMENT ON TABLE integration_center.int_invoke_log IS '外部集成接口调用追踪日志表';
COMMENT ON COLUMN integration_center.int_invoke_log.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN integration_center.int_invoke_log.tenant_id IS '租户 ID';
COMMENT ON COLUMN integration_center.int_invoke_log.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN integration_center.int_invoke_log.system_id IS '所属外部系统 ID';
COMMENT ON COLUMN integration_center.int_invoke_log.system_code IS '外部系统编码快照';
COMMENT ON COLUMN integration_center.int_invoke_log.endpoint_id IS '调用接口 ID';
COMMENT ON COLUMN integration_center.int_invoke_log.endpoint_code IS '调用接口编码快照';
COMMENT ON COLUMN integration_center.int_invoke_log.endpoint_name IS '调用接口名称快照';
COMMENT ON COLUMN integration_center.int_invoke_log.protocol IS '调用协议类型';
COMMENT ON COLUMN integration_center.int_invoke_log.caller_module IS '调用来源模块（DEBUG / AGENT / WORKFLOW / JOB 等）';
COMMENT ON COLUMN integration_center.int_invoke_log.caller_ref_id IS '调用来源业务关联 ID';
COMMENT ON COLUMN integration_center.int_invoke_log.request_url IS '实际请求完整 URL';
COMMENT ON COLUMN integration_center.int_invoke_log.http_method IS '实际 HTTP 方法';
COMMENT ON COLUMN integration_center.int_invoke_log.request_headers IS '脱敏后的请求头（JSON 文本）';
COMMENT ON COLUMN integration_center.int_invoke_log.request_body IS '脱敏后的请求体';
COMMENT ON COLUMN integration_center.int_invoke_log.request_params IS '业务调用入参（JSON 文本）';
COMMENT ON COLUMN integration_center.int_invoke_log.status_code IS '外部接口 HTTP 响应状态码';
COMMENT ON COLUMN integration_center.int_invoke_log.response_body IS '外部接口响应体内容';
COMMENT ON COLUMN integration_center.int_invoke_log.extracted_data IS '按提取规则解析出的结构化数据（JSON 文本）';
COMMENT ON COLUMN integration_center.int_invoke_log.success IS '本次调用是否成功';
COMMENT ON COLUMN integration_center.int_invoke_log.error_message IS '调用失败错误信息';
COMMENT ON COLUMN integration_center.int_invoke_log.duration_ms IS '调用耗时（毫秒）';
COMMENT ON COLUMN integration_center.int_invoke_log.sanitized_flag IS '日志敏感字段是否已完成脱敏处理';
COMMENT ON COLUMN integration_center.int_invoke_log.has_extra_headers IS '调用时是否携带了调用方透传的额外请求头';
COMMENT ON COLUMN integration_center.int_invoke_log.created_by IS '触发人用户 ID';
COMMENT ON COLUMN integration_center.int_invoke_log.created_at IS '调用发生时间';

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

COMMENT ON TABLE agent_runtime.agent_trace_run IS 'Agent 全链路可观测性运行汇总表（Trace Run）';
COMMENT ON COLUMN agent_runtime.agent_trace_run.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN agent_runtime.agent_trace_run.run_id IS '运行批次唯一 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_run.trace_id IS '全链路追踪 Trace ID';
COMMENT ON COLUMN agent_runtime.agent_trace_run.tenant_id IS '租户 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_run.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_run.user_id IS '发起用户 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_run.username IS '发起用户名快照';
COMMENT ON COLUMN agent_runtime.agent_trace_run.session_id IS '关联会话 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_run.source_scene IS '触发来源场景（CHAT / WORKFLOW / EVAL / API）';
COMMENT ON COLUMN agent_runtime.agent_trace_run.agent_app_id IS '关联 Agent 应用 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_run.agent_code IS '关联 Agent 应用编码';
COMMENT ON COLUMN agent_runtime.agent_trace_run.agent_version IS '关联 Agent 应用版本号';
COMMENT ON COLUMN agent_runtime.agent_trace_run.prompt_version IS '关联 Prompt 版本标识';
COMMENT ON COLUMN agent_runtime.agent_trace_run.model_name IS '主模型名称快照';
COMMENT ON COLUMN agent_runtime.agent_trace_run.provider_type IS '模型供应商类型快照';
COMMENT ON COLUMN agent_runtime.agent_trace_run.status IS '运行状态（RUNNING / SUCCESS / FAILED / CANCELLED / WAITING_HITL）';
COMMENT ON COLUMN agent_runtime.agent_trace_run.error_message IS '失败错误信息';
COMMENT ON COLUMN agent_runtime.agent_trace_run.has_error IS '本次链路是否包含异常 Span';
COMMENT ON COLUMN agent_runtime.agent_trace_run.has_hitl IS '本次链路是否触发人工介入（HITL）';
COMMENT ON COLUMN agent_runtime.agent_trace_run.input_preview IS '用户输入摘要预览';
COMMENT ON COLUMN agent_runtime.agent_trace_run.output_preview IS '最终输出摘要预览';
COMMENT ON COLUMN agent_runtime.agent_trace_run.ttft_ms IS '首字延迟 TTFT（毫秒）';
COMMENT ON COLUMN agent_runtime.agent_trace_run.total_duration_ms IS '总执行耗时（毫秒）';
COMMENT ON COLUMN agent_runtime.agent_trace_run.prompt_tokens IS '累计输入 Token 数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.completion_tokens IS '累计输出 Token 数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.cached_tokens IS '累计缓存命中 Token 数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.total_tokens IS '累计总 Token 数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.estimated_cost IS '累计估算费用';
COMMENT ON COLUMN agent_runtime.agent_trace_run.span_count IS '包含的子 Span 总数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.tool_call_count IS '工具调用总次数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.tool_error_count IS '工具调用失败次数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.rag_call_count IS '知识库检索调用次数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.rag_hit_count IS '知识库检索累计命中片段数';
COMMENT ON COLUMN agent_runtime.agent_trace_run.metadata IS '链路扩展元数据（JSONB）';
COMMENT ON COLUMN agent_runtime.agent_trace_run.started_at IS '链路开始时间';
COMMENT ON COLUMN agent_runtime.agent_trace_run.ended_at IS '链路结束时间';
COMMENT ON COLUMN agent_runtime.agent_trace_run.created_at IS '记录创建时间';
COMMENT ON COLUMN agent_runtime.agent_trace_run.updated_at IS '记录更新时间';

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

COMMENT ON TABLE agent_runtime.agent_trace_span IS 'Agent 全链路可观测性层级化 Span 节点明细表';
COMMENT ON COLUMN agent_runtime.agent_trace_span.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.span_id IS 'Span 节点唯一标识';
COMMENT ON COLUMN agent_runtime.agent_trace_span.parent_span_id IS '父级 Span 节点标识（根节点为空）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.run_id IS '所属运行批次 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_span.trace_id IS '全链路追踪 Trace ID';
COMMENT ON COLUMN agent_runtime.agent_trace_span.tenant_id IS '租户 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_span.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN agent_runtime.agent_trace_span.span_type IS 'Span 节点类型（LLM / TOOL / RAG / GUARDRAIL / HITL / GRAPH_NODE 等）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.span_name IS 'Span 节点展示名称';
COMMENT ON COLUMN agent_runtime.agent_trace_span.status IS '节点执行状态（RUNNING / SUCCESS / FAILED / BLOCKED）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.seq_no IS '同 Run 内顺序序号';
COMMENT ON COLUMN agent_runtime.agent_trace_span.started_at IS '节点开始时间';
COMMENT ON COLUMN agent_runtime.agent_trace_span.ended_at IS '节点结束时间';
COMMENT ON COLUMN agent_runtime.agent_trace_span.duration_ms IS '节点执行耗时（毫秒）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.ttft_ms IS '首字延迟 TTFT（毫秒，仅 LLM 节点）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.model_name IS '调用模型名称';
COMMENT ON COLUMN agent_runtime.agent_trace_span.prompt_version IS '使用 Prompt 版本标识';
COMMENT ON COLUMN agent_runtime.agent_trace_span.prompt_tokens IS '输入 Token 数';
COMMENT ON COLUMN agent_runtime.agent_trace_span.completion_tokens IS '输出 Token 数';
COMMENT ON COLUMN agent_runtime.agent_trace_span.cached_tokens IS '缓存命中 Token 数';
COMMENT ON COLUMN agent_runtime.agent_trace_span.total_tokens IS '总 Token 数';
COMMENT ON COLUMN agent_runtime.agent_trace_span.estimated_cost IS '估算费用';
COMMENT ON COLUMN agent_runtime.agent_trace_span.tool_name IS '调用工具名称';
COMMENT ON COLUMN agent_runtime.agent_trace_span.idempotent_hit IS '是否命中工具调用幂等缓存';
COMMENT ON COLUMN agent_runtime.agent_trace_span.rag_hit_count IS '检索命中文档分块数量';
COMMENT ON COLUMN agent_runtime.agent_trace_span.error_code IS '失败错误码';
COMMENT ON COLUMN agent_runtime.agent_trace_span.error_message IS '失败错误信息';
COMMENT ON COLUMN agent_runtime.agent_trace_span.input_payload IS '节点输入载荷快照（JSONB）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.output_payload IS '节点输出载荷快照（JSONB）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.metadata IS '节点扩展元数据（JSONB）';
COMMENT ON COLUMN agent_runtime.agent_trace_span.created_at IS '记录创建时间';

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

COMMENT ON COLUMN system_admin.sys_dict_item.i18n_labels IS '多语言字典项展示标签映射（JSONB，如 {"en-US":"..."}）';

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

COMMENT ON TABLE workflow_center.wf_biz_document_status IS '受控写动作本地业务单据状态回写投影表';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.id IS '主键 ID（UUIDv7）';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.tenant_id IS '租户 ID';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.org_id IS '所属组织机构 ID';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.biz_object_type IS '业务单据对象类型（如 ORDER）';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.biz_object_id IS '业务单据唯一 ID';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.biz_object_version IS '业务单据最新版本号';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.business_status IS '单据当前业务生效状态（如 CONFIRMED_EFFECTIVE）';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.last_instance_id IS '最近一次更新该单据的流程实例 ID';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.last_action_id IS '最近一次生效的受控动作 ID';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.last_action_code IS '最近一次生效的受控动作编码';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.last_external_receipt_id IS '最近一次外部系统业务回执编号';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.payload_snapshot IS '最近一次回写业务载荷快照（JSONB）';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.created_at IS '创建时间';
COMMENT ON COLUMN workflow_center.wf_biz_document_status.updated_at IS '更新时间';

-- 审计概览增强：告警多租户索引、独立策略配置权限与告警/归档分类数据字典
CREATE INDEX IF NOT EXISTS idx_audit_alert_tenant_status_created
    ON audit_center.audit_alert (tenant_id, status, created_at DESC);

INSERT INTO system_admin.sys_permission
    (perm_code, perm_name, perm_type, parent_code, route_path, component, link_type, link_url, icon, visible, status, sort_order)
VALUES
    ('audit:policy:edit', '编辑审计策略', 'BUTTON', 'menu:audit:overview', '', '', 'INTERNAL', '', '', TRUE, 'ACTIVE', 614)
ON CONFLICT (perm_code) DO NOTHING;

UPDATE system_admin.sys_permission
SET i18n_labels = COALESCE(i18n_labels, '{}'::jsonb) || jsonb_build_object('en-US', 'Edit Audit Policy')
WHERE perm_code = 'audit:policy:edit'
  AND NOT (COALESCE(i18n_labels, '{}'::jsonb) ? 'en-US');

INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
SELECT DISTINCT rp.tenant_id, rp.role_code, 'audit:policy:edit'
FROM system_admin.sys_role_permission rp
WHERE rp.perm_code = 'audit:alert:handle'
ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING;

INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000064', 'default', 'audit_alert_type',       '审计告警类型', 'ACTIVE', TRUE, '审计中心实时风控告警规则类型',   'system', 'system'),
    ('60000000-0000-0000-0000-000000000065', 'default', 'audit_archive_category', '审计归档分类', 'ACTIVE', TRUE, '审计日志冷热分离归档数据分类', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000641', 'default', 'audit_alert_type', '工具连续失败',   'TOOL_FAILURE_SPIKE',  'warning', FALSE, 10, 'ACTIVE', '统计窗口内工具或外部能力连续调用失败', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000642', 'default', 'audit_alert_type', 'Token 异常突增', 'TOKEN_SPIKE',         'warning', FALSE, 20, 'ACTIVE', '单会话累计 Token 消耗超出阈值',        'system', 'system'),
    ('61000000-0000-0000-0000-000000000643', 'default', 'audit_alert_type', '安全护栏拦截',   'GUARDRAIL_VIOLATION', 'danger',  FALSE, 30, 'ACTIVE', '安全护栏或越权访问连续触发拦截',       'system', 'system'),
    ('61000000-0000-0000-0000-000000000644', 'default', 'audit_alert_type', '极高危操作意图', 'HIGH_RISK_INTENT',    'danger',  FALSE, 40, 'ACTIVE', '命中极高危操作意图或极高危工具调用',   'system', 'system'),
    ('61000000-0000-0000-0000-000000000645', 'default', 'audit_alert_type', '登录防暴力破解', 'LOGIN_BRUTE_FORCE',   'danger',  FALSE, 50, 'ACTIVE', '同账号或同来源 IP 短时连续登录失败',   'system', 'system'),

    ('61000000-0000-0000-0000-000000000651', 'default', 'audit_archive_category', '数据变更审计',   'DATA_CHANGE', 'primary', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000652', 'default', 'audit_archive_category', 'Agent 审计轨迹', 'AGENT_TRACE', 'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000653', 'default', 'audit_archive_category', '登录审计日志',   'LOGIN_LOG',   'warning', FALSE, 30, 'ACTIVE', '', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

UPDATE system_admin.sys_dict_item AS d
SET i18n_labels = COALESCE(d.i18n_labels, '{}'::jsonb) || jsonb_build_object('en-US', v.en_label)
FROM (VALUES
    ('audit_alert_type',       'TOOL_FAILURE_SPIKE',  'Tool Failure Spike'),
    ('audit_alert_type',       'TOKEN_SPIKE',         'Token Usage Spike'),
    ('audit_alert_type',       'GUARDRAIL_VIOLATION', 'Guardrail Violation'),
    ('audit_alert_type',       'HIGH_RISK_INTENT',    'High-Risk Intent'),
    ('audit_alert_type',       'LOGIN_BRUTE_FORCE',   'Login Brute Force'),
    ('audit_archive_category', 'DATA_CHANGE',         'Data Changes'),
    ('audit_archive_category', 'AGENT_TRACE',         'Agent Traces'),
    ('audit_archive_category', 'LOGIN_LOG',           'Login Logs')
) AS v(dict_code, item_value, en_label)
WHERE d.dict_code = v.dict_code
  AND d.item_value = v.item_value
  AND NOT (COALESCE(d.i18n_labels, '{}'::jsonb) ? 'en-US');

-- 工作流审批节点超时策略与审批任务状态数据字典
INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000066', 'default', 'wf_timeout_action', '工作流超时动作',   'ACTIVE', TRUE, '工作流人工审批节点超时后的自动处理策略', 'system', 'system'),
    ('60000000-0000-0000-0000-000000000067', 'default', 'wf_task_status',    '工作流审批任务状态', 'ACTIVE', TRUE, '工作流人工审批任务生命周期状态',        'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000661', 'default', 'wf_timeout_action', '发送催办站内信', 'REMIND',       'warning', TRUE,  10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000662', 'default', 'wf_timeout_action', '超时自动通过',   'AUTO_APPROVE', 'success', FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000663', 'default', 'wf_timeout_action', '超时自动驳回',   'AUTO_REJECT',  'danger',  FALSE, 30, 'ACTIVE', '', 'system', 'system'),

    ('61000000-0000-0000-0000-000000000671', 'default', 'wf_task_status', '待处理', 'PENDING',      'warning', FALSE, 10, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000672', 'default', 'wf_task_status', '待轮到', 'WAITING_TURN', 'info',    FALSE, 20, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000673', 'default', 'wf_task_status', '已同意', 'APPROVED',     'success', FALSE, 30, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000674', 'default', 'wf_task_status', '已驳回', 'REJECTED',     'danger',  FALSE, 40, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000675', 'default', 'wf_task_status', '已转办', 'TRANSFERRED',  'primary', FALSE, 50, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000676', 'default', 'wf_task_status', '已作废', 'CANCELLED',    'info',    FALSE, 60, 'ACTIVE', '', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000677', 'default', 'wf_task_status', '已超时', 'EXPIRED',      'danger',  FALSE, 70, 'ACTIVE', '', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

UPDATE system_admin.sys_dict_item AS d
SET i18n_labels = COALESCE(d.i18n_labels, '{}'::jsonb) || jsonb_build_object('en-US', v.en_label)
FROM (VALUES
    ('wf_timeout_action', 'REMIND',       'Send Reminder'),
    ('wf_timeout_action', 'AUTO_APPROVE', 'Auto Approve'),
    ('wf_timeout_action', 'AUTO_REJECT',  'Auto Reject'),
    ('wf_task_status',    'PENDING',      'Pending'),
    ('wf_task_status',    'WAITING_TURN', 'Waiting Turn'),
    ('wf_task_status',    'APPROVED',     'Approved'),
    ('wf_task_status',    'REJECTED',     'Rejected'),
    ('wf_task_status',    'TRANSFERRED',  'Transferred'),
    ('wf_task_status',    'CANCELLED',    'Cancelled'),
    ('wf_task_status',    'EXPIRED',      'Expired')
) AS v(dict_code, item_value, en_label)
WHERE d.dict_code = v.dict_code
  AND d.item_value = v.item_value
  AND NOT (COALESCE(d.i18n_labels, '{}'::jsonb) ? 'en-US');

-- 登录人机验证策略数据字典
INSERT INTO system_admin.sys_dict_type
    (id, tenant_id, dict_code, dict_name, status, system_built_in, remark, created_by, updated_by)
VALUES
    ('60000000-0000-0000-0000-000000000068', 'default', 'auth_captcha_mode', '登录人机验证模式', 'ACTIVE', TRUE, '登录认证人机验证触发策略（每次必验/失败超限触发/关闭）', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO system_admin.sys_dict_item
    (id, tenant_id, dict_code, item_label, item_value, tag_type, is_default, sort_order, status, remark, created_by, updated_by)
VALUES
    ('61000000-0000-0000-0000-000000000681', 'default', 'auth_captcha_mode', '每次登录必验', 'ALWAYS',   'primary', TRUE,  10, 'ACTIVE', '每次账号密码登录均需完成人机滑块验证', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000682', 'default', 'auth_captcha_mode', '失败超限触发', 'ADAPTIVE', 'warning', FALSE, 20, 'ACTIVE', '同账号或同来源 IP 连续失败达到阈值后自动触发人机验证', 'system', 'system'),
    ('61000000-0000-0000-0000-000000000683', 'default', 'auth_captcha_mode', '关闭验证',     'DISABLED', 'info',    FALSE, 30, 'ACTIVE', '关闭登录人机验证（仅建议内网受控或测试环境使用）', 'system', 'system')
ON CONFLICT (id) DO NOTHING;

UPDATE system_admin.sys_dict_item AS d
SET i18n_labels = COALESCE(d.i18n_labels, '{}'::jsonb) || jsonb_build_object('en-US', v.en_label)
FROM (VALUES
    ('auth_captcha_mode', 'ALWAYS',   'Always Required'),
    ('auth_captcha_mode', 'ADAPTIVE', 'Adaptive (After Failures)'),
    ('auth_captcha_mode', 'DISABLED', 'Disabled')
) AS v(dict_code, item_value, en_label)
WHERE d.dict_code = v.dict_code
  AND d.item_value = v.item_value
  AND NOT (COALESCE(d.i18n_labels, '{}'::jsonb) ? 'en-US');

COMMIT;
