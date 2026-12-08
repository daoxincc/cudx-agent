-- Enable required PostgreSQL extensions
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- Logical schema isolation for microservices
CREATE SCHEMA IF NOT EXISTS agent_runtime;
CREATE SCHEMA IF NOT EXISTS platform_admin;
CREATE SCHEMA IF NOT EXISTS mcp_hub;
CREATE SCHEMA IF NOT EXISTS retrieval;

-- =====================================================================
-- 1. platform_admin schema (Models, Skills, Prompts)
-- =====================================================================
CREATE TABLE IF NOT EXISTS platform_admin.model_provider (
    id                UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    name              VARCHAR(128) NOT NULL,
    provider_type     VARCHAR(32)  NOT NULL, -- OPENAI_COMPATIBLE / OLLAMA
    base_url          VARCHAR(512) NOT NULL,
    api_key           VARCHAR(512),
    extra_headers     JSONB        NOT NULL DEFAULT '{}'::jsonb,
    enabled           BOOLEAN      NOT NULL DEFAULT TRUE,
    health_status     VARCHAR(32)  NOT NULL DEFAULT 'UNKNOWN',
    last_checked_at   TIMESTAMPTZ,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS platform_admin.model_definition (
    id                    UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id             VARCHAR(64)  NOT NULL DEFAULT 'default',
    provider_id           UUID         NOT NULL REFERENCES platform_admin.model_provider(id) ON DELETE CASCADE,
    model_name            VARCHAR(128) NOT NULL,
    display_name          VARCHAR(128) NOT NULL,
    model_type            VARCHAR(32)  NOT NULL DEFAULT 'CHAT', -- CHAT / EMBEDDING / RERANK
    supports_tool_calling BOOLEAN      NOT NULL DEFAULT TRUE,
    supports_thinking     BOOLEAN      NOT NULL DEFAULT FALSE,
    context_window        INT          NOT NULL DEFAULT 32768,
    default_params        JSONB        NOT NULL DEFAULT '{}'::jsonb,
    is_default            BOOLEAN      NOT NULL DEFAULT FALSE,
    enabled               BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_model_def_provider ON platform_admin.model_definition(provider_id);

-- =====================================================================
-- 2. agent_runtime schema (Sessions, Messages, Checkpoints, Memories)
-- =====================================================================
CREATE TABLE IF NOT EXISTS agent_runtime.chat_session (
    id                   UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id            VARCHAR(64)  NOT NULL DEFAULT 'default',
    user_id              VARCHAR(64)  NOT NULL DEFAULT 'default_user',
    title                VARCHAR(256) NOT NULL DEFAULT '新对话',
    model_definition_id  UUID,
    enabled_mcp_ids      JSONB        NOT NULL DEFAULT '[]'::jsonb,
    enabled_skill_names  JSONB        NOT NULL DEFAULT '[]'::jsonb,
    web_search_enabled   BOOLEAN      NOT NULL DEFAULT FALSE,
    knowledge_base_ids   JSONB        NOT NULL DEFAULT '[]'::jsonb,
    rolling_summary      TEXT,
    summary_until_msg_id UUID,
    is_pinned            BOOLEAN      NOT NULL DEFAULT FALSE,
    pinned_at            TIMESTAMPTZ,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_chat_session_user
    ON agent_runtime.chat_session(tenant_id, user_id, is_pinned DESC, pinned_at DESC NULLS LAST, updated_at DESC);

CREATE TABLE IF NOT EXISTS agent_runtime.chat_message (
    id               UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    session_id       UUID         NOT NULL REFERENCES agent_runtime.chat_session(id) ON DELETE CASCADE,
    role             VARCHAR(32)  NOT NULL, -- USER / ASSISTANT / TOOL / SYSTEM
    content          TEXT         NOT NULL DEFAULT '',
    thinking_content TEXT,
    thought_steps    JSONB        NOT NULL DEFAULT '[]'::jsonb,
    citations        JSONB        NOT NULL DEFAULT '[]'::jsonb,
    attachments      JSONB        NOT NULL DEFAULT '[]'::jsonb,
    token_usage      JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status           VARCHAR(32)  NOT NULL DEFAULT 'DONE', -- STREAMING / DONE / CANCELLED / ERROR
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_chat_message_session ON agent_runtime.chat_message(session_id, created_at ASC);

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

CREATE TABLE IF NOT EXISTS agent_runtime.long_term_memory (
    id                UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    user_id           VARCHAR(64)  NOT NULL DEFAULT 'default_user',
    agent_id          VARCHAR(64)  NOT NULL DEFAULT 'default_agent',
    scope             VARCHAR(32)  NOT NULL DEFAULT 'USER', -- USER / WORKSPACE / SESSION
    category          VARCHAR(32)  NOT NULL DEFAULT 'FACT', -- PROFILE / FACT / EPISODIC
    content           TEXT         NOT NULL,
    embedding         VECTOR,
    importance        REAL         NOT NULL DEFAULT 0.5,
    source_session_id UUID,
    access_count      INT          NOT NULL DEFAULT 0,
    last_accessed_at  TIMESTAMPTZ,
    expires_at        TIMESTAMPTZ,
    status            VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ltm_user_status ON agent_runtime.long_term_memory(tenant_id, user_id, status);

-- =====================================================================
-- 3. retrieval schema (Knowledge Bases, Documents, Hybrid RAG Chunks)
-- =====================================================================
CREATE TABLE IF NOT EXISTS retrieval.knowledge_base (
    id                 UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id          VARCHAR(64)  NOT NULL DEFAULT 'default',
    user_id            VARCHAR(64)  NOT NULL DEFAULT 'default_user',
    name               VARCHAR(128) NOT NULL,
    description        TEXT         NOT NULL DEFAULT '',
    embedding_model_id UUID,
    chunk_size         INT          NOT NULL DEFAULT 800,
    chunk_overlap      INT          NOT NULL DEFAULT 120,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS retrieval.document_file (
    id            UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    kb_id         UUID         REFERENCES retrieval.knowledge_base(id) ON DELETE CASCADE,
    session_id    UUID, -- 临时对话附件关联会话 ID（全局知识库文档为空）
    file_name     VARCHAR(256) NOT NULL,
    file_type     VARCHAR(64)  NOT NULL DEFAULT 'txt',
    file_size     BIGINT       NOT NULL DEFAULT 0,
    storage_path  VARCHAR(512) NOT NULL DEFAULT '',
    content_hash  VARCHAR(128) NOT NULL DEFAULT '',
    parse_status  VARCHAR(32)  NOT NULL DEFAULT 'PENDING', -- PENDING / PARSING / READY / FAILED
    chunk_count   INT          NOT NULL DEFAULT 0,
    error_message TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_doc_file_kb ON retrieval.document_file(kb_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_doc_file_session ON retrieval.document_file(session_id, created_at DESC);

CREATE TABLE IF NOT EXISTS retrieval.document_chunk (
    id          UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    kb_id       UUID         REFERENCES retrieval.knowledge_base(id) ON DELETE CASCADE,
    doc_id      UUID         NOT NULL REFERENCES retrieval.document_file(id) ON DELETE CASCADE,
    session_id  UUID,
    chunk_index INT          NOT NULL,
    content     TEXT         NOT NULL,
    metadata    JSONB        NOT NULL DEFAULT '{}'::jsonb,
    embedding   VECTOR,
    content_tsv TSVECTOR,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_doc_chunk_doc ON retrieval.document_chunk(doc_id, chunk_index ASC);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_kb ON retrieval.document_chunk(kb_id);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_tsv ON retrieval.document_chunk USING GIN (content_tsv);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_trgm ON retrieval.document_chunk USING GIN (content gin_trgm_ops);

-- Seed default Ollama local provider so out-of-the-box testing works easily
INSERT INTO platform_admin.model_provider (id, name, provider_type, base_url, enabled, health_status)
VALUES ('11111111-1111-1111-1111-111111111111', 'Local Ollama', 'OLLAMA', 'http://localhost:11434', TRUE, 'UNKNOWN')
ON CONFLICT (id) DO NOTHING;

INSERT INTO platform_admin.model_definition (id, provider_id, model_name, display_name, model_type, supports_tool_calling, is_default, enabled)
VALUES ('22222222-2222-2222-2222-222222222222', '11111111-1111-1111-1111-111111111111', 'qwen2.5:7b', 'Qwen 2.5 7B (Ollama)', 'CHAT', TRUE, TRUE, TRUE)
ON CONFLICT (id) DO NOTHING;
