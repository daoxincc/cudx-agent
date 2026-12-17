package com.cudx.cloud.integration.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 外部接口集成中心 Schema、核心数据表与系统管理菜单权限幂等初始化器。
 * <p>
 * 服务首次启动时自动确保 {@code integration_center} 及其 3 张业务表与系统管理下菜单权限就绪。
 */
@Slf4j
@Component
public class IntegrationSchemaInitializer implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    public IntegrationSchemaInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE SCHEMA IF NOT EXISTS integration_center");
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS integration_center.int_system (
                        id UUID PRIMARY KEY,
                        tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
                        system_code VARCHAR(64) NOT NULL,
                        system_name VARCHAR(128) NOT NULL,
                        base_url VARCHAR(512) NOT NULL,
                        default_protocol VARCHAR(32) NOT NULL DEFAULT 'REST',
                        auth_type VARCHAR(32) NOT NULL DEFAULT 'NONE',
                        auth_config_enc TEXT NOT NULL DEFAULT '',
                        timeout_ms INT NOT NULL DEFAULT 15000,
                        description VARCHAR(512) NOT NULL DEFAULT '',
                        status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
                        created_by VARCHAR(64) NOT NULL DEFAULT 'system',
                        created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                        updated_by VARCHAR(64) NOT NULL DEFAULT 'system',
                        updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                        deleted BOOLEAN NOT NULL DEFAULT FALSE
                    )
                    """);
            jdbcTemplate.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS uk_int_system_tenant_code
                        ON integration_center.int_system (tenant_id, system_code)
                        WHERE deleted = FALSE
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS integration_center.int_endpoint (
                        id UUID PRIMARY KEY,
                        tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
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
                        created_by VARCHAR(64) NOT NULL DEFAULT 'system',
                        created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                        updated_by VARCHAR(64) NOT NULL DEFAULT 'system',
                        updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                        deleted BOOLEAN NOT NULL DEFAULT FALSE
                    )
                    """);
            jdbcTemplate.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS uk_int_endpoint_tenant_code
                        ON integration_center.int_endpoint (tenant_id, endpoint_code)
                        WHERE deleted = FALSE
                    """);
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_int_endpoint_system
                        ON integration_center.int_endpoint (tenant_id, system_id)
                        WHERE deleted = FALSE
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS integration_center.int_invoke_log (
                        id UUID PRIMARY KEY,
                        tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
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
                        created_by VARCHAR(64) NOT NULL DEFAULT 'system',
                        created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                    )
                    """);
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_int_invoke_log_tenant_time
                        ON integration_center.int_invoke_log (tenant_id, created_at DESC)
                    """);
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_int_invoke_log_endpoint
                        ON integration_center.int_invoke_log (tenant_id, endpoint_code, created_at DESC)
                    """);
            initSystemMenus();
            log.info("Integration center schema and menus initialized successfully");
        } catch (Exception ex) {
            log.warn("Failed to auto-initialize integration_center schema: {}", ex.getMessage(), ex);
        }
    }

    private void initSystemMenus() {
        try {
            jdbcTemplate.execute("""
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
                    ON CONFLICT (perm_code) DO UPDATE SET
                        parent_code = EXCLUDED.parent_code,
                        route_path = EXCLUDED.route_path,
                        sort_order = EXCLUDED.sort_order
                    """);
            jdbcTemplate.execute("""
                    INSERT INTO system_admin.sys_role_permission (tenant_id, role_code, perm_code)
                    SELECT 'default', 'ADMIN', perm_code
                    FROM system_admin.sys_permission
                    WHERE perm_code = 'menu:integration' OR perm_code LIKE 'menu:system:integration%' OR perm_code LIKE 'integration:%'
                    ON CONFLICT (tenant_id, role_code, perm_code) DO NOTHING
                    """);
        } catch (Exception ex) {
            log.warn("Skipped integration menu seed (system_admin schema may not be initialized yet): {}", ex.getMessage());
        }
    }
}
