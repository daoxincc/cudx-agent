package com.cudx.cloud.common.config;

import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.i18n.CudxLocaleSupport;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import lombok.extern.slf4j.Slf4j;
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
@Slf4j
@Configuration
@ImportHttpServices(group = "internal-services", basePackages = "com.cudx.cloud.**.client")
public class ServiceClientConfig {

    /**
     * 为内部微服务 HTTP Service 分组配置 LoadBalancer 拦截器、用户与审计上下文透传以及 HMAC 内部签名拦截器。
     *
     * @param lbProvider     Spring Cloud LoadBalancer 拦截器提供者
     * @param signerProvider 内部服务间 HMAC 签名器提供者
     * @return RestClient 分组配置器
     */
    @Bean
    public RestClientHttpServiceGroupConfigurer internalServiceConfigurer(
            ObjectProvider<LoadBalancerInterceptor> lbProvider,
            ObjectProvider<InternalAuthSigner> signerProvider
    ) {
        ClientHttpRequestInterceptor userContextPropagator = (request, body, execution) -> {
            HttpHeaders headers = request.getHeaders();
            UserContext ctx = UserContextHolder.get();
            if (ctx != null && ctx.isAuthenticated()) {
                propagateUserHeaders(headers, ctx);
            }
            AuditRequestContext auditCtx = AuditRequestContextHolder.get();
            if (auditCtx != null) {
                propagateAuditHeaders(headers, auditCtx);
            }
            putIfAbsent(headers, HttpHeaders.ACCEPT_LANGUAGE, CudxLocaleSupport.currentLanguageTag());
            InternalAuthSigner signer = signerProvider.getIfAvailable();
            if (signer != null && signer.isEnabled()) {
                signer.signHeaders(headers);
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
     * 透传分布式链路追踪 ID、会话 ID 与客户端真实 IP 到下游微服务请求头。
     *
     * @param headers  下游 HTTP 请求头
     * @param auditCtx 当前审计请求上下文
     */
    private void propagateAuditHeaders(HttpHeaders headers, AuditRequestContext auditCtx) {
        putIfAbsent(headers, AuthHeaderConstants.HEADER_TRACE_ID, auditCtx.traceId());
        putIfAbsent(headers, AuthHeaderConstants.HEADER_SESSION_ID, auditCtx.sessionId());
        putIfAbsent(headers, AuthHeaderConstants.HEADER_REAL_IP, auditCtx.clientIp());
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
        if (ctx.allowedOrgRef() != null && !ctx.allowedOrgRef().isBlank()) {
            putIfAbsent(headers, AuthHeaderConstants.HEADER_ALLOWED_ORG_REF, ctx.allowedOrgRef().trim());
        } else if (ctx.allowedOrgIds() != null
                && ctx.allowedOrgIds().size() > AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS) {
            // 缺少外置引用且组织数超过内联上限时仅透传当前活动组织，防止触发 HTTP 431
            log.warn("内部调用缺少 refId 且 allowedOrgIds 数量超限（size={}），已跳过内联透传以防 HTTP 431，activeOrgId={}",
                    ctx.allowedOrgIds().size(), ctx.activeOrgId());
            putIfAbsent(headers, AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, ctx.activeOrgId());
        } else {
            putIfAbsent(headers, AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, joinSet(ctx.allowedOrgIds()));
        }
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
