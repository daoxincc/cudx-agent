package com.cudx.cloud.common.web;

import com.cudx.cloud.common.audit.AuditRequestContext;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.InternalAuthSigner;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SecurityPermissionInterceptor} 身份头解析、{@link RequirePermission} 鉴权与线程上下文清理单元测试。
 */
class SecurityPermissionInterceptorTest {

    private final SecurityPermissionInterceptor interceptor = new SecurityPermissionInterceptor();

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        AuditRequestContextHolder.clear();
        MDC.clear();
    }

    @Test
    @DisplayName("完整解析透传身份头与审计头，并在 afterCompletion 中彻底清理上下文")
    void preHandle_parsesHeadersAndCleansUpAfterCompletion() throws Exception {
        UUID orgId = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/demo/open");
        request.addHeader(AuthHeaderConstants.HEADER_USER_ID, "u-100");
        request.addHeader(AuthHeaderConstants.HEADER_USER_NAME, "zhangsan");
        request.addHeader(AuthHeaderConstants.HEADER_TENANT_ID, "tenant-alpha");
        request.addHeader(AuthHeaderConstants.HEADER_USER_ROLES, "dept_manager, auditor");
        request.addHeader(AuthHeaderConstants.HEADER_USER_PERMISSIONS, "sys:user:read, sys:role:read");
        request.addHeader(AuthHeaderConstants.HEADER_USER_ADMIN, "false");
        request.addHeader(AuthHeaderConstants.HEADER_ORG_ID, orgId.toString());
        request.addHeader(AuthHeaderConstants.HEADER_ORG_CODE, "ORG_01");
        request.addHeader(AuthHeaderConstants.HEADER_DATA_SCOPE, "ORG_AND_CHILD");
        request.addHeader(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, orgId.toString());
        request.addHeader("X-Trace-Id", "trace-xyz-001");
        request.addHeader("X-Forwarded-For", "10.0.0.15, 192.168.1.1");

        HandlerMethod handler = handlerOf(DemoController.class, "openEndpoint");
        boolean passed = interceptor.preHandle(request, new MockHttpServletResponse(), handler);

        assertTrue(passed);
        UserContext ctx = UserContextHolder.get();
        assertEquals("u-100", ctx.userId());
        assertEquals("tenant-alpha", ctx.tenantId());
        assertTrue(ctx.roles().contains("DEPT_MANAGER"));
        assertTrue(ctx.roles().contains("AUDITOR"));
        assertEquals(DataScopeType.ORG_AND_CHILD, ctx.effectiveDataScope());
        assertEquals(orgId, ctx.activeOrgUuid());

        AuditRequestContext auditCtx = AuditRequestContextHolder.get();
        assertEquals("trace-xyz-001", auditCtx.traceId());
        assertEquals("10.0.0.15", auditCtx.clientIp());
        assertEquals("trace-xyz-001", MDC.get(CudxTraceIdConverter.MDC_TRACE_ID_KEY));

        interceptor.afterCompletion(request, new MockHttpServletResponse(), handler, null);
        assertNull(UserContextHolder.get());
        assertNull(AuditRequestContextHolder.get());
        assertNull(MDC.get(CudxTraceIdConverter.MDC_TRACE_ID_KEY));
    }

    @Test
    @DisplayName("受保护接口未携带认证身份时返回 401")
    void preHandle_rejectsUnauthenticatedUser() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/demo/any");
        HandlerMethod handler = handlerOf(DemoController.class, "requireAny");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> interceptor.preHandle(request, new MockHttpServletResponse(), handler));
        assertEquals(401, ex.getCode());
    }

    @Test
    @DisplayName("MatchMode.ANY 满足任一权限放行，全部缺失返回 403")
    void preHandle_enforcesAnyPermissionMode() throws Exception {
        HandlerMethod handler = handlerOf(DemoController.class, "requireAny");

        MockHttpServletRequest allowedReq = authenticatedRequest("sys:user:write");
        assertTrue(interceptor.preHandle(allowedReq, new MockHttpServletResponse(), handler));

        MockHttpServletRequest deniedReq = authenticatedRequest("sys:other:read");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> interceptor.preHandle(deniedReq, new MockHttpServletResponse(), handler));
        assertEquals(403, ex.getCode());
    }

    @Test
    @DisplayName("MatchMode.ALL 必须同时满足全部权限，缺一项即返回 403")
    void preHandle_enforcesAllPermissionMode() throws Exception {
        HandlerMethod handler = handlerOf(DemoController.class, "requireAll");

        MockHttpServletRequest partialReq = authenticatedRequest("sys:user:read");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> interceptor.preHandle(partialReq, new MockHttpServletResponse(), handler));
        assertEquals(403, ex.getCode());

        MockHttpServletRequest fullReq = authenticatedRequest("sys:user:read,sys:user:export");
        assertTrue(interceptor.preHandle(fullReq, new MockHttpServletResponse(), handler));
    }

    @Test
    @DisplayName("方法无注解时回退检查类级别 @RequirePermission 注解")
    void preHandle_fallsBackToClassLevelAnnotation() throws Exception {
        HandlerMethod handler = handlerOf(ClassProtectedController.class, "inheritedEndpoint");

        MockHttpServletRequest deniedReq = authenticatedRequest("sys:other:read");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> interceptor.preHandle(deniedReq, new MockHttpServletResponse(), handler));
        assertEquals(403, ex.getCode());

        MockHttpServletRequest allowedReq = authenticatedRequest("audit:log:read");
        assertTrue(interceptor.preHandle(allowedReq, new MockHttpServletResponse(), handler));
    }

    @Test
    @DisplayName("启用内部签名校验后，拒绝无签名或伪造 X-User-Admin 的直连请求，放行合法签名请求")
    void preHandle_enforcesInternalAuthSignature() throws Exception {
        Clock clock = Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
        InternalAuthSigner signer = new InternalAuthSigner(true, "secret-for-interceptor-test", 300L, clock);
        SecurityPermissionInterceptor signedInterceptor = new SecurityPermissionInterceptor(signer);
        HandlerMethod protectedHandler = handlerOf(DemoController.class, "requireAny");

        // 1. 伪造管理员直连请求（无签名）应被降级为未认证并抛出 401
        MockHttpServletRequest spoofedReq = new MockHttpServletRequest("POST", "/api/v1/demo/any");
        spoofedReq.addHeader(AuthHeaderConstants.HEADER_USER_ID, "evil-admin");
        spoofedReq.addHeader(AuthHeaderConstants.HEADER_USER_ADMIN, "true");
        spoofedReq.addHeader(AuthHeaderConstants.HEADER_TENANT_ID, "default");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> signedInterceptor.preHandle(spoofedReq, new MockHttpServletResponse(), protectedHandler));
        assertEquals(401, ex.getCode());
        assertFalse(UserContextHolder.get().isAuthenticated());
        assertNull(UserContextHolder.get().tenantId());

        // 2. 附加合法内部签名后放行
        MockHttpServletRequest validReq = authenticatedRequest("sys:user:read");
        InternalAuthSigner.SignedToken token = signer.sign(validReq::getHeader);
        validReq.addHeader(AuthHeaderConstants.HEADER_INTERNAL_TS, token.timestamp());
        validReq.addHeader(AuthHeaderConstants.HEADER_INTERNAL_SIG, token.signature());

        assertTrue(signedInterceptor.preHandle(validReq, new MockHttpServletResponse(), protectedHandler));
        assertTrue(UserContextHolder.get().isAuthenticated());
        assertEquals("u-1", UserContextHolder.get().userId());
    }

    private MockHttpServletRequest authenticatedRequest(String permissions) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/demo");
        request.addHeader(AuthHeaderConstants.HEADER_USER_ID, "u-1");
        request.addHeader(AuthHeaderConstants.HEADER_USER_NAME, "alice");
        request.addHeader(AuthHeaderConstants.HEADER_TENANT_ID, "default");
        request.addHeader(AuthHeaderConstants.HEADER_USER_PERMISSIONS, permissions);
        return request;
    }

    private HandlerMethod handlerOf(Class<?> controllerClass, String methodName) throws Exception {
        Object instance = controllerClass.getDeclaredConstructor().newInstance();
        Method method = controllerClass.getDeclaredMethod(methodName);
        return new HandlerMethod(instance, method);
    }

    static class DemoController {
        void openEndpoint() {
        }

        @RequirePermission(value = {"sys:user:read", "sys:user:write"}, mode = RequirePermission.MatchMode.ANY)
        void requireAny() {
        }

        @RequirePermission(value = {"sys:user:read", "sys:user:export"}, mode = RequirePermission.MatchMode.ALL)
        void requireAll() {
        }
    }

    @RequirePermission("audit:log:read")
    static class ClassProtectedController {
        void inheritedEndpoint() {
        }
    }
}
