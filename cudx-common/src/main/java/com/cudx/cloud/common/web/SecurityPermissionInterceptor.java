package com.cudx.cloud.common.web;

import cn.hutool.core.util.IdUtil;
import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 统一身份上下文解析与 {@link RequirePermission} 接口权限强校验拦截器。
 */
public class SecurityPermissionInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        UserContext context = parseUserContext(request);
        UserContextHolder.set(context);
        AuditRequestContext auditContext = parseAuditRequestContext(request);
        AuditRequestContextHolder.set(auditContext);
        if (auditContext.traceId() != null && !auditContext.traceId().isBlank()) {
            MDC.put(CudxTraceIdConverter.MDC_TRACE_ID_KEY, auditContext.traceId());
        }

        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        RequirePermission annotation = handlerMethod.getMethodAnnotation(RequirePermission.class);
        if (annotation == null) {
            annotation = handlerMethod.getBeanType().getAnnotation(RequirePermission.class);
        }
        if (annotation == null) {
            return true;
        }

        if (!context.isAuthenticated()) {
            throw BusinessException.unauthorized("未登录或身份凭证无效，请重新登录");
        }

        String[] required = annotation.value();
        boolean permitted = annotation.mode() == RequirePermission.MatchMode.ALL
                ? context.hasAllPermissions(required)
                : context.hasAnyPermission(required);

        if (!permitted) {
            throw BusinessException.forbidden("权限不足：当前账号缺少所需操作权限");
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContextHolder.clear();
        AuditRequestContextHolder.clear();
        MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
    }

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

    private UserContext parseUserContext(HttpServletRequest request) {
        String userId = request.getHeader(AuthHeaderConstants.HEADER_USER_ID);
        String username = request.getHeader(AuthHeaderConstants.HEADER_USER_NAME);
        String tenantId = request.getHeader(AuthHeaderConstants.HEADER_TENANT_ID);
        if (tenantId == null || tenantId.isBlank()) {
            tenantId = "default";
        }
        Set<String> roles = splitHeader(request.getHeader(AuthHeaderConstants.HEADER_USER_ROLES), true);
        Set<String> permissions = splitHeader(request.getHeader(AuthHeaderConstants.HEADER_USER_PERMISSIONS), false);
        boolean admin = "true".equalsIgnoreCase(request.getHeader(AuthHeaderConstants.HEADER_USER_ADMIN))
                || roles.contains("ADMIN");
        return new UserContext(userId, username, tenantId, roles, permissions, admin);
    }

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
