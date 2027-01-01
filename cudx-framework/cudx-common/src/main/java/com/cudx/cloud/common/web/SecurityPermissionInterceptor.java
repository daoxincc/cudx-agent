package com.cudx.cloud.common.web;

import cn.hutool.core.util.IdUtil;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.common.security.AllowedOrgRefResolver;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 统一身份上下文解析、服务间内部签名校验与 {@link RequirePermission} 接口权限强校验拦截器。
 */
@Slf4j
public class SecurityPermissionInterceptor implements HandlerInterceptor {

    private final InternalAuthSigner internalAuthSigner;
    private final AllowedOrgRefResolver allowedOrgRefResolver;

    /**
     * 无参构造方法（不启用内部签名校验，供轻量单元测试使用）。
     */
    public SecurityPermissionInterceptor() {
        this(null, null);
    }

    /**
     * 带内部签名校验器的构造方法（兼容既有单元测试）。
     *
     * @param internalAuthSigner 内部服务间 HMAC 签名校验器（可为 {@code null}）
     */
    public SecurityPermissionInterceptor(InternalAuthSigner internalAuthSigner) {
        this(internalAuthSigner, null);
    }

    /**
     * 完整构造方法（供生产与微服务自动装配使用，支持大组织集合外置引用透明展开）。
     *
     * @param internalAuthSigner    内部服务间 HMAC 签名校验器（可为 {@code null}）
     * @param allowedOrgRefResolver 大组织集合外置引用解析器（可为 {@code null}）
     */
    public SecurityPermissionInterceptor(
            InternalAuthSigner internalAuthSigner,
            AllowedOrgRefResolver allowedOrgRefResolver) {
        this.internalAuthSigner = internalAuthSigner;
        this.allowedOrgRefResolver = allowedOrgRefResolver;
    }

    /**
     * 请求前置拦截：解析用户身份与审计上下文、注入 MDC TraceId，并执行 {@link RequirePermission} 权限校验。
     *
     * @param request  HTTP 请求对象
     * @param response HTTP 响应对象
     * @param handler  目标处理器
     * @return 校验通过返回 {@code true}
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        UserContext context = parseUserContext(request);
        // preHandle 抛出异常时框架不会回调本拦截器的 afterCompletion，先鉴权再绑定线程。
        if (handler instanceof HandlerMethod handlerMethod) {
            checkPermission(context, handlerMethod);
        }
        AuditRequestContext auditContext = parseAuditRequestContext(request);
        UserContextHolder.set(context);
        AuditRequestContextHolder.set(auditContext);
        if (auditContext.traceId() != null && !auditContext.traceId().isBlank()) {
            MDC.put(CudxTraceIdConverter.MDC_TRACE_ID_KEY, auditContext.traceId());
        }
        return true;
    }

    /**
     * 检查方法或控制器声明的权限，拒绝请求时不写入线程上下文。
     *
     * @param context 当前请求解析出的用户身份
     * @param handlerMethod 目标控制器方法
     */
    private void checkPermission(UserContext context, HandlerMethod handlerMethod) {
        RequirePermission annotation = handlerMethod.getMethodAnnotation(RequirePermission.class);
        if (annotation == null) {
            annotation = handlerMethod.getBeanType().getAnnotation(RequirePermission.class);
        }
        if (annotation == null) {
            return;
        }

        if (!context.isAuthenticated()) {
            // 未登录或身份凭证无效，请重新登录
            throw BusinessException.of(CommonErrorCode.AUTH_UNAUTHENTICATED);
        }

        String[] required = annotation.value();
        boolean permitted = annotation.mode() == RequirePermission.MatchMode.ALL
                ? context.hasAllPermissions(required)
                : context.hasAnyPermission(required);

        if (!permitted) {
            // 权限不足：当前账号缺少所需操作权限
            throw BusinessException.of(CommonErrorCode.AUTH_PERMISSION_DENIED);
        }
    }

    /**
     * 请求完成后清理线程本地的用户上下文、审计上下文及 MDC 中的 TraceId。
     *
     * @param request  HTTP 请求对象
     * @param response HTTP 响应对象
     * @param handler  目标处理器
     * @param ex       请求处理过程中抛出的异常（可为 {@code null}）
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContextHolder.clear();
        AuditRequestContextHolder.clear();
        MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
    }

    /**
     * 从 HTTP 请求头中解析 TraceId、会话 ID、客户端真实 IP 与请求路径，构建审计请求上下文。
     *
     * @param request HTTP 请求对象
     * @return 审计请求上下文
     */
    private AuditRequestContext parseAuditRequestContext(HttpServletRequest request) {
        String traceId = request.getHeader("X-Trace-Id");
        if (traceId == null || traceId.isBlank()) {
            traceId = IdUtil.getSnowflakeNextIdStr();
        } else {
            traceId = traceId.trim();
        }
        String sessionId = request.getHeader("X-Session-Id");
        String clientIp = request.getHeader("X-Real-IP");
        if (clientIp == null || clientIp.isBlank()) {
            String forwardedFor = request.getHeader("X-Forwarded-For");
            if (forwardedFor != null && !forwardedFor.isBlank()) {
                int comma = forwardedFor.indexOf(',');
                clientIp = (comma > 0 ? forwardedFor.substring(0, comma) : forwardedFor).trim();
            } else {
                clientIp = request.getRemoteAddr();
            }
        } else {
            clientIp = clientIp.trim();
        }
        String uri = request.getRequestURI();
        return new AuditRequestContext(traceId, clientIp, uri, sessionId);
    }

    /**
     * 从网关或可信内部微服务透传的身份与权限请求头中解析构建当前用户上下文。
     * <p>
     * 当启用了 {@link InternalAuthSigner} 且请求携带身份头时，必须通过 HMAC-SHA256 签名与防重放时间窗校验，
     * 否则拒绝信任全部伪造身份头并返回匿名未认证上下文。
     *
     * @param request HTTP 请求对象
     * @return 用户上下文对象
     */
    private UserContext parseUserContext(HttpServletRequest request) {
        // 校验网关/内部服务透传的身份头 HMAC 签名与时间窗，防绕过网关伪造身份
        if (internalAuthSigner != null
                && internalAuthSigner.isEnabled()
                && internalAuthSigner.hasAnyIdentityHeader(request::getHeader)) {
            if (!internalAuthSigner.verify(request::getHeader)) {
                log.warn("拒绝伪造或已过期的内部身份请求头：method={}，uri={}，remoteAddr={}",
                        request.getMethod(), request.getRequestURI(), request.getRemoteAddr());
                return new UserContext(null, null, null, Set.of(), Set.of(), false,
                        null, null, DataScopeType.SELF, Set.of());
            }
        }
        String userId = trimToNull(request.getHeader(AuthHeaderConstants.HEADER_USER_ID));
        String username = trimToNull(request.getHeader(AuthHeaderConstants.HEADER_USER_NAME));
        String tenantId = trimToNull(request.getHeader(AuthHeaderConstants.HEADER_TENANT_ID));
        if (tenantId == null && userId != null) {
            tenantId = TenantConstants.DEFAULT_TENANT;
        }
        Set<String> roles = splitHeader(request.getHeader(AuthHeaderConstants.HEADER_USER_ROLES), true);
        Set<String> permissions = splitHeader(request.getHeader(AuthHeaderConstants.HEADER_USER_PERMISSIONS), false);
        boolean admin = "true".equalsIgnoreCase(request.getHeader(AuthHeaderConstants.HEADER_USER_ADMIN));
        String activeOrgId = trimToNull(request.getHeader(AuthHeaderConstants.HEADER_ORG_ID));
        String activeOrgCode = trimToNull(request.getHeader(AuthHeaderConstants.HEADER_ORG_CODE));
        String rawDataScope = request.getHeader(AuthHeaderConstants.HEADER_DATA_SCOPE);
        DataScopeType dataScope = (rawDataScope == null || rawDataScope.isBlank())
                ? (admin ? DataScopeType.ALL : DataScopeType.SELF)
                : DataScopeType.fromString(rawDataScope);
        Set<String> allowedOrgIds = splitHeader(request.getHeader(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS), false);
        String allowedOrgRef = trimToNull(request.getHeader(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF));
        // 大组织集合外置引用按需展开：当请求头未内联组织列表但携带引用键时回源解析
        if (allowedOrgIds.isEmpty() && allowedOrgRef != null && allowedOrgRefResolver != null) {
            Set<String> expanded = allowedOrgRefResolver.resolve(tenantId, allowedOrgRef);
            if (expanded != null && !expanded.isEmpty()) {
                allowedOrgIds = Set.copyOf(expanded);
            }
        }
        return new UserContext(
                userId, username, tenantId, roles, permissions, admin,
                activeOrgId, activeOrgCode, dataScope, allowedOrgIds, allowedOrgRef);
    }

    /**
     * 去除字符串首尾空白，为空或全空白时返回 {@code null}。
     *
     * @param value 原始字符串
     * @return 去空白后的字符串或 {@code null}
     */
    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    /**
     * 将逗号分隔的请求头值拆分为不可变集合。
     *
     * @param header    原始请求头字符串
     * @param uppercase 是否转为全大写
     * @return 去空白后的不可变集合
     */
    private Set<String> splitHeader(String header, boolean uppercase) {
        Set<String> set = new LinkedHashSet<>();
        if (header != null && !header.isBlank()) {
            for (String token : header.split(",")) {
                if (!token.isBlank()) {
                    String trimmed = token.trim();
                    set.add(uppercase ? trimmed.toUpperCase(Locale.ROOT) : trimmed);
                }
            }
        }
        return Set.copyOf(set);
    }
}
