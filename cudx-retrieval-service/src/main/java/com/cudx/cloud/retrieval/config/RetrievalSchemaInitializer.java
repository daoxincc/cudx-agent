package com.cudx.cloud.retrieval.config;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 检索库表结构自动初始化组件。
 * <p>
 * 在服务启动时幂等创建 {@code retrieval} Schema 及其业务表与混合检索索引，
 * 避免本地已有 PostgreSQL 数据卷因未重新执行 {@code init.sql} 而缺表。
 */
@Component
public class RetrievalSchemaInitializer {

    private final JdbcTemplate jdbcTemplate;

    /**
     * 构造检索库表结构初始化组件。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public RetrievalSchemaInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 幂等初始化 retrieval Schema、表与索引。
     */
    @PostConstruct
    public void initSchema() {
        jdbcTemplate.execute("CREATE SCHEMA IF NOT EXISTS retrieval");
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS retrieval.knowledge_base (
                    id                 UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id          VARCHAR(64)  NOT NULL DEFAULT 'default',
                    user_id            VARCHAR(64)  NOT NULL DEFAULT 'default_user',
                    name               VARCHAR(128) NOT NULL,
                    description        TEXT         NOT NULL DEFAULT '',
                    embedding_model_id UUID,
                    chunk_strategy     VARCHAR(32)  NOT NULL DEFAULT 'RECURSIVE',
                    chunk_delimiter    VARCHAR(64)  NOT NULL DEFAULT '',
                    chunk_size         INT          NOT NULL DEFAULT 800,
                    chunk_overlap      INT          NOT NULL DEFAULT 120,
                    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                )
                """);
        // 兼容已存在的表，幂等补齐切块策略与自定义分隔符列
        jdbcTemplate.execute("""
                ALTER TABLE retrieval.knowledge_base
                ADD COLUMN IF NOT EXISTS chunk_strategy VARCHAR(32) NOT NULL DEFAULT 'RECURSIVE',
                ADD COLUMN IF NOT EXISTS chunk_delimiter VARCHAR(64) NOT NULL DEFAULT ''
                """);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS retrieval.document_file (
                    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    kb_id         UUID,
                    session_id    UUID,
                    file_name     VARCHAR(256) NOT NULL,
                    file_type     VARCHAR(64)  NOT NULL DEFAULT 'txt',
                    file_size     BIGINT       NOT NULL DEFAULT 0,
                    storage_path  VARCHAR(512) NOT NULL DEFAULT '',
                    content_hash  VARCHAR(128) NOT NULL DEFAULT '',
                    parse_status  VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
                    chunk_count   INT          NOT NULL DEFAULT 0,
                    error_message TEXT,
                    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                )
                """);
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_doc_file_kb ON retrieval.document_file(kb_id, created_at DESC)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_doc_file_session ON retrieval.document_file(session_id, created_at DESC)");
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS retrieval.document_chunk (
                    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    kb_id       UUID,
                    doc_id      UUID         NOT NULL,
                    session_id  UUID,
                    chunk_index INT          NOT NULL,
                    content     TEXT         NOT NULL,
                    metadata    JSONB        NOT NULL DEFAULT '{}'::jsonb,
                    embedding   VECTOR,
                    content_tsv TSVECTOR,
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                )
                """);
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_doc_chunk_doc ON retrieval.document_chunk(doc_id, chunk_index ASC)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_doc_chunk_kb ON retrieval.document_chunk(kb_id)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_doc_chunk_tsv ON retrieval.document_chunk USING GIN (content_tsv)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_doc_chunk_trgm ON retrieval.document_chunk USING GIN (content gin_trgm_ops)");

        // 自动清理历史版本遗留的物理外键约束（关联完整性统一由应用层事务保障）
        jdbcTemplate.execute("""
                DO $$
                DECLARE r RECORD;
                BEGIN
                    FOR r IN
                        SELECT conname, conrelid::regclass AS tbl
                        FROM pg_constraint
                        WHERE contype = 'f'
                          AND connamespace = 'retrieval'::regnamespace
                    LOOP
                        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT IF EXISTS %I', r.tbl, r.conname);
                    END LOOP;
                END $$;
                """);
    }
}
