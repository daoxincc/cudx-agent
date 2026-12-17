package com.cudx.cloud.workflow.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 工作流业务监听器日志表幂等初始化器。
 */
@Slf4j
@Component
public class WorkflowListenerSchemaInitializer implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    public WorkflowListenerSchemaInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("""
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
                    )
                    """);
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_wf_listener_log_instance
                        ON workflow_center.wf_listener_log (tenant_id, instance_id, created_at DESC)
                    """);
        } catch (Exception ex) {
            log.warn("Failed to auto-initialize wf_listener_log table: {}", ex.getMessage());
        }
    }
}
