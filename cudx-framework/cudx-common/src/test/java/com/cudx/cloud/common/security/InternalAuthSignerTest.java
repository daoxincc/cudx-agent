package com.cudx.cloud.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link InternalAuthSigner} 服务间零信任 HMAC 签名、防篡改与防重放单元测试。
 */
class InternalAuthSignerTest {

    private static final String TEST_SECRET = "unit-test-internal-hmac-secret-2026-strong";

    @Test
    @DisplayName("正常签名的身份请求头在有效时间窗内验签通过")
    void signAndVerify_succeedsForValidHeaders() {
        Clock clock = Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
        InternalAuthSigner signer = new InternalAuthSigner(true, TEST_SECRET, 300L, clock);

        HttpHeaders headers = sampleIdentityHeaders();
        signer.signHeaders(headers);

        assertNotNull(headers.getFirst(AuthHeaderConstants.HEADER_INTERNAL_TS));
        assertNotNull(headers.getFirst(AuthHeaderConstants.HEADER_INTERNAL_SIG));
        assertTrue(signer.verify(headers::getFirst));
    }

    @Test
    @DisplayName("篡改任意身份字段（如提权 X-User-Admin 或切换 X-Tenant-Id）时验签立即失败")
    void verify_rejectsTamperedIdentityHeaders() {
        Clock clock = Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
        InternalAuthSigner signer = new InternalAuthSigner(true, TEST_SECRET, 300L, clock);

        HttpHeaders headers = sampleIdentityHeaders();
        signer.signHeaders(headers);

        // 篡改管理员标记
        headers.set(AuthHeaderConstants.HEADER_USER_ADMIN, "true");
        assertFalse(signer.verify(headers::getFirst));

        // 恢复管理员标记但篡改租户 ID
        headers.set(AuthHeaderConstants.HEADER_USER_ADMIN, "false");
        headers.set(AuthHeaderConstants.HEADER_TENANT_ID, "victim-tenant");
        assertFalse(signer.verify(headers::getFirst));

        // 恢复租户 ID 但篡改大组织外置引用 ID
        headers.set(AuthHeaderConstants.HEADER_TENANT_ID, "tenant-a");
        headers.set(AuthHeaderConstants.HEADER_ALLOWED_ORG_REF, "forged-ref-0123456789abcd");
        assertFalse(signer.verify(headers::getFirst));
    }

    @Test
    @DisplayName("超过防重放时间窗的签名验签失败")
    void verify_rejectsExpiredTimestamp() {
        Clock signClock = Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
        InternalAuthSigner producer = new InternalAuthSigner(true, TEST_SECRET, 300L, signClock);

        HttpHeaders headers = sampleIdentityHeaders();
        producer.signHeaders(headers);

        Clock lateClock = Clock.fixed(Instant.ofEpochSecond(1_760_000_400L), ZoneOffset.UTC);
        InternalAuthSigner verifier = new InternalAuthSigner(true, TEST_SECRET, 300L, lateClock);
        assertFalse(verifier.verify(headers::getFirst));
    }

    @Test
    @DisplayName("缺失签名头或密钥不匹配时验签失败")
    void verify_rejectsMissingOrWrongSecret() {
        Clock clock = Clock.fixed(Instant.ofEpochSecond(1_760_000_000L), ZoneOffset.UTC);
        InternalAuthSigner signerA = new InternalAuthSigner(true, TEST_SECRET, 300L, clock);
        InternalAuthSigner signerB = new InternalAuthSigner(true, "another-secret", 300L, clock);

        HttpHeaders unsigned = sampleIdentityHeaders();
        assertFalse(signerA.verify(unsigned::getFirst));

        signerA.signHeaders(unsigned);
        assertFalse(signerB.verify(unsigned::getFirst));
    }

    private HttpHeaders sampleIdentityHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(AuthHeaderConstants.HEADER_USER_ID, "u-100");
        headers.set(AuthHeaderConstants.HEADER_USER_NAME, "alice");
        headers.set(AuthHeaderConstants.HEADER_TENANT_ID, "tenant-a");
        headers.set(AuthHeaderConstants.HEADER_USER_ADMIN, "false");
        headers.set(AuthHeaderConstants.HEADER_USER_ROLES, "DEVELOPER");
        headers.set(AuthHeaderConstants.HEADER_USER_PERMISSIONS, "menu:chat,kb:manage");
        headers.set(AuthHeaderConstants.HEADER_DATA_SCOPE, "ORG_AND_CHILD");
        return headers;
    }
}
