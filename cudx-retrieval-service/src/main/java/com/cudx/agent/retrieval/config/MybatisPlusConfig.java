package com.cudx.agent.retrieval.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.UUID;

/**
 * {@code cudx-retrieval-service} MyBatis-Plus 配置类。
 * <p>
 * 启用 Mapper 自动扫描、PostgreSQL 分页插件以及 {@link UUID} 类型处理器。
 */
@Configuration
@MapperScan("com.cudx.agent.retrieval.**.mapper")
public class MybatisPlusConfig {

    /**
     * 注册 MyBatis-Plus 拦截器（PostgreSQL 分页插件）。
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        return interceptor;
    }

    /**
     * 注册 PostgreSQL 原生 UUID 类型处理器，支持实体类直接使用 {@link UUID} 主键与外键。
     */
    @Bean
    public ConfigurationCustomizer postgresUuidTypeHandlerCustomizer() {
        return configuration -> configuration.getTypeHandlerRegistry().register(UUID.class, new BaseTypeHandler<UUID>() {
            @Override
            public void setNonNullParameter(PreparedStatement ps, int i, UUID parameter, JdbcType jdbcType) throws SQLException {
                ps.setObject(i, parameter, Types.OTHER);
            }

            @Override
            public UUID getNullableResult(ResultSet rs, String columnName) throws SQLException {
                Object value = rs.getObject(columnName);
                return value == null ? null : (value instanceof UUID u ? u : UUID.fromString(value.toString()));
            }

            @Override
            public UUID getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
                Object value = rs.getObject(columnIndex);
                return value == null ? null : (value instanceof UUID u ? u : UUID.fromString(value.toString()));
            }

            @Override
            public UUID getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
                Object value = cs.getObject(columnIndex);
                return value == null ? null : (value instanceof UUID u ? u : UUID.fromString(value.toString()));
            }
        });
    }
}
