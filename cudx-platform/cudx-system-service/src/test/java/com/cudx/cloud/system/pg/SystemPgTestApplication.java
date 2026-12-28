package com.cudx.cloud.system.pg;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * 系统服务 PostgreSQL 集成测试专用精简 Spring Boot 启动配置。
 * <p>
 * 仅加载 PostgreSQL 数据源与 MyBatis-Plus 持久层，排除 Nacos、Redis、Web 与 OpenAPI 等外部依赖，
 * 确保服务与真实持久层协作测试轻量、独立且稳定。
 */
@SpringBootApplication(excludeName = {
        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration",
        "org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration",
        "org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration",
        "org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration",
        "com.alibaba.cloud.nacos.discovery.NacosDiscoveryAutoConfiguration",
        "com.alibaba.cloud.nacos.discovery.NacosDiscoveryClientConfiguration",
        "com.alibaba.cloud.nacos.registry.NacosServiceRegistryAutoConfiguration",
        "com.cudx.cloud.common.config.InternalAuthAutoConfiguration",
        "com.cudx.cloud.common.web.CommonWebAutoConfiguration",
        "com.cudx.cloud.common.web.LoadBalancerHttpServiceCompatAutoConfiguration",
        "com.cudx.cloud.common.openapi.CommonOpenApiAutoConfiguration",
        "com.cudx.cloud.common.config.ServiceClientConfig"
})
@MapperScan("com.cudx.cloud.system.mapper")
public class SystemPgTestApplication {

    /**
     * 注册 PostgreSQL 分页拦截器，保证 {@code selectPage} 真实执行 {@code COUNT(*)} 与分页切片。
     *
     * @return MyBatis-Plus 拦截器链
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        return interceptor;
    }
}
