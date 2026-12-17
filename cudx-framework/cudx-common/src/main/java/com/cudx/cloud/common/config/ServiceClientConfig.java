package com.cudx.cloud.common.config;

import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.loadbalancer.LoadBalancerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

import java.util.Set;

/**
 * 内部微服务声明式 HTTP 客户端配置。
 * <p>
 * 基于 Spring Boot 4 / Spring Framework 7 官方推荐的 {@code @HttpExchange} + {@code @ImportHttpServices}，
 * 通过 {@link RestClientHttpServiceGroupConfigurer} 按 Nacos 服务名分组，自动挂载客户端负载均衡拦截器与
 * 当前用户上下文透传拦截器（保证跨微服务内部调用时租户、激活组织与五级数据权限不丢失）。
 */
@Configuration
@ImportHttpServices(group = "internal-services", basePackages = "com.cudx.cloud.**.client")
public class ServiceClientConfig {

    /**
     * 为内部微服务 HTTP Service 分组配置 LoadBalancer 拦截器与用户上下文透传拦截器。
     *
     * @param lbProvider Spring Cloud LoadBalancer 拦截器提供者
     * @return RestClient 分组配置器
     */
    @Bean
    public RestClientHttpServiceGroupConfigurer internalServiceConfigurer(
            ObjectProvider<LoadBalancerInterceptor> lbProvider
    ) {
        ClientHttpRequestInterceptor userContextPropagator = (request, body, execution) -> {
            UserContext ctx = UserContextHolder.get();
            if (ctx != null && ctx.isAuthenticated()) {
                propagateUserHeaders(request.getHeaders(), ctx);
            }
            return execution.execute(request, body);
        };
        return groups -> groups
                .filterByName("internal-services")
                .forEachClient((group, builder) -> {
                    builder.requestInterceptor(userContextPropagator);
                    lbProvider.ifAvailable(builder::requestInterceptor);
                });
    }

    /**
     * 将当前线程的已认证 {@link UserContext} 透传到下游内部微服务请求头（不覆盖调用方已显式设置的头）。
     *
     * @param headers 下游 HTTP 请求头
     * @param ctx     当前用户上下文
     */
    private void propagateUserHeaders(HttpHeaders headers, UserContext ctx) {
        putIfAbsent(headers, AuthHeaderConstants.HEADER_USER_ID, ctx.userId());
        putIfAbsent(headers, AuthHeaderConstants.HEADER_USER_NAME, ctx.username());
        putIfAbsent(headers, AuthHeaderConstants.HEADER_TENANT_ID, ctx.tenantId());
        putIfAbsent(headers, AuthHeaderConstants.HEADER_USER_ADMIN, String.valueOf(ctx.admin()));
        putIfAbsent(headers, AuthHeaderConstants.HEADER_USER_ROLES, joinSet(ctx.roles()));
        putIfAbsent(headers, AuthHeaderConstants.HEADER_USER_PERMISSIONS, joinSet(ctx.permissions()));
        putIfAbsent(headers, AuthHeaderConstants.HEADER_ORG_ID, ctx.activeOrgId());
        putIfAbsent(headers, AuthHeaderConstants.HEADER_ORG_CODE, ctx.activeOrgCode());
        if (ctx.dataScope() != null) {
            putIfAbsent(headers, AuthHeaderConstants.HEADER_DATA_SCOPE, ctx.dataScope().name());
        }
        putIfAbsent(headers, AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, joinSet(ctx.allowedOrgIds()));
    }

    /**
     * 仅当目标请求头不存在且值非空白时写入请求头。
     *
     * @param headers HTTP 请求头容器
     * @param name    请求头名称
     * @param value   请求头值
     */
    private void putIfAbsent(HttpHeaders headers, String name, String value) {
        if (value != null && !value.isBlank() && !headers.containsHeader(name)) {
            headers.set(name, value);
        }
    }

    /**
     * 将字符串集合拼接为逗号分隔文本。
     *
     * @param values 字符串集合
     * @return 逗号分隔文本；集合为空时返回空串
     */
    private String joinSet(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        return String.join(",", values);
    }
}
