package com.cudx.cloud.integration.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.dto.EndpointDebugRequest;
import com.cudx.cloud.integration.dto.IntegrationEndpointQuery;
import com.cudx.cloud.integration.dto.IntegrationEndpointSaveRequest;
import com.cudx.cloud.integration.dto.IntegrationLogQuery;
import com.cudx.cloud.integration.dto.IntegrationSystemSaveRequest;
import com.cudx.cloud.integration.dto.IntegrationSystemVO;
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
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 外部接口管理与多协议集成中心核心业务单元测试。
 */
@ExtendWith(MockitoExtension.class)
class IntegrationServiceImplTest {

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
    private SecretCryptoService cryptoService;
    private IntegrationSecurityProperties securityProperties;
    private IntegrationGuardService guardService;
    private IntegrationServiceImpl service;

    private UUID orgA;
    private UUID orgB;
    private UserContext adminUser;
    private UserContext selfUser;
    private UserContext orgUser;
    private HttpServer mockServer;

    @BeforeEach
    void setUp() {
        cryptoService = new SecretCryptoService("integration-service-test-key", objectMapper);
        securityProperties = new IntegrationSecurityProperties();
        securityProperties.setStrictExternalOnly(false);
        securityProperties.setMaxReturnBodyChars(128);
        guardService = new IntegrationGuardService(securityProperties);
        service = new IntegrationServiceImpl(
                systemMapper, endpointMapper, logMapper,
                cryptoService, authResolver, List.of(restAdapter),
                securityProperties, guardService, objectMapper
        );

        orgA = UUID.randomUUID();
        orgB = UUID.randomUUID();
        adminUser = new UserContext(
                "u-admin", "admin", "default", Set.of("ADMIN"), Set.of("*"),
                true, orgA.toString(), "ORG_A", DataScopeType.ALL, Set.of(orgA.toString(), orgB.toString()));
        selfUser = new UserContext(
                "u-self", "alice", "default", Set.of("USER"), Set.of(),
                false, orgA.toString(), "ORG_A", DataScopeType.SELF, Set.of(orgA.toString()));
        orgUser = new UserContext(
                "u-org", "bob", "default", Set.of("MGR"), Set.of(),
                false, orgA.toString(), "ORG_A", DataScopeType.ORG, Set.of(orgA.toString()));
        UserContextHolder.set(adminUser);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        if (mockServer != null) {
            mockServer.stop(0);
            mockServer = null;
        }
    }

    @Test
    @DisplayName("外部系统列表应按数据权限过滤并聚合下属接口数量")
    void listSystems_filtersByDataScopeAndCountsEndpoints() {
        IntSystemEntity s1 = buildSystem(UUID.randomUUID(), "erp", orgA, "alice");
        IntSystemEntity s2 = buildSystem(UUID.randomUUID(), "crm", orgB, "other");
        IntEndpointEntity ep1 = buildEndpoint(UUID.randomUUID(), s1.getId(), "ep_1", "REST");
        IntEndpointEntity ep2 = buildEndpoint(UUID.randomUUID(), s1.getId(), "ep_2", "REST");

        when(systemMapper.selectList(any())).thenReturn(List.of(s1, s2));
        when(endpointMapper.selectList(any())).thenReturn(List.of(ep1, ep2));

        List<IntegrationSystemVO> adminList = service.listSystems(adminUser, "er");
        assertEquals(2, adminList.size());
        assertEquals(2L, adminList.get(0).endpointCount());
        assertEquals(SecretCryptoService.MASK_PLACEHOLDER, adminList.get(0).authConfig().get("apiKey"));

        List<IntegrationSystemVO> selfList = service.listSystems(selfUser, null);
        assertEquals(1, selfList.size());
        assertEquals("erp", selfList.get(0).systemCode());

        List<IntegrationSystemVO> orgList = service.listSystems(orgUser, " ");
        assertEquals(1, orgList.size());
        assertEquals("erp", orgList.get(0).systemCode());

        // SELF 用户应能编辑和删除自己（按 username 写入 createdBy）创建的系统，且不能操作他人系统
        UserContextHolder.set(selfUser);
        when(systemMapper.selectOne(any())).thenReturn(s1);
        when(systemMapper.selectCount(any())).thenReturn(0L);
        when(endpointMapper.selectCount(any())).thenReturn(0L);
        IntegrationSystemSaveRequest selfUpdateReq = new IntegrationSystemSaveRequest(
                "erp", "ERP Self Updated", "http://127.0.0.1:8080", "REST", "API_KEY",
                Map.of("keyName", "X-API-Key", "apiKey", SecretCryptoService.MASK_PLACEHOLDER),
                10_000, "desc", "ENABLED");
        IntegrationSystemVO selfUpdated = service.updateSystem(selfUser, s1.getId(), selfUpdateReq);
        assertEquals("ERP Self Updated", selfUpdated.systemName());

        IntSystemEntity otherInSameOrg = buildSystem(UUID.randomUUID(), "oa", orgA, "bob");
        when(systemMapper.selectOne(any())).thenReturn(otherInSameOrg);
        BusinessException selfDenied = assertThrows(BusinessException.class,
                () -> service.deleteSystem(selfUser, otherInSameOrg.getId()));
        assertEquals(403, selfDenied.getCode());
    }

    /** 变更目标后只能使用新提交的密钥，不能将占位符恢复为旧环境凭据。 */
    @Test
    void changingTargetRequiresFreshCredentials() {
        UUID id = UUID.randomUUID();
        IntSystemEntity stored = buildSystem(id, "erp", orgA, "admin");
        when(systemMapper.selectOne(any())).thenReturn(stored);
        String target = "http://127.0.0.1:8080/sit";
        IntegrationSystemSaveRequest masked = new IntegrationSystemSaveRequest(
                "erp", "ERP", target, "REST", "API_KEY",
                Map.of("apiKey", SecretCryptoService.MASK_PLACEHOLDER), 5000, "", "ENABLED");
        BusinessException denied = assertThrows(BusinessException.class, () -> service.updateSystem(adminUser, id, masked));
        assertEquals("integration.secret.reentry_required", denied.getMessageCode());
        assertEquals("http://127.0.0.1:8080", stored.getBaseUrl());
        BusinessException createDenied = assertThrows(BusinessException.class, () -> service.createSystem(adminUser, masked));
        assertEquals("integration.secret.reentry_required", createDenied.getMessageCode());

        IntegrationSystemSaveRequest fresh = new IntegrationSystemSaveRequest(
                "erp", "ERP", target, "REST", "API_KEY", Map.of("apiKey", "new-key"), 5000, "", "ENABLED");
        service.updateSystem(adminUser, id, fresh);
        assertEquals(target, stored.getBaseUrl());
        assertEquals("new-key", cryptoService.decryptConfig(stored.getAuthConfigEnc()).get("apiKey"));
    }

    /** 即使业务地址不变，也不能将旧客户端密钥带到新的令牌地址。 */
    @Test
    void changingTokenUrlRequiresFreshSecret() {
        UUID id = UUID.randomUUID();
        IntSystemEntity stored = buildSystem(id, "erp", orgA, "admin");
        stored.setAuthType("OAUTH2_CLIENT");
        String tokenUrl = "http://127.0.0.1:8080/token";
        stored.setAuthConfigEnc(cryptoService.encryptConfig(Map.of(
                "tokenUrl", tokenUrl, "clientId", "original", "clientSecret", "old-secret")));
        when(systemMapper.selectOne(any())).thenReturn(stored);
        for (String[] target : List.of(new String[]{"http://127.0.0.1:8081/token", "original"},
                new String[]{tokenUrl, "another"})) {
            IntegrationSystemSaveRequest request = new IntegrationSystemSaveRequest(
                    "erp", "ERP", stored.getBaseUrl(), "REST", "OAUTH2_CLIENT",
                    Map.of("tokenUrl", target[0], "clientId", target[1], "clientSecret", SecretCryptoService.MASK_PLACEHOLDER),
                    5000, "", "ENABLED");
            BusinessException denied = assertThrows(BusinessException.class, () -> service.updateSystem(adminUser, id, request));
            assertEquals("integration.secret.reentry_required", denied.getMessageCode());
        }
        IntegrationSystemSaveRequest unchanged = new IntegrationSystemSaveRequest(
                "erp", "ERP", stored.getBaseUrl(), "REST", "OAUTH2_CLIENT",
                Map.of("tokenUrl", tokenUrl, "clientId", "original", "clientSecret", SecretCryptoService.MASK_PLACEHOLDER),
                5000, "", "ENABLED");
        service.updateSystem(adminUser, id, unchanged);
        assertEquals("old-secret", cryptoService.decryptConfig(stored.getAuthConfigEnc()).get("clientSecret"));
    }

    @Test
    @DisplayName("创建、更新、删除外部系统连接器应校验唯一性、保留脱敏密钥并阻止删除含接口系统")
    void systemCrud_lifecycleAndValidations() {
        IntegrationSystemSaveRequest badReq = new IntegrationSystemSaveRequest(
                "", "ERP", "https://erp.example.com", "REST", "API_KEY", Map.of(), 5000, "", "ENABLED");
        assertThrows(BusinessException.class, () -> service.createSystem(adminUser, badReq));

        IntegrationSystemSaveRequest createReq = new IntegrationSystemSaveRequest(
                "erp_sys", "ERP 系统", "http://127.0.0.1:8080/api", "REST", "API_KEY",
                Map.of("keyName", "X-API-Key", "apiKey", "real-secret", "tokenUrl", "http://127.0.0.1:8080/oauth"),
                120_000, "desc", "ENABLED"
        );
        when(systemMapper.selectCount(any())).thenReturn(0L);

        IntegrationSystemVO created = service.createSystem(adminUser, createReq);
        assertEquals("erp_sys", created.systemCode());
        assertEquals(SecretCryptoService.MASK_PLACEHOLDER, created.authConfig().get("apiKey"));
        assertTrue(created.timeoutMs() <= securityProperties.getMaxTimeoutMs());
        verify(systemMapper).insert(any(IntSystemEntity.class));

        // 编码重复拦截
        when(systemMapper.selectCount(any())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.createSystem(adminUser, createReq));

        // 更新：传 ****** 保留原密钥并驱逐 Token 缓存
        UUID sysId = created.id();
        IntSystemEntity stored = buildSystem(sysId, "erp_sys", orgA, "admin");
        when(systemMapper.selectOne(any())).thenReturn(stored);
        when(systemMapper.selectCount(any())).thenReturn(0L);
        when(endpointMapper.selectCount(any())).thenReturn(1L);

        IntegrationSystemSaveRequest updateReq = new IntegrationSystemSaveRequest(
                "erp_sys", "ERP v2", "http://127.0.0.1:8080", "REST", "API_KEY",
                Map.of("keyName", "X-API-Key", "apiKey", SecretCryptoService.MASK_PLACEHOLDER),
                10_000, "updated", "DISABLED"
        );
        IntegrationSystemVO updated = service.updateSystem(adminUser, sysId, updateReq);
        assertEquals("ERP v2", updated.systemName());
        assertEquals("DISABLED", updated.status());
        assertEquals(1L, updated.endpointCount());
        assertEquals("orig-key", cryptoService.decryptConfig(stored.getAuthConfigEnc()).get("apiKey"));
        verify(authResolver).evictToken(sysId);

        // 删除：存在接口时拒绝，清空接口后允许删除
        assertThrows(BusinessException.class, () -> service.deleteSystem(adminUser, sysId));
        when(endpointMapper.selectCount(any())).thenReturn(0L);
        service.deleteSystem(adminUser, sysId);
        verify(systemMapper).deleteById(sysId);
    }

    @Test
    @DisplayName("测试外部系统连通性应支持 OAuth2 校验、HEAD 探测及异常兜底")
    void testSystemConnection_oauthHeadAndFailure() throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/health", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        mockServer.start();
        String url = "http://127.0.0.1:" + mockServer.getAddress().getPort() + "/health";

        UUID oauthId = UUID.randomUUID();
        IntSystemEntity oauthSys = buildSystem(oauthId, "oauth_sys", orgA, "admin");
        oauthSys.setAuthType("OAUTH2_CLIENT");
        when(systemMapper.selectOne(any())).thenReturn(oauthSys);
        when(authResolver.resolve(oauthSys)).thenReturn(new AuthResolver.ResolvedAuth(Map.of("Authorization", "Bearer t"), Map.of()));

        Map<String, Object> oauthRes = service.testSystemConnection(adminUser, oauthId);
        assertEquals(true, oauthRes.get("success"));

        UUID restId = UUID.randomUUID();
        IntSystemEntity restSys = buildSystem(restId, "rest_sys", orgA, "admin");
        restSys.setBaseUrl(url);
        when(systemMapper.selectOne(any())).thenReturn(restSys);
        when(authResolver.resolve(restSys)).thenReturn(new AuthResolver.ResolvedAuth(Map.of(), Map.of()));

        Map<String, Object> headRes = service.testSystemConnection(adminUser, restId);
        assertEquals(true, headRes.get("success"));
        assertEquals(200, headRes.get("statusCode"));

        when(authResolver.resolve(restSys)).thenThrow(new BusinessException(502, "token fail"));
        Map<String, Object> bizFail = service.testSystemConnection(adminUser, restId);
        assertEquals(false, bizFail.get("success"));
        assertTrue(String.valueOf(bizFail.get("message")).contains("token fail"));

        restSys.setBaseUrl("http://127.0.0.1:1/unreachable");
        doReturn(new AuthResolver.ResolvedAuth(Map.of(), Map.of())).when(authResolver).resolve(restSys);
        Map<String, Object> netFail = service.testSystemConnection(adminUser, restId);
        assertEquals(false, netFail.get("success"));
    }

    @Test
    @DisplayName("接口分页、启用接口目录提取及接口 CRUD 应正常运行")
    void endpointCatalogAndCrud() {
        UUID sysId = UUID.randomUUID();
        IntSystemEntity sys = buildSystem(sysId, "erp", orgA, "admin");
        IntEndpointEntity ep = buildEndpoint(UUID.randomUUID(), sysId, "order_get", "REST");
        ep.setPath("/orders/{{orderId}}");
        ep.setQueryTemplate("{\"region\":\"{{region}}\"}");

        Page<IntEndpointEntity> mpPage = new Page<>(1, 20);
        mpPage.setRecords(List.of(ep));
        mpPage.setTotal(1L);
        when(endpointMapper.selectPage(any(), any())).thenReturn(mpPage);

        PageResult<IntEndpointEntity> pageRes = service.pageEndpoints(
                selfUser, new IntegrationEndpointQuery(sysId, "order", "REST", 1, 20));
        assertEquals(1L, pageRes.total());
        service.pageEndpoints(orgUser, new IntegrationEndpointQuery(null, null, null, 0, 200));

        // 启用接口目录（先测空系统再测有数据）
        when(systemMapper.selectList(any())).thenReturn(List.of());
        assertTrue(service.listEnabledEndpoints("default").isEmpty());

        when(systemMapper.selectList(any())).thenReturn(List.of(sys));
        when(endpointMapper.selectList(any())).thenReturn(List.of(ep));
        List<IntegrationEndpointSummary> summaries = service.listEnabledEndpoints("default");
        assertEquals(1, summaries.size());
        assertTrue(summaries.get(0).paramNames().containsAll(List.of("orderId", "region")));

        // CRUD
        IntegrationEndpointSaveRequest createReq = new IntegrationEndpointSaveRequest(
                sysId, "order_create", "创建订单", "REST", "POST", "/orders",
                "", "application/json", "{}", "{}", "{\"id\":\"{{id}}\"}",
                "{}", "{}", 5000, "desc", "ENABLED"
        );
        when(systemMapper.selectOne(any())).thenReturn(sys);
        when(endpointMapper.selectCount(any())).thenReturn(0L);
        IntEndpointEntity created = service.createEndpoint(adminUser, createReq);
        assertEquals("order_create", created.getEndpointCode());
        verify(endpointMapper).insert(any(IntEndpointEntity.class));

        when(endpointMapper.selectOne(any())).thenReturn(created);
        IntEndpointEntity updated = service.updateEndpoint(adminUser, created.getId(), createReq);
        assertEquals("创建订单", updated.getEndpointName());
        verify(endpointMapper).updateById(created);

        service.deleteEndpoint(adminUser, created.getId());
        verify(endpointMapper).deleteById(created.getId());
    }

    @Test
    @DisplayName("接口调用、在线调试、日志脱敏截断、分页查询与失败重试应完整闭环")
    void invokeDebugLogAndRetry() {
        UUID sysId = UUID.randomUUID();
        UUID epId = UUID.randomUUID();
        IntSystemEntity sys = buildSystem(sysId, "erp", orgA, "admin");
        IntEndpointEntity ep = buildEndpoint(epId, sysId, "order_sync", "REST");

        when(endpointMapper.selectOne(any())).thenReturn(ep);
        when(systemMapper.selectOne(any())).thenReturn(sys);
        when(restAdapter.supports(IntegrationProtocol.REST)).thenReturn(true);
        when(authResolver.resolve(sys)).thenReturn(new AuthResolver.ResolvedAuth(
                Map.of("Authorization", "Bearer raw-tok"), Map.of("api_key", "raw-key")));

        String longBody = "{\"password\":\"secret-123\",\"data\":\"" + "x".repeat(200) + "\"}";
        when(restAdapter.execute(any())).thenReturn(new ProtocolExecutionResult(
                true, 200, "http://127.0.0.1/orders?api_key=raw-key&id=1", "POST",
                Map.of("Authorization", "Bearer raw-tok", "X-Trace", "t1"),
                "{\"token\":\"req-secret\",\"orderId\":\"1\"}",
                longBody,
                Map.of("orderId", "1"), "", 35L
        ));

        IntegrationInvokeResponse debugRes = service.debugEndpoint(
                adminUser, epId, new EndpointDebugRequest(Map.of("orderId", "1", "password", "p1"), Map.of("X-Trace", "t1")));
        assertTrue(debugRes.success());
        assertEquals(200, debugRes.statusCode());
        assertTrue(debugRes.rawBody().endsWith("...(truncated)"));

        ArgumentCaptor<IntInvokeLogEntity> logCaptor = ArgumentCaptor.forClass(IntInvokeLogEntity.class);
        verify(logMapper).insert(logCaptor.capture());
        IntInvokeLogEntity savedLog = logCaptor.getValue();
        assertTrue(savedLog.getRequestUrl().contains("api_key=******"));
        assertFalse(savedLog.getRequestHeaders().contains("raw-tok"));
        assertFalse(savedLog.getRequestBody().contains("req-secret"));
        assertFalse(savedLog.getResponseBody().contains("secret-123"));

        // 日志分页与重试
        Page<IntInvokeLogEntity> logPage = new Page<>(1, 20);
        logPage.setRecords(List.of(savedLog));
        logPage.setTotal(1L);
        when(logMapper.selectPage(any(), any())).thenReturn(logPage);
        PageResult<IntInvokeLogEntity> logs = service.pageLogs(
                selfUser, new IntegrationLogQuery("order", "REST", "DEBUG", true, 1, 20));
        assertEquals(1L, logs.total());
        service.pageLogs(orgUser, new IntegrationLogQuery(null, null, null, null, 1, 20));

        savedLog.setRequestParams("{\"orderId\":\"1\"}");
        savedLog.setSanitizedFlag(false);
        savedLog.setHasExtraHeaders(false);
        when(logMapper.selectOne(any())).thenReturn(savedLog);
        IntegrationInvokeResponse retryRes = service.retryLog(adminUser, savedLog.getId());
        assertTrue(retryRes.success());
        assertNotNull(retryRes.logId());
    }

    @Test
    @DisplayName("接口调用遇到停用、不存在、协议不支持或鉴权异常时应返回明确错误")
    void invoke_errorPathsAndExceptions() {
        assertThrows(BusinessException.class, () -> service.invoke(null, "op"));

        when(endpointMapper.selectOne(any())).thenReturn(null);
        IntegrationInvokeRequest missingReq = new IntegrationInvokeRequest(
                "default", "not_found", "AGENT", "r1", Map.of(), Map.of());
        BusinessException notFound = assertThrows(BusinessException.class, () -> service.invoke(missingReq, "op"));
        assertEquals(404, notFound.getCode());

        UUID sysId = UUID.randomUUID();
        IntSystemEntity sys = buildSystem(sysId, "erp", orgA, "admin");
        IntEndpointEntity disabledEp = buildEndpoint(UUID.randomUUID(), sysId, "ep_off", "REST");
        disabledEp.setStatus("DISABLED");
        when(endpointMapper.selectOne(any())).thenReturn(disabledEp);
        assertThrows(BusinessException.class, () -> service.invoke(
                new IntegrationInvokeRequest("default", "ep_off", "AGENT", "r1", Map.of(), Map.of()), "op"));

        IntEndpointEntity enabledEp = buildEndpoint(UUID.randomUUID(), sysId, "ep_on", "REST");
        sys.setStatus("DISABLED");
        when(endpointMapper.selectOne(any())).thenReturn(enabledEp);
        when(systemMapper.selectOne(any())).thenReturn(sys);
        assertThrows(BusinessException.class, () -> service.invoke(
                new IntegrationInvokeRequest("default", "ep_on", "AGENT", "r1", Map.of(), Map.of()), "op"));

        // 协议适配器运行时异常兜底（记录失败日志并返回 success=false）
        sys.setStatus("ENABLED");
        when(restAdapter.supports(IntegrationProtocol.REST)).thenReturn(true);
        when(authResolver.resolve(sys)).thenThrow(new IllegalStateException("boom"));
        IntegrationInvokeResponse errRes = service.invoke(
                new IntegrationInvokeRequest("default", "ep_on", "AGENT", "r1", Map.of(), Map.of()), "op");
        assertFalse(errRes.success());
        assertTrue(errRes.errorMessage().contains("准备失败"));
    }

    private IntSystemEntity buildSystem(UUID id, String code, UUID orgId, String creator) {
        IntSystemEntity sys = new IntSystemEntity();
        sys.setId(id);
        sys.setTenantId("default");
        sys.setOrgId(orgId);
        sys.setSystemCode(code);
        sys.setSystemName(code.toUpperCase());
        sys.setBaseUrl("http://127.0.0.1:8080");
        sys.setDefaultProtocol("REST");
        sys.setAuthType("API_KEY");
        sys.setAuthConfigEnc(cryptoService.encryptConfig(Map.of("keyName", "X-API-Key", "apiKey", "orig-key")));
        sys.setTimeoutMs(15_000);
        sys.setStatus("ENABLED");
        sys.setCreatedBy(creator);
        return sys;
    }

    private IntEndpointEntity buildEndpoint(UUID id, UUID systemId, String code, String protocol) {
        IntEndpointEntity ep = new IntEndpointEntity();
        ep.setId(id);
        ep.setTenantId("default");
        ep.setOrgId(orgA);
        ep.setSystemId(systemId);
        ep.setEndpointCode(code);
        ep.setEndpointName(code);
        ep.setProtocol(protocol);
        ep.setHttpMethod("POST");
        ep.setPath("/api/" + code);
        ep.setStatus("ENABLED");
        ep.setCreatedBy("admin");
        return ep;
    }
}
