package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Wave 1 G1 受控动作执行前复核与零写入验收测试（测试替身）。
 */
@ExtendWith(MockitoExtension.class)
class ControlledActionG1AcceptanceTest {

    private static final String SECRET = "wave1-g1-shared-secret-test";

    @Mock
    private WfControlledActionMapper actionMapper;
    @Mock
    private IntegrationClient integrationClient;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicBoolean permissionAllowed = new AtomicBoolean(true);
    private final AtomicReference<String> currentBizVersion = new AtomicReference<>("v1");

    private ControlledActionExecutionGuard guard;
    private UUID actionId;
    private Map<String, Object> approvedParams;
    private WfControlledActionEntity approvedAction;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), WfControlledActionEntity.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        permissionAllowed.set(true);
        currentBizVersion.set("v1");
        ControlledActionExecutionGuard.PreExecutionVerifier verifier = new ControlledActionExecutionGuard.PreExecutionVerifier() {
            @Override
            public boolean hasRequiredPermission(String tenantId, String userId, String actionCode) {
                return permissionAllowed.get();
            }

            @Override
            public String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId) {
                return currentBizVersion.get();
            }
        };
        guard = new ControlledActionExecutionGuard(actionMapper, integrationClient, objectMapper, verifier, SECRET);

        actionId = UUID.randomUUID();
        approvedParams = Map.of("orderId", "SO-2026-001", "newAmount", 12800, "bizObjectVersion", "v1");
        String canonical = objectMapper.writeValueAsString(ControlledActionTokenSigner.canonicalizeValue(approvedParams));
        approvedAction = new WfControlledActionEntity();
        approvedAction.setId(actionId);
        approvedAction.setTenantId("tenant-pilot");
        approvedAction.setActionCode("erp.order.modify");
        approvedAction.setActionVersion("v1");
        approvedAction.setEndpointCode("erp.order.modify");
        approvedAction.setBizObjectId("SO-2026-001");
        approvedAction.setBizObjectVersion("v1");
        approvedAction.setParamsHash(ControlledActionTokenSigner.sha256Hex(canonical));
        approvedAction.setStatus(ControlledActionStatus.APPROVED.name());
    }

    @Test
    @DisplayName("G1: 未审批/已拒绝/已过期状态尝试执行全部 409 阻断且零写入")
    void nonApprovedStatus_blockedWithZeroWrite() {
        for (ControlledActionStatus status : new ControlledActionStatus[]{
                ControlledActionStatus.PENDING_APPROVAL, ControlledActionStatus.REJECTED, ControlledActionStatus.EXPIRED}) {
            approvedAction.setStatus(status.name());
            when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);
            BusinessException ex = assertThrows(BusinessException.class, () ->
                    guard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                            actionId, "starter-1", approvedParams, null)));
            assertEquals(409, ex.getCode());
        }
        verify(integrationClient, never()).invoke(any());
    }

    @Test
    @DisplayName("G1: 审批后参数被篡改 -> 403 阻断、标 PRECHECK_FAILED、零写入")
    void tamperedParams_blockedAndMarkedPrecheckFailed() {
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);
        Map<String, Object> tampered = Map.of("orderId", "SO-2026-001", "newAmount", 999999, "bizObjectVersion", "v1");

        BusinessException ex = assertThrows(BusinessException.class, () ->
                guard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                        actionId, "starter-1", tampered, null)));
        assertEquals(403, ex.getCode());
        verify(actionMapper).update(any());
        verify(integrationClient, never()).invoke(any());
    }

    @Test
    @DisplayName("G1: 审批后发起人权限被撤销 -> 403 阻断、标 PRECHECK_FAILED、零写入")
    void revokedPermission_blockedWithZeroWrite() {
        permissionAllowed.set(false);
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);

        BusinessException ex = assertThrows(BusinessException.class, () ->
                guard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                        actionId, "starter-1", approvedParams, null)));
        assertEquals(403, ex.getCode());
        verify(actionMapper).update(any());
        verify(integrationClient, never()).invoke(any());
    }

    @Test
    @DisplayName("G1: 审批后业务对象版本变更（v1 -> v2）-> 409 阻断、标 PRECHECK_FAILED、零写入")
    void staleObjectVersion_blockedWithZeroWrite() {
        currentBizVersion.set("v2");
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);

        BusinessException ex = assertThrows(BusinessException.class, () ->
                guard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                        actionId, "starter-1", approvedParams, null)));
        assertEquals(409, ex.getCode());
        verify(actionMapper).update(any());
        verify(integrationClient, never()).invoke(any());
    }

    @Test
    @DisplayName("G1: 复核全部通过 -> 签发合法 HMAC 凭据、自动附带 expectedVersion 与 actionId")
    void allChecksPassed_signsValidHmacTokenAndPassesExpectedVersion() throws Exception {
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);
        IntegrationInvokeResponse mockResp = new IntegrationInvokeResponse(
                UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 12L, "{\"ok\":true}", Map.of("ok", true), "");
        when(integrationClient.invoke(any())).thenReturn(R.ok(mockResp));

        IntegrationInvokeResponse result = guard.verifyAndInvoke(
                new ControlledActionExecutionGuard.InvokeCommand(actionId, "starter-1", approvedParams, null));
        assertTrue(result.success());

        ArgumentCaptor<IntegrationInvokeRequest> reqCaptor = ArgumentCaptor.forClass(IntegrationInvokeRequest.class);
        verify(integrationClient).invoke(reqCaptor.capture());
        IntegrationInvokeRequest sent = reqCaptor.getValue();
        assertEquals(IntegrationCallerModule.CONTROLLED_ACTION.name(), sent.callerModule());
        assertEquals("v1", sent.params().get("expectedVersion"));
        assertEquals(actionId.toString(), sent.params().get("actionId"));

        // 用相同密钥按服务端规则验签，确认签发与验签契约 100% 一致
        String canonicalOutbound = objectMapper.writeValueAsString(
                ControlledActionTokenSigner.canonicalizeValue(sent.params()));
        String expectedHash = ControlledActionTokenSigner.sha256Hex(canonicalOutbound);
        assertEquals(expectedHash, sent.extraHeaders().get(ControlledActionTokenSigner.HEADER_PARAMS_HASH));
        long exp = Long.parseLong(sent.extraHeaders().get(ControlledActionTokenSigner.HEADER_EXPIRES_AT));
        String token = sent.extraHeaders().get(ControlledActionTokenSigner.HEADER_ACTION_TOKEN);
        assertNotNull(token);
        assertTrue(ControlledActionTokenSigner.verifyNow(SECRET,
                new ControlledActionTokenSigner.TokenPayload(
                        "tenant-pilot", actionId.toString(), "erp.order.modify", expectedHash, exp),
                token));
    }
}
