package com.cudx.cloud.audit.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 审计中心数据库 Schema 幂等初始化器（严格无物理外键，Append-Only 审计表设计）。
 */
@Slf4j
@Component
@Order(1)
public class AuditSchemaInitializer implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    /**
     * 构造审计中心数据库 Schema 初始化器。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public AuditSchemaInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 应用启动时幂等创建审计中心 Schema、表结构与索引。
     *
     * @param args 应用启动参数
     */
    @Override
    public void run(ApplicationArguments args) {
        jdbcTemplate.execute("CREATE SCHEMA IF NOT EXISTS audit_center");

        // 1. 数据变更审计表（Append-Only + 哈希链）
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS audit_center.audit_data_change (
                    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    seq_no          BIGSERIAL UNIQUE NOT NULL,
                    tenant_id       VARCHAR(64) NOT NULL DEFAULT 'default',
                    biz_module      VARCHAR(64) NOT NULL,
                    biz_table       VARCHAR(128) NOT NULL,
                    biz_id          VARCHAR(128),
                    action          VARCHAR(32) NOT NULL,
                    actor_type      VARCHAR(32) NOT NULL DEFAULT 'USER',
                    actor_id        VARCHAR(128),
                    actor_name      VARCHAR(128),
                    actor_role      VARCHAR(256),
                    trace_id        VARCHAR(128),
                    session_id      VARCHAR(128),
                    client_ip       VARCHAR(64),
                    request_uri     VARCHAR(512),
                    before_data     TEXT,
                    after_data      TEXT,
                    changed_fields  TEXT,
                    reason          VARCHAR(512),
                    ticket_no       VARCHAR(128),
                    prev_hash       VARCHAR(64) NOT NULL,
                    record_hash     VARCHAR(64) NOT NULL,
                    archived        BOOLEAN NOT NULL DEFAULT FALSE,
                    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
                )
                """);
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_dc_created ON audit_center.audit_data_change(created_at DESC)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_dc_trace ON audit_center.audit_data_change(trace_id)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_dc_biz ON audit_center.audit_data_change(biz_module, biz_table, biz_id)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_dc_actor ON audit_center.audit_data_change(actor_type, actor_name)");

        // 2. Agent 专属全链路审计表（Append-Only + 哈希链）
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS audit_center.audit_agent_trace (
                    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    seq_no           BIGSERIAL UNIQUE NOT NULL,
                    tenant_id        VARCHAR(64) NOT NULL DEFAULT 'default',
                    session_id       VARCHAR(128),
                    turn_id          VARCHAR(128),
                    step_id          VARCHAR(128),
                    step_type        VARCHAR(64) NOT NULL,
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
                    risk_level       VARCHAR(32) NOT NULL DEFAULT 'LOW',
                    model_name       VARCHAR(128),
                    prompt_version   VARCHAR(64),
                    model_params     TEXT,
                    input_tokens     INTEGER DEFAULT 0,
                    output_tokens    INTEGER DEFAULT 0,
                    total_tokens     INTEGER DEFAULT 0,
                    estimated_cost   NUMERIC(12, 6) DEFAULT 0,
                    latency_ms       BIGINT DEFAULT 0,
                    status           VARCHAR(32) NOT NULL DEFAULT 'SUCCESS',
                    error_message    TEXT,
                    approval_status  VARCHAR(32),
                    approver_id      VARCHAR(128),
                    approver_name    VARCHAR(128),
                    approval_comment TEXT,
                    guardrail_type   VARCHAR(64),
                    blocked          BOOLEAN NOT NULL DEFAULT FALSE,
                    guardrail_detail TEXT,
                    input_summary    TEXT,
                    output_summary   TEXT,
                    prev_hash        VARCHAR(64) NOT NULL,
                    record_hash      VARCHAR(64) NOT NULL,
                    archived         BOOLEAN NOT NULL DEFAULT FALSE,
                    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
                )
                """);
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_at_created ON audit_center.audit_agent_trace(created_at DESC)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_at_trace ON audit_center.audit_agent_trace(trace_id)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_at_session ON audit_center.audit_agent_trace(session_id, turn_id)");
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_at_step_risk ON audit_center.audit_agent_trace(step_type, risk_level, blocked)");

        // 3. 审计实时异常告警表
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS audit_center.audit_alert (
                    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id       VARCHAR(64) NOT NULL DEFAULT 'default',
                    alert_type      VARCHAR(64) NOT NULL,
                    severity        VARCHAR(32) NOT NULL DEFAULT 'HIGH',
                    title           VARCHAR(256) NOT NULL,
                    detail          TEXT,
                    trace_id        VARCHAR(128),
                    session_id      VARCHAR(128),
                    actor_name      VARCHAR(128),
                    status          VARCHAR(32) NOT NULL DEFAULT 'OPEN',
                    handled_by      VARCHAR(128),
                    handled_comment VARCHAR(512),
                    handled_at      TIMESTAMPTZ,
                    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
                )
                """);
        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_audit_alert_status ON audit_center.audit_alert(status, created_at DESC)");

        // 4. 冷热分离归档记录表
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS audit_center.audit_archive_log (
                    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    audit_type      VARCHAR(64) NOT NULL,
                    cutoff_time     TIMESTAMPTZ NOT NULL,
                    record_count    BIGINT NOT NULL DEFAULT 0,
                    archive_path    VARCHAR(512),
                    file_sha256     VARCHAR(64),
                    triggered_by    VARCHAR(128) NOT NULL DEFAULT 'system',
                    status          VARCHAR(32) NOT NULL DEFAULT 'SUCCESS',
                    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
                )
                """);

        log.info("Audit center schema initialized successfully");
    }
}
