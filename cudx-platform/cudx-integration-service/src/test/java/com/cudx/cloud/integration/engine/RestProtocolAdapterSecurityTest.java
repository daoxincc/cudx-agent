package com.cudx.cloud.integration.engine;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部接口安全出站防御单元测试（SSRF 路径劫持拦截、认证头防覆盖、Query API Key 脱敏、JSON 模板防注入）。
 */
class RestProtocolAdapterSecurityTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RestProtocolAdapter adapter = new RestProtocolAdapter(objectMapper, new IntegrationSecurityProperties());

    @Test
    @DisplayName("禁止接口路径插值覆盖基础主机地址或发起路径穿越")
    void buildSafeUrl_blocksHostOverrideAndPathTraversal() {
        IntSystemEntity system = new IntSystemEntity();
        system.setBaseUrl("https://erp.example.com/api");

        IntEndpointEntity ep = new IntEndpointEntity();
        ep.setPath("{{targetPath}}");

        ProtocolExecutionContext absoluteCtx = new ProtocolExecutionContext(
                system, ep, new AuthResolver.ResolvedAuth(Map.of(), Map.of()),
                Map.of("targetPath", "http://169.254.169.254/latest/meta-data/"), Map.of());
        assertThrows(BusinessException.class, () -> adapter.buildSafeUrl(absoluteCtx, absoluteCtx.params()));

        ProtocolExecutionContext traversalCtx = new ProtocolExecutionContext(
                system, ep, new AuthResolver.ResolvedAuth(Map.of(), Map.of()),
                Map.of("targetPath", "/../../admin/secret"), Map.of());
        assertThrows(BusinessException.class, () -> adapter.buildSafeUrl(traversalCtx, traversalCtx.params()));
    }

    @Test
    @DisplayName("系统认证头不可被 extraHeaders 覆盖，且拒绝注入内部身份与签名头")
    void buildSafeHeaders_protectsAuthAndInternalHeaders() {
        IntEndpointEntity ep = new IntEndpointEntity();
        Map<String, String> authHeaders = Map.of("Authorization", "Bearer real-system-token");
        Map<String, String> extraHeaders = Map.of(
                "Authorization", "Bearer attacker-token",
                "X-User-Admin", "true",
                "X-Tenant-Id", "victim",
                "X-Internal-Sig", "forged",
                "X-Custom-Trace", "ok-value"
        );

        Map<String, String> merged = adapter.buildSafeHeaders(ep, authHeaders, extraHeaders, Map.of());
        assertEquals("Bearer real-system-token", merged.get("Authorization"));
        assertEquals("ok-value", merged.get("X-Custom-Trace"));
        assertFalse(merged.containsKey("X-User-Admin"));
        assertFalse(merged.containsKey("X-Tenant-Id"));
        assertFalse(merged.containsKey("X-Internal-Sig"));
    }

    @Test
    @DisplayName("JSON 模板渲染自动转义引号与换行，防止参数注入破坏 JSON 结构")
    void renderJson_escapesQuotesAndNewlines() {
        String tpl = "{\"remark\":\"{{remark}}\"}";
        String rendered = TemplateRenderUtil.renderJson(tpl, Map.of("remark", "hello\",\"admin\":true\nline2"));
        assertEquals("{\"remark\":\"hello\\\",\\\"admin\\\":true\\nline2\"}", rendered);
    }

    @Test
    @DisplayName("Query API Key 与敏感请求头在日志落库前全部脱敏")
    void secretCryptoService_masksSensitiveQueryAndHeaders() {
        SecretCryptoService crypto = new SecretCryptoService("test-secret-key-2026", objectMapper);
        String maskedUrl = crypto.maskUrlQueryParams(
                "https://erp.example.com/orders?orderNo=1001&my_key=real-api-key&access_token=tok123",
                Set.of("my_key"));
        assertTrue(maskedUrl.contains("orderNo=1001"));
        assertTrue(maskedUrl.contains("my_key=******"));
        assertTrue(maskedUrl.contains("access_token=******"));
        assertFalse(maskedUrl.contains("real-api-key"));
        assertFalse(maskedUrl.contains("tok123"));

        Map<String, String> maskedHeaders = crypto.maskHeaders(Map.of(
                "Cookie", "JSESSIONID=abc",
                "X-Auth-Token", "secret-val",
                "Accept", "application/json"
        ));
        assertEquals("******", maskedHeaders.get("Cookie"));
        assertEquals("******", maskedHeaders.get("X-Auth-Token"));
        assertEquals("application/json", maskedHeaders.get("Accept"));
    }
}
