package com.cudx.cloud.runtime.config;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Agent 运行时数据库 Schema 幂等初始化器，启动时补齐会话置顶字段。
 */
@Component
public class RuntimeSchemaInitializer implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    /**
     * 构造运行时数据库 Schema 初始化器。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public RuntimeSchemaInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 应用启动时幂等补齐会话置顶字段，兼容已初始化的本地数据库实例。
     *
     * @param args 启动参数
     */
    @Override
    public void run(ApplicationArguments args) {
        jdbcTemplate.execute("""
                ALTER TABLE agent_runtime.chat_session
                ADD COLUMN IF NOT EXISTS is_pinned BOOLEAN NOT NULL DEFAULT FALSE,
                ADD COLUMN IF NOT EXISTS pinned_at TIMESTAMPTZ
                """);
    }
}
