package com.cudx.cloud.common.security;

import com.cudx.cloud.common.web.SecurityPermissionInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 动态数据权限缓存键规范、不可变内容寻址引用缓存、大组织树 JWT 防膨胀与拦截器透明展开单元测试。
 */
class AuthScopeCacheAndRefResolverTest {

    private static final String TEST_SECRET = "unit-test-auth-scope-ref-secret-2026-strong";

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("内容寻址引用 ID 对输入顺序与重复元素保持幂等，且 Redis Key 符合统一规范")
    void computeOrgSetRef_isOrderIndependentAndNormalized() {
        String id1 = UUID.randomUUID().toString();
        String id2 = UUID.randomUUID().toString();
        String id3 = UUID.randomUUID().toString();

        String refA = AuthScopeCacheConstants.computeOrgSetRef(List.of(id1, id2, id3, id1));
        String refB = AuthScopeCacheConstants.computeOrgSetRef(List.of(id3, id1, id2));
        String refC = AuthScopeCacheConstants.computeOrgSetRef(List.of(id1, id2));

        assertEquals(24, refA.length());
        assertEquals(refA, refB);
        assertNotEquals(refA, refC);
        assertEquals("cudx:system:authver:tenant-1:tenant", AuthScopeCacheConstants.tenantVersionKey("tenant-1"));
        assertEquals("cudx:system:authver:tenant-1:u-1", AuthScopeCacheConstants.userVersionKey("tenant-1", "u-1"));
        assertEquals("cudx:system:authctx:tenant-1:u-1:none", AuthScopeCacheConstants.snapshotKey("tenant-1", "u-1", ""));
        assertEquals("cudx:system:orgset:tenant-1:" + refA, AuthScopeCacheConstants.orgSetKey("tenant-1", refA));
    }

    @Test
    @DisplayName("不可变本地缓存解析器命中后不再回源，且空结果不污染缓存")
    void cachingResolver_cachesNonEmptyAndSkipsEmpty() {
        AtomicInteger calls = new AtomicInteger();
        Set<String> expected = Set.of(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        CachingAllowedOrgRefResolver resolver = new CachingAllowedOrgRefResolver((tenantId, refId) -> {
            int n = calls.incrementAndGet();
            return "empty-ref".equals(refId) ? Set.of() : expected;
        }, 64, Duration.ofMinutes(5));

        assertTrue(resolver.resolve("default", "empty-ref").isEmpty());
        assertTrue(resolver.resolve("default", "empty-ref").isEmpty());
        assertEquals(2, calls.get());

        assertEquals(expected, resolver.resolve("default", "valid-ref"));
        assertEquals(expected, resolver.resolve("default", "valid-ref"));
        assertEquals(3, calls.get());
    }

    @Test
    @DisplayName("SecurityPermissionInterceptor 校验 HMAC 签名后透明展开 200 个大组织引用并保留 allowedOrgRef")
    void interceptor_expandsLargeOrgRefTransparentlyAfterHmacVerification() {
        List<String> largeOrgs = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            largeOrgs.add(UUID.randomUUID().toString());
        }
        String refId = AuthScopeCacheConstants.computeOrgSetRef(largeOrgs);
        Set<String> orgSet = new LinkedHashSet<>(largeOrgs);

        Clock clock = Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
        InternalAuthSigner signer = new InternalAuthSigner(true, TEST_SECRET, 300L, clock);

        HttpHeaders signedHeaders = new HttpHeaders();
        signedHeaders.set(AuthHeaderConstants.HEADER_USER_ID, UUID.randomUUID().toString());
        signedHeaders.set(AuthHeaderConstants.HEADER_USER_NAME, "manager");
        signedHeaders.set(AuthHeaderConstants.HEADER_TENANT_ID, "tenant-big");
        signedHeaders.set(AuthHeaderConstants.HEADER_USER_ADMIN, "false");
        signedHeaders.set(AuthHeaderConstants.HEADER_USER_ROLES, "DEPT_MANAGER");
        signedHeaders.set(AuthHeaderConstants.HEADER_USER_PERMISSIONS, "kb:read");
        signedHeaders.set(AuthHeaderConstants.HEADER_ORG_ID, largeOrgs.get(0));
        signedHeaders.set(AuthHeaderConstants.HEADER_DATA_SCOPE, DataScopeType.ORG_AND_CHILD.name());
        signedHeaders.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_IDS, "");
        signedHeaders.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF, refId);
        signer.signHeaders(signedHeaders);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/demo");
        signedHeaders.forEach((k, values) -> {
            if (!values.isEmpty()) {
                request.addHeader(k, values.get(0));
            }
        });

        SecurityPermissionInterceptor interceptor = new SecurityPermissionInterceptor(
                signer,
                (tenantId, ref) -> ("tenant-big".equals(tenantId) && refId.equals(ref)) ? orgSet : Set.of()
        );
        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));

        UserContext ctx = UserContextHolder.get();
        assertNotNull(ctx);
        assertEquals(200, ctx.allowedOrgIds().size());
        assertEquals(200, ctx.allowedOrgUuids().size());
        assertEquals(refId, ctx.allowedOrgRef());
    }

    @Test
    @DisplayName("HS256 JwtTokenUtil 对超过 32 个子组织自动外置为 allowedOrgRef，避免 JWT 体积膨胀")
    void jwtTokenUtil_offloadsOversizedAllowedOrgIdsToRef() {
        List<String> largeOrgs = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            largeOrgs.add(UUID.randomUUID().toString());
        }
        String token = JwtTokenUtil.generateToken(new JwtTokenUtil.JwtIssueRequest(
                TEST_SECRET,
                UUID.randomUUID().toString(),
                "ceo",
                "总裁",
                "tenant-enterprise",
                List.of("MANAGER"),
                List.of("menu:chat"),
                false,
                3600L,
                largeOrgs.get(0),
                "HQ",
                DataScopeType.ORG_AND_CHILD.name(),
                largeOrgs
        ));

        // 150 个 UUID 若内联仅 allowedOrgIds 就需 ~7.4KB，外置引用后整条 JWT 应远小于 1.5KB
        assertTrue(token.length() < 1500, "JWT length should stay compact: " + token.length());
        JwtTokenUtil.JwtClaims claims = JwtTokenUtil.parseAndVerify(token, TEST_SECRET).orElseThrow();
        assertTrue(claims.allowedOrgIds().isEmpty());
        assertEquals(AuthScopeCacheConstants.computeOrgSetRef(largeOrgs), claims.allowedOrgRef());
    }
}
