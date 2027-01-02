package com.cudx.cloud.integration.service.impl;

import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.dto.EndpointDebugRequest;
import com.cudx.cloud.integration.engine.AuthResolver;
import com.cudx.cloud.integration.engine.IntegrationGuardService;
import com.cudx.cloud.integration.engine.ProtocolAdapter;
import com.cudx.cloud.integration.engine.ProtocolExecutionContext;
import com.cudx.cloud.integration.engine.ProtocolExecutionResult;
import com.cudx.cloud.integration.engine.SecretCryptoService;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntInvokeLogEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.cudx.cloud.integration.mapper.IntEndpointMapper;
import com.cudx.cloud.integration.mapper.IntInvokeLogMapper;
import com.cudx.cloud.integration.mapper.IntSystemMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Wave 1 G1 服务端唯一写入口收口验收测试：
 * 覆盖调试、重放、普通内部调用、参数篡改、跨端点复用与过期凭据全部零写入，
 * 以及合法受控凭据放行并剥离内部签名头。
 */
@ExtendWith(MockitoExtension.class)
class ControlledWriteEndpointGuardTest {

    private static final String TEST_SECRET = "wave1-g1-controlled-action-secret-2026";
    private static final String TENANT_ID = "tenant-pilot";
    private static final String ENDPOINT_CODE = "erp.order.modify";

    @Mock
    private IntSystemMapper systemMapper;
    @Mock
    private IntEndpointMapper endpointMapper;
    @Mock
    private IntInvokeLogMapper logMapper;
    @Mock
    private AuthResolver authResolver;
    @Mock
    private ProtocolAdapter restAdapter;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private IntegrationSecurityProperties securityProperties;
    private IntegrationServiceImpl service;
    private IntSystemEntity system;
    private IntEndpointEntity writeEndpoint;
    private UserContext adminUser;

    @BeforeEach
    void setUp() {
        SecretCryptoService cryptoService = new SecretCryptoService("unit-test-master-key-32bytes-length!!", objectMapper);
        securityProperties = new IntegrationSecurityProperties();
        securityProperties.setControlledActionSecret(TEST_SECRET);
        IntegrationGuardService guardService = new IntegrationGuardService(securityProperties);
        service = new IntegrationServiceImpl(
                systemMapper, endpointMapper, logMapper, cryptoService,
                authResolver, List.of(restAdapter), securityProperties, guardService, objectMapper
        );

        UUID systemId = UUID.randomUUID();
        UUID endpointId = UUID.randomUUID();
        system = new IntSystemEntity();
        system.setId(systemId);
        system.setTenantId(TENANT_ID);
        system.setSystemCode("erp");
        system.setSystemName("测试 ERP");
        system.setBaseUrl("https://erp.example.local");
        system.setStatus("ENABLED");

        writeEndpoint = new IntEndpointEntity();
        writeEndpoint.setId(endpointId);
        writeEndpoint.setTenantId(TENANT_ID);
        writeEndpoint.setSystemId(systemId);
        writeEndpoint.setEndpointCode(ENDPOINT_CODE);
        writeEndpoint.setEndpointName("ERP 订单变更写入");
        writeEndpoint.setProtocol("REST");
        writeEndpoint.setHttpMethod("POST");
        writeEndpoint.setPath("/orders/modify");
        writeEndpoint.setStatus("ENABLED");
        writeEndpoint.setControlledWriteAction(Boolean.TRUE);

        adminUser = new UserContext(
                "admin-1", "admin", TENANT_ID, Set.of("ADMIN"), Set.of("*"),
                true, null, null, DataScopeType.ALL, Set.of()
        );
        UserContextHolder.set(adminUser);

        lenient().when(systemMapper.selectById(systemId)).thenReturn(system);
        lenient().when(systemMapper.selectOne(any())).thenReturn(system);
        lenient().when(endpointMapper.selectOne(any())).thenReturn(writeEndpoint);
        lenient().when(endpointMapper.selectById(endpointId)).thenReturn(writeEndpoint);
        lenient().when(restAdapter.supports(IntegrationProtocol.REST)).thenReturn(true);
        lenient().when(authResolver.resolve(system)).thenReturn(new AuthResolver.ResolvedAuth(Map.of(), Map.of()));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("G1: 调试入口 debugEndpoint 对受控写端点强制拦截，零外部请求")
    void debugEndpoint_blockedOnControlledWriteEndpoint() {
        BusinessException ex = assertThrows(BusinessException.class, () ->
                service.debugEndpoint(adminUser, writeEndpoint.getId(),
                        new EndpointDebugRequest(Map.of("orderId", "SO-1001"), Map.of())));
        assertEquals(403, ex.getCode());
        verify(restAdapter, never()).execute(any());
    }

    @Test
    @DisplayName("G1: 日志重放 retryLog 对受控写端点强制拦截，零外部请求")
    void retryLog_blockedOnControlledWriteEndpoint() {
        UUID logId = UUID.randomUUID();
        IntInvokeLogEntity oldLog = new IntInvokeLogEntity();
        oldLog.setId(logId);
        oldLog.setTenantId(TENANT_ID);
        oldLog.setEndpointCode(ENDPOINT_CODE);
        oldLog.setCallerRefId("action-1");
        oldLog.setRequestParams("{\"orderId\":\"SO-1001\"}");
        oldLog.setSanitizedFlag(Boolean.FALSE);
        oldLog.setHasExtraHeaders(Boolean.FALSE);
        when(logMapper.selectOne(any())).thenReturn(oldLog);

        BusinessException ex = assertThrows(BusinessException.class, () ->
                service.retryLog(adminUser, logId));
        assertEquals(403, ex.getCode());
        verify(restAdapter, never()).execute(any());
    }

    @Test
    @DisplayName("G1: 普通内部调用/工作流/AI 通道调用受控写端点强制拦截，零外部请求")
    void internalAndAgentInvoke_blockedOnControlledWriteEndpoint() {
        for (IntegrationCallerModule module : List.of(
                IntegrationCallerModule.INTERNAL, IntegrationCallerModule.WORKFLOW, IntegrationCallerModule.AGENT)) {
            IntegrationInvokeRequest req = new IntegrationInvokeRequest(
                    TENANT_ID, ENDPOINT_CODE, module.name(), "ref-1",
                    Map.of("orderId", "SO-1001"), Map.of());
            BusinessException ex = assertThrows(BusinessException.class, () -> service.invoke(req, "system"));
            assertEquals(403, ex.getCode());
        }
        verify(restAdapter, never()).execute(any());
    }

    @Test
    @DisplayName("G1: 凭据参数被篡改、跨端点复用或已过期时全部 403 拦截，零外部请求")
    void tamperedOrWrongEndpointOrExpiredToken_blockedWithZeroWrite() throws Exception {
        Map<String, Object> signedParams = Map.of("orderId", "SO-1001", "amount", 500, "expectedVersion", "v1");
        String actionId = UUID.randomUUID().toString();
        long validExp = Instant.now().getEpochSecond() + 60;
        Map<String, String> validHeaders = signHeaders(actionId, ENDPOINT_CODE, signedParams, validExp);

        // 1. 篡改参数（amount 500 -> 99999）
        IntegrationInvokeRequest tamperedReq = new IntegrationInvokeRequest(
                TENANT_ID, ENDPOINT_CODE, IntegrationCallerModule.CONTROLLED_ACTION.name(), actionId,
                Map.of("orderId", "SO-1001", "amount", 99999, "expectedVersion", "v1"), validHeaders);
        assertEquals(403, assertThrows(BusinessException.class, () -> service.invoke(tamperedReq, "wf")).getCode());

        // 2. 跨端点复用（凭据签给 erp.order.other，却调 erp.order.modify）
        Map<String, String> otherEndpointHeaders = signHeaders(actionId, "erp.order.other", signedParams, validExp);
        IntegrationInvokeRequest wrongEndpointReq = new IntegrationInvokeRequest(
                TENANT_ID, ENDPOINT_CODE, IntegrationCallerModule.CONTROLLED_ACTION.name(), actionId,
                signedParams, otherEndpointHeaders);
        assertEquals(403, assertThrows(BusinessException.class, () -> service.invoke(wrongEndpointReq, "wf")).getCode());

        // 3. 过期凭据
        Map<String, String> expiredHeaders = signHeaders(actionId, ENDPOINT_CODE, signedParams,
                Instant.now().getEpochSecond() - 10);
        IntegrationInvokeRequest expiredReq = new IntegrationInvokeRequest(
                TENANT_ID, ENDPOINT_CODE, IntegrationCallerModule.CONTROLLED_ACTION.name(), actionId,
                signedParams, expiredHeaders);
        assertEquals(403, assertThrows(BusinessException.class, () -> service.invoke(expiredReq, "wf")).getCode());

        verify(restAdapter, never()).execute(any());
    }

    /** 审批后关闭受控标记，携带有效签名或仅声明受控来源的请求均不得降级。 */
    @Test
    void controlledRequestsCannotFallBackToOrdinaryEndpoint() throws Exception {
        String actionId = UUID.randomUUID().toString();
        Map<String, String> signed = signHeaders(actionId, ENDPOINT_CODE, Map.of(),
                Instant.now().getEpochSecond() + 60);
        writeEndpoint.setControlledWriteAction(false);
        assertBlockedBeforeAuth(new IntegrationInvokeRequest(TENANT_ID, ENDPOINT_CODE,
                IntegrationCallerModule.CONTROLLED_ACTION.name(), actionId, Map.of(), signed));
        writeEndpoint.setControlledWriteAction(null);
        assertBlockedBeforeAuth(new IntegrationInvokeRequest(TENANT_ID, ENDPOINT_CODE,
                " " + IntegrationCallerModule.CONTROLLED_ACTION.name().toLowerCase(Locale.ROOT) + " ",
                actionId, Map.of(), Map.of()));
    }

    /** 普通来源即使只带一个保留头，也不得将其透传至外部。 */
    @Test
    void ordinaryEndpointRejectsReservedHeaders() {
        writeEndpoint.setControlledWriteAction(false);
        for (String key : List.of(ControlledActionTokenSigner.HEADER_ACTION_ID,
                ControlledActionTokenSigner.HEADER_ACTION_TOKEN, ControlledActionTokenSigner.HEADER_PARAMS_HASH,
                ControlledActionTokenSigner.HEADER_EXPIRES_AT)) {
            for (String name : List.of(key, " " + key.toLowerCase(Locale.ROOT) + " ")) {
                assertBlockedBeforeAuth(new IntegrationInvokeRequest(TENANT_ID, ENDPOINT_CODE,
                        IntegrationCallerModule.INTERNAL.name(), "ref", Map.of(), Map.of(name, "reserved")));
            }
        }
    }

    /** 多个同名签名头或带空白的保留头不能依赖遍历顺序选择。 */
    @Test
    void controlledEndpointRejectsAmbiguousHeaders() throws Exception {
        String actionId = UUID.randomUUID().toString();
        Map<String, String> signed = signHeaders(actionId, ENDPOINT_CODE, Map.of(),
                Instant.now().getEpochSecond() + 60);
        for (String alias : List.of(ControlledActionTokenSigner.HEADER_ACTION_TOKEN.toLowerCase(Locale.ROOT),
                " " + ControlledActionTokenSigner.HEADER_ACTION_ID)) {
            Map<String, String> headers = new LinkedHashMap<>(signed);
            headers.put(alias, "ambiguous");
            assertBlockedBeforeAuth(new IntegrationInvokeRequest(TENANT_ID, ENDPOINT_CODE,
                    IntegrationCallerModule.CONTROLLED_ACTION.name(), actionId, Map.of(), headers));
        }
    }

    /**
     * 确认鉴权解析、外部业务请求前均已拦截。
     *
     * @param request 待验证的集成请求
     */
    private void assertBlockedBeforeAuth(IntegrationInvokeRequest request) {
        BusinessException denied = assertThrows(BusinessException.class, () -> service.invoke(request, "workflow"));
        assertEquals(403, denied.getCode());
        verify(authResolver, never()).resolve(any());
        verify(restAdapter, never()).execute(any());
    }

    /** 有效签名不能关联到其他动作的调用日志。 */
    @Test
    void controlledRequestMustReferenceSignedAction() throws Exception {
        String actionId = UUID.randomUUID().toString();
        Map<String, String> signed = signHeaders(actionId, ENDPOINT_CODE, Map.of(),
                Instant.now().getEpochSecond() + 60);
        assertBlockedBeforeAuth(new IntegrationInvokeRequest(TENANT_ID, ENDPOINT_CODE,
                IntegrationCallerModule.CONTROLLED_ACTION.name(), UUID.randomUUID().toString(), Map.of(), signed));
    }

    /** 普通端点仍允许合法业务头。 */
    @Test
    void ordinaryEndpointStillAllowsBusinessHeaders() {
        writeEndpoint.setControlledWriteAction(false);
        Map<String, String> headers = Map.of("X-Biz-Trace", "trace");
        when(restAdapter.execute(any())).thenReturn(new ProtocolExecutionResult(
                true, 200, system.getBaseUrl(), "POST", Map.of(), "{}", "{}", Map.of(), "", 1L));
        IntegrationInvokeRequest request = new IntegrationInvokeRequest(TENANT_ID, ENDPOINT_CODE,
                IntegrationCallerModule.INTERNAL.name(), "ref", Map.of(), headers);
        assertTrue(service.invoke(request, "internal").success());
        ArgumentCaptor<ProtocolExecutionContext> captured = ArgumentCaptor.forClass(ProtocolExecutionContext.class);
        verify(restAdapter).execute(captured.capture());
        assertEquals(headers, captured.getValue().extraHeaders());
    }

    @Test
    @DisplayName("G1: 合法受控写凭据放行执行，且内部签名头不会泄露给外部系统")
    void validControlledActionToken_allowsExecutionAndStripsInternalHeaders() throws Exception {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("expectedVersion", "v1");
        params.put("orderId", "SO-1001");
        params.put("amount", 500);
        String actionId = UUID.randomUUID().toString();
        long exp = Instant.now().getEpochSecond() + 60;
        Map<String, String> headers = new LinkedHashMap<>(signHeaders(actionId, ENDPOINT_CODE, params, exp));
        // HTTP 头名不区分大小写，单个小写签名头仍应合法并在出站前移除。
        String tokenKey = ControlledActionTokenSigner.HEADER_ACTION_TOKEN;
        headers.put(tokenKey.toLowerCase(Locale.ROOT), headers.remove(tokenKey));
        headers.put("X-Biz-Trace", "trace-g1-ok");

        when(restAdapter.execute(any())).thenReturn(new ProtocolExecutionResult(
                true, 200, "https://erp.example.local/orders/modify", "POST",
                Map.of(), "{}", "{\"receiptId\":\"ERP-RCPT-01\"}", Map.of("receiptId", "ERP-RCPT-01"), "", 15L));

        IntegrationInvokeRequest req = new IntegrationInvokeRequest(
                TENANT_ID, ENDPOINT_CODE, IntegrationCallerModule.CONTROLLED_ACTION.name(), actionId, params, headers);
        IntegrationInvokeResponse resp = service.invoke(req, "workflow");

        assertTrue(resp.success());
        assertEquals(200, resp.statusCode());

        ArgumentCaptor<ProtocolExecutionContext> ctxCaptor = ArgumentCaptor.forClass(ProtocolExecutionContext.class);
        verify(restAdapter).execute(ctxCaptor.capture());
        Map<String, String> outboundHeaders = ctxCaptor.getValue().extraHeaders();
        assertEquals(Map.of("X-Biz-Trace", "trace-g1-ok"), outboundHeaders);
        assertFalse(outboundHeaders.containsKey(ControlledActionTokenSigner.HEADER_ACTION_TOKEN));
        assertFalse(outboundHeaders.containsKey(ControlledActionTokenSigner.HEADER_ACTION_ID));
        assertFalse(outboundHeaders.containsKey(ControlledActionTokenSigner.HEADER_PARAMS_HASH));
        assertFalse(outboundHeaders.containsKey(ControlledActionTokenSigner.HEADER_EXPIRES_AT));
    }

    /**
     * 使用测试租户生成受控动作请求头。
     *
     * @param actionId 动作标识
     * @param endpointCode 端点编码
     * @param params 已审批请求参数
     * @param exp 到期时间戳
     * @return 测试签名头
     * @throws Exception 参数序列化失败
     */
    private Map<String, String> signHeaders(
            String actionId, String endpointCode, Map<String, Object> params, long exp
    ) throws Exception {
        String canonicalJson = objectMapper.writeValueAsString(ControlledActionTokenSigner.canonicalizeValue(params));
        String paramsHash = ControlledActionTokenSigner.sha256Hex(canonicalJson);
        String token = ControlledActionTokenSigner.sign(TEST_SECRET,
                new ControlledActionTokenSigner.TokenPayload(TENANT_ID, actionId, endpointCode, paramsHash, exp));
        return Map.of(
                ControlledActionTokenSigner.HEADER_ACTION_ID, actionId,
                ControlledActionTokenSigner.HEADER_ACTION_TOKEN, token,
                ControlledActionTokenSigner.HEADER_PARAMS_HASH, paramsHash,
                ControlledActionTokenSigner.HEADER_EXPIRES_AT, String.valueOf(exp)
        );
    }
}
