package com.cudx.cloud.retrieval.pg;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * 知识检索服务 PostgreSQL 集成测试专用精简启动类。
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
@MapperScan("com.cudx.cloud.retrieval.mapper")
public class RetrievalPgTestApplication {

    /**
     * 注册 PostgreSQL 分页拦截器。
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
