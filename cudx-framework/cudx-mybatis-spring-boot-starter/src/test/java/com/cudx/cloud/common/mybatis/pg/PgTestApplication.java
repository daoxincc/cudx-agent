package com.cudx.cloud.common.mybatis.pg;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.StringValue;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * PostgreSQL Testcontainers 集成测试专用精简 Spring Boot 启动配置。
 * <p>
 * 复用 {@code CudxMybatisAutoConfiguration} 的全部 TypeHandler、时区初始化与审计拦截器，
 * 并按 MyBatis-Plus 官方顺序挂载 {@link TenantLineInnerInterceptor}（受 {@link TestTenantSwitch} 线程开关控制）
 * 与 {@link PaginationInnerInterceptor}，同时挂载 {@link SqlCaptureTestInterceptor} 以便断言真实下发的 SQL。
 */
@SpringBootApplication(excludeName = {
        "com.cudx.cloud.common.config.InternalAuthAutoConfiguration",
        "com.cudx.cloud.common.web.CommonWebAutoConfiguration",
        "com.cudx.cloud.common.web.LoadBalancerHttpServiceCompatAutoConfiguration",
        "com.cudx.cloud.common.openapi.CommonOpenApiAutoConfiguration",
        "com.cudx.cloud.common.config.ServiceClientConfig"
})
@MapperScan("com.cudx.cloud.common.mybatis.pg")
public class PgTestApplication {

    /**
     * 装配包含多租户行级拦截器与 PostgreSQL 分页插件的 {@link MybatisPlusInterceptor}。
     *
     * @return MyBatis-Plus 拦截器链
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new TenantLineInnerInterceptor(new TenantLineHandler() {
            @Override
            public Expression getTenantId() {
                UserContext ctx = UserContextHolder.get();
                String tenantId = (ctx != null && ctx.tenantId() != null) ? ctx.tenantId() : "__UNASSIGNED__";
                return new StringValue(tenantId);
            }

            @Override
            public String getTenantIdColumn() {
                return "tenant_id";
            }

            @Override
            public boolean ignoreTable(String tableName) {
                if (!TestTenantSwitch.isEnabled()) {
                    return true;
                }
                if (tableName == null) {
                    return true;
                }
                String normalized = tableName.replace("\"", "").toLowerCase();
                return !normalized.endsWith("pg_test_record") && !normalized.endsWith("pg_test_detail");
            }
        }));
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        return interceptor;
    }

    /**
     * 注册测试用 SQL 捕获拦截器。
     *
     * @return SQL 捕获拦截器
     */
    @Bean
    public SqlCaptureTestInterceptor sqlCaptureTestInterceptor() {
        return new SqlCaptureTestInterceptor();
    }
}
