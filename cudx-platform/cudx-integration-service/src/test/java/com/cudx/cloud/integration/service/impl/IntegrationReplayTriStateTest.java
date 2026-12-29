package com.cudx.cloud.integration.service.impl;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.engine.AuthResolver;
import com.cudx.cloud.integration.engine.IntegrationGuardService;
import com.cudx.cloud.integration.engine.ProtocolAdapter;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 集成日志重放三态元数据校验测试（覆盖 INT-01）。
 */
@ExtendWith(MockitoExtension.class)
class IntegrationReplayTriStateTest {

    @Mock
    private IntSystemMapper systemMapper;
    @Mock
    private IntEndpointMapper endpointMapper;
    @Mock
    private IntInvokeLogMapper logMapper;
    @Mock
    private SecretCryptoService cryptoService;
    @Mock
    private AuthResolver authResolver;
    @Mock
    private IntegrationGuardService guardService;
    @Mock
    private ProtocolAdapter protocolAdapter;

    private IntegrationServiceImpl service;
    private UserContext adminUser;

    @BeforeEach
    void setUp() {
        IntegrationSecurityProperties secProps = new IntegrationSecurityProperties();
        service = new IntegrationServiceImpl(
                systemMapper, endpointMapper, logMapper, cryptoService,
                authResolver, List.of(protocolAdapter), secProps, guardService, new ObjectMapper());
        adminUser = new UserContext(
                "u1", "admin", "default", Set.of("ADMIN"), Set.of("*"), true,
                UUID.randomUUID().toString(), "HQ", DataScopeType.ALL, Set.of());
        UserContextHolder.set(adminUser);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    void shouldRejectLegacyNullTriStateAndSanitizedOrExtraHeaderLogs() {
        UUID logId = UUID.randomUUID();

        // 1. 历史旧日志（两字段均为 NULL 未知态）必须保守拦截
        IntInvokeLogEntity legacyLog = baseLog(logId, "{\"note\":\"normal\"}", null, null);
        when(logMapper.selectOne(any())).thenReturn(legacyLog);
        BusinessException legacyEx = assertThrows(BusinessException.class, () -> service.retryLog(adminUser, logId));
        assertTrue(legacyEx.getMessage().contains("历史调用日志"));

        // 2. 新日志已脱敏 -> 拦截
        IntInvokeLogEntity sanitizedLog = baseLog(logId, "{\"password\":\"***\"}", Boolean.TRUE, Boolean.FALSE);
        when(logMapper.selectOne(any())).thenReturn(sanitizedLog);
        BusinessException sanitizedEx = assertThrows(BusinessException.class, () -> service.retryLog(adminUser, logId));
        assertTrue(sanitizedEx.getMessage().contains("已脱敏"));

        // 3. 新日志含额外请求头 -> 拦截提示补齐请求头
        IntInvokeLogEntity headerLog = baseLog(logId, "{\"orderNo\":\"ORD-1\"}", Boolean.FALSE, Boolean.TRUE);
        when(logMapper.selectOne(any())).thenReturn(headerLog);
        BusinessException headerEx = assertThrows(BusinessException.class, () -> service.retryLog(adminUser, logId));
        assertTrue(headerEx.getMessage().contains("额外请求头"));
    }

    @Test
    void shouldAllowReplayWhenLiteralTripleAsteriskIsNotSanitizedAndNoExtraHeaders() {
        UUID logId = UUID.randomUUID();
        UUID sysId = UUID.randomUUID();
        UUID epId = UUID.randomUUID();

        // 原文包含 *** 但系统未脱敏（sanitizedFlag=FALSE）且无额外请求头（hasExtraHeaders=FALSE）-> 允许重放
        IntInvokeLogEntity cleanLog = baseLog(logId, "{\"comment\":\"评分 *** 五星\"}", Boolean.FALSE, Boolean.FALSE);
        when(logMapper.selectOne(any())).thenReturn(cleanLog);

        IntEndpointEntity endpoint = new IntEndpointEntity();
        endpoint.setId(epId);
        endpoint.setTenantId("default");
        endpoint.setSystemId(sysId);
        endpoint.setEndpointCode("erp.order.comment");
        endpoint.setEndpointName("订单备注");
        endpoint.setProtocol("REST");
        endpoint.setStatus("ENABLED");
        when(endpointMapper.selectOne(any())).thenReturn(endpoint);

        IntSystemEntity system = new IntSystemEntity();
        system.setId(sysId);
        system.setTenantId("default");
        system.setSystemCode("erp");
        system.setSystemName("ERP");
        system.setBaseUrl("https://erp.example.com");
        system.setStatus("ENABLED");
        when(systemMapper.selectOne(any())).thenReturn(system);

        when(authResolver.resolve(any())).thenReturn(new AuthResolver.ResolvedAuth(Map.of(), Map.of()));
        when(protocolAdapter.supports(any())).thenReturn(true);
        when(protocolAdapter.execute(any())).thenReturn(
                new ProtocolExecutionResult(
                        true, 200, "https://erp.example.com/comment", "POST", Map.of(), "{}", "{\"ok\":true}",
                        Map.of("ok", true), "", 15L));
        when(cryptoService.maskHeaders(any())).thenReturn(Map.of());

        var resp = service.retryLog(adminUser, logId);
        assertTrue(resp.success());
        assertEquals(200, resp.statusCode());
    }

    private IntInvokeLogEntity baseLog(UUID id, String paramsJson, Boolean sanitizedFlag, Boolean hasExtraHeaders) {
        IntInvokeLogEntity entity = new IntInvokeLogEntity();
        entity.setId(id);
        entity.setTenantId("default");
        entity.setEndpointCode("erp.order.comment");
        entity.setCallerRefId("ref-1");
        entity.setRequestParams(paramsJson);
        entity.setSanitizedFlag(sanitizedFlag);
        entity.setHasExtraHeaders(hasExtraHeaders);
        entity.setCreatedBy("admin");
        return entity;
    }
}
