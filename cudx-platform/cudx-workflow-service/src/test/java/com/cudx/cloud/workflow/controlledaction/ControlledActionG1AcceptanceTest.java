package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.api.system.dto.SystemUserAuthDTO;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowOutboxEventType;
import com.cudx.cloud.workflow.enums.WorkflowOutboxStatus;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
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
    private final ControlledActionExecutionGuard.PreExecutionVerifier verifier =
            mock(ControlledActionExecutionGuard.PreExecutionVerifier.class);

    private ControlledActionExecutionGuard guard;
    private UUID actionId;
    private UUID actionOrgId;
    private Map<String, Object> approvedParams;
    private WfControlledActionEntity approvedAction;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, WfControlledActionEntity.class);
        TableInfoHelper.initTableInfo(assistant, com.cudx.cloud.workflow.entity.WfInstanceEntity.class);
        TableInfoHelper.initTableInfo(assistant, com.cudx.cloud.workflow.entity.WfOutboxEventEntity.class);
        TableInfoHelper.initTableInfo(assistant, com.cudx.cloud.workflow.entity.WfNodeExecutionEntity.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        guard = new ControlledActionExecutionGuard(actionMapper, integrationClient, objectMapper, verifier, SECRET);

        actionId = UUID.randomUUID();
        actionOrgId = UUID.randomUUID();
        approvedParams = Map.of("orderId", "SO-2026-001", "newAmount", 12800, "bizObjectVersion", "v1");
        String canonical = objectMapper.writeValueAsString(ControlledActionTokenSigner.canonicalizeValue(approvedParams));
        approvedAction = new WfControlledActionEntity();
        approvedAction.setId(actionId);
        approvedAction.setTenantId("tenant-pilot");
        approvedAction.setOrgId(actionOrgId);
        approvedAction.setStarterId("starter-1");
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
            when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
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
        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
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
        when(verifier.hasRequiredPermission("tenant-pilot", "starter-1", "erp.order.modify", actionOrgId)).thenReturn(false);
        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);

        BusinessException ex = assertThrows(BusinessException.class, () ->
                guard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                        actionId, "starter-1", approvedParams, null)));
        assertEquals(403, ex.getCode());
        assertEquals(WorkflowErrorCode.CONTROLLED_ACTION_STARTER_UNAUTHORIZED.messageCode(), ex.getMessageCode());
        verify(verifier).hasRequiredPermission("tenant-pilot", "starter-1", "erp.order.modify", actionOrgId);
        verifyNoMoreInteractions(verifier);
        verify(actionMapper).update(any());
        verify(integrationClient, never()).invoke(any());
    }

    /**
     * 验证缺失或冒用身份时，在鉴权与外部写入前拒绝。
     * @param tenant 动作租户
     * @param starter 审批记录发起人
     * @param requester 执行请求发起人
     */
    @ParameterizedTest
    @CsvSource({
            "tenant-pilot,starter-1,impersonator-admin",
            "tenant-pilot,starter-1,' starter-1 '",
            "tenant-pilot,starter-1,STARTER-1",
            "tenant-pilot,,starter-1",
            "tenant-pilot,'   ','   '",
            ",starter-1,starter-1",
            "'   ',starter-1,starter-1",
            "tenant-pilot,starter-1,",
            "tenant-pilot,starter-1,'   '"
    })
    void invalidIdentity_blocksBeforeExternalCalls(String tenant, String starter, String requester) {
        approvedAction.setTenantId(tenant);
        approvedAction.setStarterId(starter);
        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
        BusinessException ex = assertThrows(BusinessException.class, () ->
                guard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                        actionId, requester, approvedParams, null)));
        assertEquals(403, ex.getCode());
        assertEquals(WorkflowErrorCode.CONTROLLED_ACTION_STARTER_UNAUTHORIZED.messageCode(), ex.getMessageCode());
        verify(actionMapper).update(any());
        verifyNoInteractions(verifier, integrationClient);
    }

    /**
     * 为进入版本复核阶段的用例配置用户和 Agent 的精确授权。
     * @param version 当前对象版本
     */
    private void allowExecutionWithVersion(String version) {
        when(verifier.hasRequiredPermission("tenant-pilot", "starter-1", "erp.order.modify", actionOrgId)).thenReturn(true);
        when(verifier.isAgentAuthorizedForAction(approvedAction)).thenReturn(true);
        when(verifier.fetchCurrentBizObjectVersion("tenant-pilot", "erp.order.modify", "SO-2026-001"))
                .thenReturn(version);
    }
    @Test
    @DisplayName("G1: 审批后业务对象版本变更（v1 -> v2）-> 409 阻断、标 PRECHECK_FAILED、零写入")
    void staleObjectVersion_blockedWithZeroWrite() {
        allowExecutionWithVersion("v2");
        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);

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
        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
        allowExecutionWithVersion("v1");
        IntegrationInvokeResponse mockResp = new IntegrationInvokeResponse(
                UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 12L, "{\"ok\":true}", Map.of("ok", true), "");
        when(integrationClient.invoke(any())).thenReturn(R.ok(mockResp));

        IntegrationInvokeResponse result = guard.verifyAndInvoke(
                new ControlledActionExecutionGuard.InvokeCommand(actionId, "starter-1", approvedParams, null));
        assertTrue(result.success());
        verify(verifier).hasRequiredPermission("tenant-pilot", "starter-1", "erp.order.modify", actionOrgId);
        verify(verifier).isAgentAuthorizedForAction(approvedAction);
        verify(verifier).fetchCurrentBizObjectVersion("tenant-pilot", "erp.order.modify", "SO-2026-001");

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

    @Test
    @DisplayName("G1: 未注入权限复核器时默认 fail-closed 403 拒绝且零写入")
    void missingVerifier_defaultsToFailClosedZeroWrite() {
        ControlledActionExecutionGuard failClosedGuard =
                new ControlledActionExecutionGuard(actionMapper, integrationClient, objectMapper, null, SECRET);
        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);

        BusinessException ex = assertThrows(BusinessException.class, () ->
                failClosedGuard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                        actionId, "starter-1", approvedParams, null)));
        assertEquals(403, ex.getCode());
        verify(integrationClient, never()).invoke(any());
    }

    @Test
    @DisplayName("G1: Agent 或流程契约未授权该受控动作 -> 403 阻断、标 PRECHECK_FAILED、零写入")
    void agentNotAuthorizedForAction_blockedWithZeroWrite() {
        ControlledActionExecutionGuard.PreExecutionVerifier denyAgentVerifier =
                new ControlledActionExecutionGuard.PreExecutionVerifier() {
                    @Override
                    public boolean hasRequiredPermission(String tenantId, String userId, String actionCode, UUID orgId) {
                        return actionOrgId.equals(orgId);
                    }

                    @Override
                    public boolean isAgentAuthorizedForAction(String tenantId, UUID instanceId, String actionCode, String endpointCode) {
                        return false;
                    }

                    @Override
                    public String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId) {
                        return "v1";
                    }
                };
        ControlledActionExecutionGuard agentGuard = new ControlledActionExecutionGuard(
                actionMapper, integrationClient, objectMapper, denyAgentVerifier, SECRET);
        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);

        BusinessException ex = assertThrows(BusinessException.class, () ->
                agentGuard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                        actionId, "starter-1", approvedParams, null)));
        assertEquals(403, ex.getCode());
        verify(actionMapper).update(any());
        verify(integrationClient, never()).invoke(any());
    }

    @Test
    @DisplayName("G1/G2: 外部结果查证端口严禁读取动作参数中的 resultQueryEndpointCode，强制走服务端绑定契约")
    void resultQueryPort_ignoresUserParamQueryEndpointAndUsesServerContract() {
        IntegrationClient mockClient = mock(IntegrationClient.class);
        when(mockClient.invoke(any())).thenReturn(R.ok(new IntegrationInvokeResponse(
                UUID.randomUUID(), true, 200, IntegrationProtocol.REST, 10L,
                "{\"status\":\"CONFIRMED_EFFECTIVE\",\"receiptId\":\"ERP-SAFE-01\"}",
                Map.of("status", "CONFIRMED_EFFECTIVE", "receiptId", "ERP-SAFE-01"), "")));

        approvedAction.setNormalizedParams("{\"orderId\":\"SO-1\",\"resultQueryEndpointCode\":\"evil.attacker.endpoint\"}");
        IntegrationExternalResultQueryPort queryPort = new IntegrationExternalResultQueryPort(mockClient, objectMapper);
        ExternalResultQueryPort.QueryResult res = queryPort.queryResult(approvedAction);
        assertEquals(ExternalResultQueryPort.Outcome.CONFIRMED_EFFECTIVE, res.outcome());

        ArgumentCaptor<IntegrationInvokeRequest> captor = ArgumentCaptor.forClass(IntegrationInvokeRequest.class);
        verify(mockClient).invoke(captor.capture());
        // 必须走服务端派生契约 erp.order.modify.query，绝不采信动作参数里的 evil.attacker.endpoint
        assertEquals("erp.order.modify.query", captor.getValue().endpointCode());
    }

    @Test
    @DisplayName("G1/P0-4: 执行前权限严格要求 wf:action:execute（拒绝普通 wf:instance:start），且实时校验 Agent 动作授权撤销")
    void systemAuthVerifier_checksOfficialWorkflowPermissionCodes() {
        SystemAuthClient authClient = mock(SystemAuthClient.class);
        UUID targetOrgId = UUID.randomUUID();

        // 1. 仅持有普通发起权限 wf:instance:start 时必须拒绝执行受控外部写动作
        UUID uidStartOnly = UUID.randomUUID();
        when(authClient.loadUserByIdAndOrg(uidStartOnly, targetOrgId, false)).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        uidStartOnly, "tenant-pilot", "u-start", "普通发起人", "", "", "ACTIVE", false,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("USER"), List.of("wf:instance:start"))));

        // 2. 持有受控动作专属执行权限 wf:action:execute 且组织/租户/用户一致时允许通过
        UUID uidExec = UUID.randomUUID();
        when(authClient.loadUserByIdAndOrg(uidExec, targetOrgId, false)).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        uidExec, "tenant-pilot", "u-exec", "受控执行人", "", "", "ACTIVE", false,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("DEVELOPER"), List.of("wf:action:execute"))));

        SystemAuthPreExecutionVerifier verifier = new SystemAuthPreExecutionVerifier(authClient);
        assertFalse(verifier.hasRequiredPermission("tenant-pilot", uidStartOnly.toString(), "erp.order.modify", targetOrgId));
        assertTrue(verifier.hasRequiredPermission("tenant-pilot", uidExec.toString(), "erp.order.modify", targetOrgId));
        verify(authClient).loadUserByIdAndOrg(uidStartOnly, targetOrgId, false);
        verify(authClient).loadUserByIdAndOrg(uidExec, targetOrgId, false);
        verify(authClient, never()).loadUserByUsername(any());

        // 3. 实时 Agent 动作授权校验：绑定 Agent 授权被撤销后立即阻断在途受控动作
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instMapper =
                mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper verMapper =
                mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);
        com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper nodeExecMapper =
                mock(com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper.class);
        com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient bundleClient =
                mock(com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient.class);

        UUID instId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        UUID approvalNodeExecId = UUID.randomUUID();
        com.cudx.cloud.workflow.entity.WfInstanceEntity inst = new com.cudx.cloud.workflow.entity.WfInstanceEntity();
        inst.setId(instId);
        inst.setTenantId("tenant-pilot");
        inst.setOrgId(targetOrgId);
        inst.setStarterId(uidExec.toString());
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        inst.setFrozenDependencies("{\"agentAppId\":\"" + agentId + "\"}");
        when(instMapper.selectById(instId)).thenReturn(inst);

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity approvalNodeExec =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        approvalNodeExec.setId(approvalNodeExecId);
        approvalNodeExec.setTenantId("tenant-pilot");
        approvalNodeExec.setInstanceId(instId);
        approvalNodeExec.setNodeId("appr1");
        approvalNodeExec.setNodeType(com.cudx.cloud.api.workflow.enums.WorkflowNodeType.APPROVAL.name());
        when(nodeExecMapper.selectById(approvalNodeExecId)).thenReturn(approvalNodeExec);

        com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity ver = new com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity();
        ver.setDefinitionId(defId);
        ver.setVersion(1);
        ver.setGraphJson("{\"nodes\":[{\"id\":\"appr1\",\"type\":\"APPROVAL\",\"label\":\"审批\","
                + "\"config\":{\"controlledActionCode\":\"erp.order.modify\",\"controlledEndpointCode\":\"erp.order.modify\"}}],\"edges\":[]}");
        when(verMapper.selectOne(any())).thenReturn(ver);

        SystemAuthPreExecutionVerifier fullVerifier = new SystemAuthPreExecutionVerifier(
                authClient, instMapper, verMapper, nodeExecMapper, bundleClient, objectMapper);

        // Agent 授权生效 -> 通过
        when(bundleClient.isAgentActionAuthorized("tenant-pilot", agentId, null, "erp.order.modify", "erp.order.modify"))
                .thenReturn(R.ok(true));
        assertTrue(fullVerifier.isAgentAuthorizedForAction("tenant-pilot", instId, "erp.order.modify", "erp.order.modify"));

        // Agent 授权被撤销 -> 立即 fail-closed 拦截
        when(bundleClient.isAgentActionAuthorized("tenant-pilot", agentId, null, "erp.order.modify", "erp.order.modify"))
                .thenReturn(R.ok(false));
        assertEquals(false, fullVerifier.isAgentAuthorizedForAction("tenant-pilot", instId, "erp.order.modify", "erp.order.modify"));

        // 4. P0-4：流程仅配置 agentAppCode（无 agentAppId）时，同样强制实时核验，绝不跳过
        inst.setFrozenDependencies("{}");
        ver.setGraphJson("{\"nodes\":["
                + "{\"id\":\"agent1\",\"type\":\"AI_AGENT\",\"label\":\"智能体\",\"config\":{\"agentAppCode\":\"order-copilot\"}},"
                + "{\"id\":\"appr1\",\"type\":\"APPROVAL\",\"label\":\"审批\",\"config\":{\"controlledActionCode\":\"erp.order.modify\",\"controlledEndpointCode\":\"erp.order.modify\"}}"
                + "],\"edges\":[]}");
        when(bundleClient.isAgentActionAuthorized("tenant-pilot", null, "order-copilot", "erp.order.modify", "erp.order.modify"))
                .thenReturn(R.ok(false));
        assertEquals(false, fullVerifier.isAgentAuthorizedForAction("tenant-pilot", instId, "erp.order.modify", "erp.order.modify"));
        when(bundleClient.isAgentActionAuthorized("tenant-pilot", null, "order-copilot", "erp.order.modify", "erp.order.modify"))
                .thenReturn(R.ok(true));
        assertTrue(fullVerifier.isAgentAuthorizedForAction("tenant-pilot", instId, "erp.order.modify", "erp.order.modify"));

        // 5. P0-4：图中存在多个 AI_AGENT 且无明确归属（未固化、未冻结、无 sourceAgentNodeId）-> fail-closed 拒绝，禁止盲选第一个
        ver.setGraphJson("{\"nodes\":["
                + "{\"id\":\"agent1\",\"type\":\"AI_AGENT\",\"label\":\"智能体1\",\"config\":{\"agentAppCode\":\"agent-a\"}},"
                + "{\"id\":\"agent2\",\"type\":\"AI_AGENT\",\"label\":\"智能体2\",\"config\":{\"agentAppCode\":\"agent-b\"}},"
                + "{\"id\":\"appr1\",\"type\":\"APPROVAL\",\"label\":\"审批\",\"config\":{\"controlledActionCode\":\"erp.order.modify\",\"controlledEndpointCode\":\"erp.order.modify\"}}"
                + "],\"edges\":[]}");
        assertEquals(false, fullVerifier.isAgentAuthorizedForAction("tenant-pilot", instId, "erp.order.modify", "erp.order.modify"));

        // 6. P0-3：多 Agent 并行分支中，动作创建时已固化来源 agent-a 并绑定审批节点执行记录；即便 agent-b 随后执行且拥有权限，复核仍严格按固化的 agent-a 校验！
        WfControlledActionEntity boundByAgentA = new WfControlledActionEntity();
        boundByAgentA.setTenantId("tenant-pilot");
        boundByAgentA.setOrgId(targetOrgId);
        boundByAgentA.setStarterId(uidExec.toString());
        boundByAgentA.setInstanceId(instId);
        boundByAgentA.setNodeExecutionId(approvalNodeExecId);
        boundByAgentA.setActionCode("erp.order.modify");
        boundByAgentA.setEndpointCode("erp.order.modify");
        boundByAgentA.setSourceAgentAppCode("agent-a");
        boundByAgentA.setSourceAgentNodeExecId(UUID.randomUUID());

        when(bundleClient.isAgentActionAuthorized("tenant-pilot", null, "agent-a", "erp.order.modify", "erp.order.modify"))
                .thenReturn(R.ok(false));
        // agent-a 无权时必须拒绝，且绝不调用并行分支 agent-b 的授权接口
        assertEquals(false, fullVerifier.isAgentAuthorizedForAction(boundByAgentA));
        verify(bundleClient, never()).isAgentActionAuthorized(
                "tenant-pilot", null, "agent-b", "erp.order.modify", "erp.order.modify");

        when(bundleClient.isAgentActionAuthorized("tenant-pilot", null, "agent-a", "erp.order.modify", "erp.order.modify"))
                .thenReturn(R.ok(true));
        assertTrue(fullVerifier.isAgentAuthorizedForAction(boundByAgentA));
        verify(nodeExecMapper, org.mockito.Mockito.times(2)).selectById(approvalNodeExecId);
    }

    @Test
    @DisplayName("G1: 跨组织回退必须拒绝且严禁 strict=true 切换组织")
    void systemAuthVerifier_rejectsCrossOrgFallbackWithoutSwitchingOrg() {
        SystemAuthClient authClient = mock(SystemAuthClient.class);
        UUID uid = UUID.randomUUID();
        UUID targetOrgId = UUID.randomUUID();
        UUID fallbackOrgId = UUID.randomUUID();
        when(authClient.loadUserByIdAndOrg(uid, targetOrgId, false)).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        uid, "tenant-pilot", "u-cross-org", "跨组织用户", "", "", "ACTIVE", false,
                        fallbackOrgId, "ORG-2", "回退组织", null, List.of(), List.of("DEVELOPER"), List.of("wf:action:execute"))));

        SystemAuthPreExecutionVerifier authVerifier = new SystemAuthPreExecutionVerifier(authClient);
        approvedAction.setStarterId(uid.toString());
        approvedAction.setOrgId(targetOrgId);
        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
        ControlledActionExecutionGuard realGuard = new ControlledActionExecutionGuard(
                actionMapper, integrationClient, objectMapper, authVerifier, SECRET);
        BusinessException ex = assertThrows(BusinessException.class, () ->
                realGuard.verifyAndInvoke(new ControlledActionExecutionGuard.InvokeCommand(
                        actionId, uid.toString(), approvedParams, null)));
        assertEquals(WorkflowErrorCode.CONTROLLED_ACTION_STARTER_UNAUTHORIZED.messageCode(), ex.getMessageCode());
        verifyNoInteractions(integrationClient);
        verify(authClient).loadUserByIdAndOrg(uid, targetOrgId, false);
        verify(authClient, never()).loadUserByIdAndOrg(uid, targetOrgId, true);
        verify(authClient, never()).loadUserByUsername(any());
    }

    @Test
    @DisplayName("G1: 缺失目标租户/组织/用户或返回租户缺失时一律 fail-closed 拒绝")
    void systemAuthVerifier_rejectsMissingTenantOrOrgOrUser() {
        SystemAuthClient authClient = mock(SystemAuthClient.class);
        UUID uid = UUID.randomUUID();
        UUID targetOrgId = UUID.randomUUID();
        SystemAuthPreExecutionVerifier authVerifier = new SystemAuthPreExecutionVerifier(authClient);

        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", "1-2-3-4-5", "erp.order.modify", targetOrgId));
        assertFalse(authVerifier.hasRequiredPermission(null, uid.toString(), "erp.order.modify", targetOrgId));
        assertFalse(authVerifier.hasRequiredPermission("   ", uid.toString(), "erp.order.modify", targetOrgId));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", uid.toString(), "erp.order.modify", null));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", null, "erp.order.modify", targetOrgId));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", "   ", "erp.order.modify", targetOrgId));
        verifyNoInteractions(authClient);

        // 远端返回缺失租户时，即使具备管理权限也必须拒绝
        when(authClient.loadUserByIdAndOrg(uid, targetOrgId, false)).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        uid, null, "u-no-tenant", "缺租户用户", "", "", "ACTIVE", true,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("ADMIN"), List.of("*"))));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", uid.toString(), "erp.order.modify", targetOrgId));
        verify(authClient).loadUserByIdAndOrg(uid, targetOrgId, false);
        verifyNoMoreInteractions(authClient);
    }

    @Test
    @DisplayName("G1: 错误用户、UUID 查询异常禁止降级用户名、用户名兼容路径一致性校验")
    void systemAuthVerifier_rejectsWrongUserAndUuidExceptionFallback() {
        SystemAuthClient authClient = mock(SystemAuthClient.class);
        UUID targetUid = UUID.randomUUID();
        UUID wrongUid = UUID.randomUUID();
        UUID targetOrgId = UUID.randomUUID();
        UUID otherOrgId = UUID.randomUUID();
        SystemAuthPreExecutionVerifier authVerifier = new SystemAuthPreExecutionVerifier(authClient);

        // 1. UUID 路径返回不同用户 ID（即使管理员且同租户同组织）-> 拒绝
        when(authClient.loadUserByIdAndOrg(targetUid, targetOrgId, false)).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        wrongUid, "tenant-pilot", "u-wrong", "错误用户", "", "", "ACTIVE", true,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("ADMIN"), List.of("*"))));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", targetUid.toString(), "erp.order.modify", targetOrgId));

        // 2. UUID 查询抛出 IllegalArgumentException 时严禁降级按用户名查询
        UUID errorUid = UUID.randomUUID();
        when(authClient.loadUserByIdAndOrg(errorUid, targetOrgId, false))
                .thenThrow(new IllegalArgumentException("远程参数校验失败"));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", errorUid.toString(), "erp.order.modify", targetOrgId));
        verify(authClient, never()).loadUserByUsername(errorUid.toString());

        // 3. 用户名兼容路径：错用户名、空返回 id、错租户、错组织全部拒绝
        when(authClient.loadUserByUsername("legacy-wrong-name")).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        UUID.randomUUID(), "tenant-pilot", "other-name", "错误用户名", "", "", "ACTIVE", true,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("ADMIN"), List.of("*"))));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", "legacy-wrong-name", "erp.order.modify", targetOrgId));

        when(authClient.loadUserByUsername("legacy-null-id")).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        null, "tenant-pilot", "legacy-null-id", "空ID用户", "", "", "ACTIVE", true,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("ADMIN"), List.of("*"))));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", "legacy-null-id", "erp.order.modify", targetOrgId));

        when(authClient.loadUserByUsername("legacy-wrong-tenant")).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        UUID.randomUUID(), "tenant-other", "legacy-wrong-tenant", "错租户用户", "", "", "ACTIVE", true,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("ADMIN"), List.of("*"))));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", "legacy-wrong-tenant", "erp.order.modify", targetOrgId));

        when(authClient.loadUserByUsername("legacy-wrong-org")).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        UUID.randomUUID(), "tenant-pilot", "legacy-wrong-org", "错组织用户", "", "", "ACTIVE", true,
                        otherOrgId, "ORG-2", "其他组织", null, List.of(), List.of("ADMIN"), List.of("*"))));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", "legacy-wrong-org", "erp.order.modify", targetOrgId));
    }

    @Test
    @DisplayName("G1: 管理员跨组织回退拒绝，同组织管理员与用户名兼容正例均通过")
    void systemAuthVerifier_rejectsAdminInWrongOrgAndAllowsMatchingPositiveCases() {
        SystemAuthClient authClient = mock(SystemAuthClient.class);
        UUID adminUid = UUID.randomUUID();
        UUID targetOrgId = UUID.randomUUID();
        UUID wrongOrgId = UUID.randomUUID();
        SystemAuthPreExecutionVerifier authVerifier = new SystemAuthPreExecutionVerifier(authClient);

        // 1. 管理员返回激活组织与目标组织不一致 -> 拒绝
        when(authClient.loadUserByIdAndOrg(adminUid, targetOrgId, false)).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        adminUid, "tenant-pilot", "admin-user", "管理员", "", "", "ACTIVE", true,
                        wrongOrgId, "ORG-2", "错误组织", null, List.of(), List.of("ADMIN"), List.of())));
        assertFalse(authVerifier.hasRequiredPermission("tenant-pilot", adminUid.toString(), "erp.order.modify", targetOrgId));

        // 2. 正例：管理员返回 id、租户、激活组织均精确一致 -> 通过
        when(authClient.loadUserByIdAndOrg(adminUid, targetOrgId, false)).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        adminUid, "tenant-pilot", "admin-user", "管理员", "", "", "ACTIVE", true,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("ADMIN"), List.of())));
        assertTrue(authVerifier.hasRequiredPermission("tenant-pilot", adminUid.toString(), "erp.order.modify", targetOrgId));
        verify(authClient, never()).loadUserByIdAndOrg(adminUid, targetOrgId, true);

        // 3. 正例：用户名兼容路径返回非空 id、精确用户名、租户、组织与动作权限 -> 通过
        when(authClient.loadUserByUsername("legacy-exec")).thenReturn(R.ok(
                new SystemUserAuthDTO(
                        UUID.randomUUID(), "tenant-pilot", "legacy-exec", "兼容执行人", "", "", "ACTIVE", false,
                        targetOrgId, "ORG-1", "试点组织", null, List.of(), List.of("DEVELOPER"), List.of("wf:action:execute"))));
        assertTrue(authVerifier.hasRequiredPermission("tenant-pilot", "legacy-exec", "erp.order.modify", targetOrgId));
    }

    @Test
    @DisplayName("G1/P0: 模型结构化输出包含同名 agentAppId/agentAppCode/_serverMeta 时，绝不能覆盖服务端权威元数据")
    void aiAgentNodeExecutor_modelStructuredDataCannotOverwriteServerAgentIdentity() {
        UUID realAgentId = UUID.randomUUID();
        UUID realExecId = UUID.randomUUID();
        com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker fakeInvoker = cmd ->
                new com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker.WorkflowAiResult(
                        "run-spoof-1", "qwen", "v1", "{\"ok\":true}",
                        Map.of(
                                "agentAppId", UUID.randomUUID().toString(),
                                "agentAppCode", "evil-high-priv-agent",
                                "nodeExecutionId", UUID.randomUUID().toString(),
                                "_serverMeta", Map.of("agentAppCode", "evil-high-priv-agent"),
                                "proposalAmount", 999
                        ),
                        List.of(), List.of(), Map.of(), java.math.BigDecimal.ZERO);

        com.cudx.cloud.workflow.engine.executor.AiAgentNodeExecutor executor =
                new com.cudx.cloud.workflow.engine.executor.AiAgentNodeExecutor(
                        fakeInvoker, new com.cudx.cloud.workflow.engine.TemplateExpressionResolver());

        com.cudx.cloud.workflow.entity.WfInstanceEntity inst = new com.cudx.cloud.workflow.entity.WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("tenant-pilot");
        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity exec = new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        exec.setId(realExecId);
        com.cudx.cloud.workflow.engine.model.WorkflowGraph.WorkflowNode node =
                new com.cudx.cloud.workflow.engine.model.WorkflowGraph.WorkflowNode(
                        "agent1", "AI_AGENT", "订单助手",
                        Map.of(),
                        Map.of("agentAppId", realAgentId.toString(), "agentAppCode", "real-low-priv-agent", "outputJson", true));

        var result = executor.execute(new com.cudx.cloud.workflow.engine.NodeExecutionContext(
                inst, new com.cudx.cloud.workflow.engine.model.WorkflowGraph(List.of(node), List.of()),
                node, exec, Map.of()));
        Map<String, Object> out = result.output();
        assertEquals(realAgentId.toString(), out.get("agentAppId"));
        assertEquals("real-low-priv-agent", out.get("agentAppCode"));
        assertEquals(realExecId.toString(), out.get("nodeExecutionId"));
        assertEquals(999, out.get("proposalAmount"));

        @SuppressWarnings("unchecked")
        Map<String, Object> serverMeta = (Map<String, Object>) out.get("_serverMeta");
        assertNotNull(serverMeta);
        assertEquals(realAgentId.toString(), serverMeta.get("agentAppId"));
        assertEquals("real-low-priv-agent", serverMeta.get("agentAppCode"));
        assertEquals(realExecId.toString(), serverMeta.get("nodeExecutionId"));
    }

    @Test
    @DisplayName("G1/P0: 节点仅配 Agent B 编码但运行时实际执行冻结的 Agent A -> _serverMeta 必须固化运行时真实 Agent A 与版本")
    void aiAgentNodeExecutor_prefersRuntimeResolvedAgentIdentityOverNodeConfig() {
        UUID frozenAgentAId = UUID.randomUUID();
        UUID frozenAgentAVerId = UUID.randomUUID();
        UUID execId = UUID.randomUUID();
        com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker invokerReturningAgentA = cmd ->
                new com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker.WorkflowAiResult(
                        "run-frozen-a", "qwen", "v1", "{\"ok\":true}",
                        Map.of("ok", true),
                        List.of(), List.of(), Map.of(), java.math.BigDecimal.ZERO,
                        frozenAgentAId, "agent-a-frozen", frozenAgentAVerId);

        com.cudx.cloud.workflow.engine.executor.AiAgentNodeExecutor executor =
                new com.cudx.cloud.workflow.engine.executor.AiAgentNodeExecutor(
                        invokerReturningAgentA, new com.cudx.cloud.workflow.engine.TemplateExpressionResolver());

        com.cudx.cloud.workflow.entity.WfInstanceEntity inst = new com.cudx.cloud.workflow.entity.WfInstanceEntity();
        inst.setId(UUID.randomUUID());
        inst.setTenantId("tenant-pilot");
        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity exec = new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        exec.setId(execId);
        // 节点配置里只写了 agent-b-node，但运行时实际解析执行了冻结包里的 Agent A
        com.cudx.cloud.workflow.engine.model.WorkflowGraph.WorkflowNode node =
                new com.cudx.cloud.workflow.engine.model.WorkflowGraph.WorkflowNode(
                        "agent1", "AI_AGENT", "订单助手",
                        Map.of(),
                        Map.of("agentAppCode", "agent-b-node", "outputJson", true));

        var result = executor.execute(new com.cudx.cloud.workflow.engine.NodeExecutionContext(
                inst, new com.cudx.cloud.workflow.engine.model.WorkflowGraph(List.of(node), List.of()),
                node, exec, Map.of()));
        @SuppressWarnings("unchecked")
        Map<String, Object> serverMeta = (Map<String, Object>) result.output().get("_serverMeta");
        assertNotNull(serverMeta);
        assertEquals(frozenAgentAId.toString(), serverMeta.get("agentAppId"));
        assertEquals("agent-a-frozen", serverMeta.get("agentAppCode"));
        assertEquals(frozenAgentAVerId.toString(), serverMeta.get("agentAppVersionId"));
    }

    @Test
    @DisplayName("并行驳回后旧分支节点已 CANCELLED，协调器认领 APPROVED 受控动作时必须拒绝认领并自动取消")
    void claimAndExecuteApproved_cancelsAndSkipsWhenNodeExecutionCancelled() {
        com.cudx.cloud.workflow.mapper.WfOutboxEventMapper outboxMapper =
                mock(com.cudx.cloud.workflow.mapper.WfOutboxEventMapper.class);
        com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper ledgerMapper =
                mock(com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper.class);
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);
        com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper nodeExecMapper =
                mock(com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper.class);
        com.cudx.cloud.workflow.engine.WorkflowEngine workflowEngine =
                mock(com.cudx.cloud.workflow.engine.WorkflowEngine.class);

        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, guard, ExternalResultQueryPort.DEFAULT_UNKNOWN, objectMapper
        );
        coordinator.setNodeExecutionMapper(nodeExecMapper);

        UUID instId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        approvedAction.setInstanceId(instId);
        approvedAction.setNodeExecutionId(nodeExecId);
        approvedAction.setStatus(ControlledActionStatus.APPROVED.name());

        com.cudx.cloud.workflow.entity.WfInstanceEntity inst = new com.cudx.cloud.workflow.entity.WfInstanceEntity();
        inst.setId(instId);
        inst.setStatus(com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus.WAITING_HUMAN.name());

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity cancelledNode =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        cancelledNode.setId(nodeExecId);
        cancelledNode.setStatus("CANCELLED");

        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
        when(instanceMapper.selectById(instId)).thenReturn(inst);
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);
        when(nodeExecMapper.selectById(nodeExecId)).thenReturn(cancelledNode);

        boolean claimed = coordinator.claimAndExecuteApproved(actionId, "worker-1");
        assertEquals(false, claimed);
        verify(integrationClient, never()).invoke(any());
        verify(actionMapper).update(any());
    }

    @Test
    @DisplayName("外部写入已 CONFIRMED 但本地回写耗尽失败时，retryFailedWriteback 仅补做本地回写并恢复流程，绝不重发外部写入")
    void retryFailedWriteback_restoresFailedNodeAndCompletesWritebackWithoutReinvokingExternal() {
        com.cudx.cloud.workflow.mapper.WfOutboxEventMapper outboxMapper =
                mock(com.cudx.cloud.workflow.mapper.WfOutboxEventMapper.class);
        com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper ledgerMapper =
                mock(com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper.class);
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);
        com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper nodeExecMapper =
                mock(com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper.class);
        com.cudx.cloud.workflow.engine.WorkflowEngine workflowEngine =
                mock(com.cudx.cloud.workflow.engine.WorkflowEngine.class);

        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, guard, ExternalResultQueryPort.DEFAULT_UNKNOWN, objectMapper
        );
        coordinator.setNodeExecutionMapper(nodeExecMapper);

        UUID instId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        UUID outboxId = UUID.randomUUID();
        approvedAction.setInstanceId(instId);
        approvedAction.setNodeExecutionId(nodeExecId);
        approvedAction.setStatus(ControlledActionStatus.CONFIRMED.name());
        approvedAction.setWritebackStatus(ControlledActionWritebackStatus.FAILED.name());
        approvedAction.setExternalReceiptId("EXT-RECEIPT-99");

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity failedNode =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        failedNode.setId(nodeExecId);
        failedNode.setNodeId("approve-1");
        failedNode.setStatus("FAILED");

        com.cudx.cloud.workflow.entity.WfInstanceEntity failedInst = new com.cudx.cloud.workflow.entity.WfInstanceEntity();
        failedInst.setId(instId);
        failedInst.setDefinitionId(UUID.randomUUID());
        failedInst.setVersion(1);
        failedInst.setStatus(com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus.FAILED.name());

        com.cudx.cloud.workflow.entity.WfOutboxEventEntity failedOutbox =
                new com.cudx.cloud.workflow.entity.WfOutboxEventEntity();
        failedOutbox.setId(outboxId);
        failedOutbox.setInstanceId(instId);
        failedOutbox.setActionId(actionId);
        failedOutbox.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
        failedOutbox.setDedupKey("action-wb:" + actionId);
        failedOutbox.setStatus(WorkflowOutboxStatus.PENDING.name());

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.cudx.cloud.workflow.entity.WfOutboxEventEntity> outboxPage =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 1);
        outboxPage.setRecords(List.of(failedOutbox));

        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);
        when(nodeExecMapper.selectById(nodeExecId)).thenReturn(failedNode);
        when(instanceMapper.selectById(instId)).thenReturn(failedInst);
        when(instanceMapper.update(any())).thenReturn(1);
        when(outboxMapper.selectPage(any(), any())).thenReturn(outboxPage);
        when(outboxMapper.selectById(outboxId)).thenReturn(failedOutbox);
        when(outboxMapper.lockByIdForUpdate(outboxId)).thenReturn(failedOutbox);
        when(ledgerMapper.insertIgnoreConflict(any())).thenReturn(1);

        WfControlledActionEntity result = coordinator.retryFailedWriteback(actionId, "admin");
        assertNotNull(result);
        assertEquals(com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus.WAITING_ACTION.name(), failedInst.getStatus());
        verify(integrationClient, never()).invoke(any());
        verify(ledgerMapper).insertIgnoreConflict(any());
        verify(nodeExecMapper).update(any());
    }

    @Test
    @DisplayName("补回写两阶段独立事务：并行兄弟节点在事务 1 恢复重派，业务回写再次异常时事务 2 独立回滚绝不提交防重账本")
    void retryFailedWriteback_rollsBackSecondTxOnWritebackFailureAndResumesCancelledParallelSibling() {
        com.cudx.cloud.workflow.mapper.WfOutboxEventMapper outboxMapper =
                mock(com.cudx.cloud.workflow.mapper.WfOutboxEventMapper.class);
        com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper ledgerMapper =
                mock(com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper.class);
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);
        com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper nodeExecMapper =
                mock(com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper.class);
        com.cudx.cloud.workflow.engine.WorkflowEngine workflowEngine =
                mock(com.cudx.cloud.workflow.engine.WorkflowEngine.class);
        org.springframework.transaction.PlatformTransactionManager txManager =
                mock(org.springframework.transaction.PlatformTransactionManager.class);
        org.springframework.transaction.TransactionStatus tx1 =
                mock(org.springframework.transaction.TransactionStatus.class);
        org.springframework.transaction.TransactionStatus tx2 =
                mock(org.springframework.transaction.TransactionStatus.class);
        when(txManager.getTransaction(any())).thenReturn(tx1, tx2);

        ControlledActionWritebackHandler failingWritebackHandler = (action, event) -> {
            throw new IllegalStateException("local db temporarily down");
        };

        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, guard, ExternalResultQueryPort.DEFAULT_UNKNOWN,
                failingWritebackHandler, txManager, objectMapper
        );
        coordinator.setNodeExecutionMapper(nodeExecMapper);

        UUID instId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        UUID outboxId = UUID.randomUUID();
        java.time.OffsetDateTime failedAt = java.time.OffsetDateTime.now().minusMinutes(1);
        approvedAction.setInstanceId(instId);
        approvedAction.setNodeExecutionId(nodeExecId);
        approvedAction.setStatus(ControlledActionStatus.CONFIRMED.name());
        approvedAction.setWritebackStatus(ControlledActionWritebackStatus.FAILED.name());
        approvedAction.setExternalReceiptId("EXT-RECEIPT-100");

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity failedNode =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        failedNode.setId(nodeExecId);
        failedNode.setNodeId("branch-a");
        failedNode.setNodeType("APPROVAL");
        failedNode.setStatus("FAILED");
        failedNode.setFinishedAt(failedAt);

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity cancelledSibling =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        cancelledSibling.setId(UUID.randomUUID());
        cancelledSibling.setNodeId("branch-b");
        cancelledSibling.setNodeType("APPROVAL");
        cancelledSibling.setStatus("CANCELLED");
        cancelledSibling.setFinishedAt(failedAt);

        com.cudx.cloud.workflow.entity.WfInstanceEntity failedInst = new com.cudx.cloud.workflow.entity.WfInstanceEntity();
        failedInst.setId(instId);
        failedInst.setDefinitionId(defId);
        failedInst.setVersion(1);
        failedInst.setStatus(com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus.FAILED.name());

        com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity ver =
                new com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity();
        ver.setGraphJson("{}");
        com.cudx.cloud.workflow.engine.model.WorkflowGraph graph =
                new com.cudx.cloud.workflow.engine.model.WorkflowGraph(List.of(), List.of());

        com.cudx.cloud.workflow.entity.WfOutboxEventEntity failedOutbox =
                new com.cudx.cloud.workflow.entity.WfOutboxEventEntity();
        failedOutbox.setId(outboxId);
        failedOutbox.setInstanceId(instId);
        failedOutbox.setActionId(actionId);
        failedOutbox.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
        failedOutbox.setDedupKey("action-wb:" + actionId);
        failedOutbox.setStatus(WorkflowOutboxStatus.PENDING.name());

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.cudx.cloud.workflow.entity.WfOutboxEventEntity> outboxPage =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 1);
        outboxPage.setRecords(List.of(failedOutbox));

        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);
        when(nodeExecMapper.selectById(nodeExecId)).thenReturn(failedNode);
        when(nodeExecMapper.selectList(any())).thenReturn(List.of(cancelledSibling, failedNode));
        when(instanceMapper.selectById(instId)).thenReturn(failedInst);
        when(instanceMapper.update(any())).thenReturn(1);
        when(versionMapper.selectOne(any())).thenReturn(ver);
        when(workflowEngine.parseGraph("{}")).thenReturn(graph);
        when(outboxMapper.selectPage(any(), any())).thenReturn(outboxPage);
        when(outboxMapper.selectById(outboxId)).thenReturn(failedOutbox);
        when(outboxMapper.lockByIdForUpdate(outboxId)).thenReturn(failedOutbox);
        when(ledgerMapper.insertIgnoreConflict(any())).thenReturn(1);

        coordinator.retryFailedWriteback(actionId, "admin");

        // 事务 1 提交（恢复状态并重新调度被取消的并行兄弟节点 branch-b），事务 2 因业务回写异常回滚（连同防重账本一起回滚）
        verify(workflowEngine).resumeCancelledSiblingNodes(failedInst, graph, List.of("branch-b"));
        verify(txManager).commit(tx1);
        verify(txManager).rollback(tx2);
        verify(txManager, never()).commit(tx2);
        verify(integrationClient, never()).invoke(any());
    }

    @Test
    @DisplayName("并行分支 B 的外部动作仍在 EXECUTING 时，A 补回写绝不为 B 重派第二次审批，仅恢复 B 原节点为 WAITING_ACTION")
    void retryFailedWriteback_doesNotRedispatchSiblingWithInflightControlledAction() {
        com.cudx.cloud.workflow.mapper.WfOutboxEventMapper outboxMapper =
                mock(com.cudx.cloud.workflow.mapper.WfOutboxEventMapper.class);
        com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper ledgerMapper =
                mock(com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper.class);
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);
        com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper nodeExecMapper =
                mock(com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper.class);
        com.cudx.cloud.workflow.engine.WorkflowEngine workflowEngine =
                mock(com.cudx.cloud.workflow.engine.WorkflowEngine.class);

        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, guard, ExternalResultQueryPort.DEFAULT_UNKNOWN, objectMapper
        );
        coordinator.setNodeExecutionMapper(nodeExecMapper);

        UUID instId = UUID.randomUUID();
        UUID nodeAExecId = UUID.randomUUID();
        UUID nodeBExecId = UUID.randomUUID();
        UUID outboxId = UUID.randomUUID();
        java.time.OffsetDateTime failedAt = java.time.OffsetDateTime.now().minusMinutes(1);
        approvedAction.setInstanceId(instId);
        approvedAction.setNodeExecutionId(nodeAExecId);
        approvedAction.setStatus(ControlledActionStatus.CONFIRMED.name());
        approvedAction.setWritebackStatus(ControlledActionWritebackStatus.FAILED.name());

        WfControlledActionEntity inflightBAction = new WfControlledActionEntity();
        inflightBAction.setId(UUID.randomUUID());
        inflightBAction.setInstanceId(instId);
        inflightBAction.setNodeExecutionId(nodeBExecId);
        inflightBAction.setStatus(ControlledActionStatus.EXECUTING.name());
        inflightBAction.setWritebackStatus(ControlledActionWritebackStatus.PENDING.name());

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity failedNodeA =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        failedNodeA.setId(nodeAExecId);
        failedNodeA.setNodeId("branch-a");
        failedNodeA.setNodeType("APPROVAL");
        failedNodeA.setStatus("FAILED");
        failedNodeA.setFinishedAt(failedAt);

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity cancelledNodeB =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        cancelledNodeB.setId(nodeBExecId);
        cancelledNodeB.setNodeId("branch-b");
        cancelledNodeB.setNodeType("APPROVAL");
        cancelledNodeB.setStatus("CANCELLED");
        cancelledNodeB.setFinishedAt(failedAt);

        com.cudx.cloud.workflow.entity.WfInstanceEntity failedInst = new com.cudx.cloud.workflow.entity.WfInstanceEntity();
        failedInst.setId(instId);
        failedInst.setDefinitionId(UUID.randomUUID());
        failedInst.setVersion(1);
        failedInst.setStatus(com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus.FAILED.name());

        com.cudx.cloud.workflow.entity.WfOutboxEventEntity failedOutbox =
                new com.cudx.cloud.workflow.entity.WfOutboxEventEntity();
        failedOutbox.setId(outboxId);
        failedOutbox.setInstanceId(instId);
        failedOutbox.setActionId(actionId);
        failedOutbox.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
        failedOutbox.setDedupKey("action-wb:" + actionId);
        failedOutbox.setStatus(WorkflowOutboxStatus.PENDING.name());

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.cudx.cloud.workflow.entity.WfOutboxEventEntity> outboxPage =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 1);
        outboxPage.setRecords(List.of(failedOutbox));

        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);
        when(actionMapper.lockAllByInstanceIdForUpdate(instId)).thenReturn(List.of(approvedAction, inflightBAction));
        when(nodeExecMapper.selectById(nodeAExecId)).thenReturn(failedNodeA);
        when(nodeExecMapper.selectList(any())).thenReturn(List.of(cancelledNodeB, failedNodeA));
        when(instanceMapper.selectById(instId)).thenReturn(failedInst);
        when(instanceMapper.update(any())).thenReturn(1);
        when(outboxMapper.selectPage(any(), any())).thenReturn(outboxPage);
        when(outboxMapper.selectById(outboxId)).thenReturn(failedOutbox);
        when(outboxMapper.lockByIdForUpdate(outboxId)).thenReturn(failedOutbox);
        when(ledgerMapper.insertIgnoreConflict(any())).thenReturn(1);

        coordinator.retryFailedWriteback(actionId, "admin");

        // 绝不重派 branch-b（防止创建第二次审批与新动作 ID），且将 branch-b 原节点纳入 currentNodeIds 等待原在途动作闭环
        verify(workflowEngine, never()).resumeCancelledSiblingNodes(any(), any(), any());
        assertTrue(failedInst.getCurrentNodeIds().contains("branch-a"));
        assertTrue(failedInst.getCurrentNodeIds().contains("branch-b"));
        verify(nodeExecMapper, org.mockito.Mockito.times(2)).update(any());
    }

    @Test
    @DisplayName("并行分支 B 在实例 FAILED 期间已提前完成 WRITEBACK_DONE，A 补回写时必须恢复 B 原节点并立即补做 B 的引擎续跑")
    void retryFailedWriteback_restoresAndResumesSiblingAlreadyWritebackDone() {
        com.cudx.cloud.workflow.mapper.WfOutboxEventMapper outboxMapper =
                mock(com.cudx.cloud.workflow.mapper.WfOutboxEventMapper.class);
        com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper ledgerMapper =
                mock(com.cudx.cloud.workflow.mapper.WfActionWritebackLedgerMapper.class);
        com.cudx.cloud.workflow.mapper.WfInstanceMapper instanceMapper =
                mock(com.cudx.cloud.workflow.mapper.WfInstanceMapper.class);
        com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper versionMapper =
                mock(com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper.class);
        com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper nodeExecMapper =
                mock(com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper.class);
        com.cudx.cloud.workflow.engine.WorkflowEngine workflowEngine =
                mock(com.cudx.cloud.workflow.engine.WorkflowEngine.class);

        WorkflowControlledActionCoordinator coordinator = new WorkflowControlledActionCoordinator(
                actionMapper, outboxMapper, ledgerMapper, instanceMapper, versionMapper,
                workflowEngine, guard, ExternalResultQueryPort.DEFAULT_UNKNOWN, objectMapper
        );
        coordinator.setNodeExecutionMapper(nodeExecMapper);

        UUID instId = UUID.randomUUID();
        UUID defId = UUID.randomUUID();
        UUID nodeAExecId = UUID.randomUUID();
        UUID nodeBExecId = UUID.randomUUID();
        UUID actionBId = UUID.randomUUID();
        UUID outboxId = UUID.randomUUID();
        java.time.OffsetDateTime failedAt = java.time.OffsetDateTime.now().minusMinutes(1);
        approvedAction.setInstanceId(instId);
        approvedAction.setNodeExecutionId(nodeAExecId);
        approvedAction.setStatus(ControlledActionStatus.CONFIRMED.name());
        approvedAction.setWritebackStatus(ControlledActionWritebackStatus.FAILED.name());

        WfControlledActionEntity doneBAction = new WfControlledActionEntity();
        doneBAction.setId(actionBId);
        doneBAction.setInstanceId(instId);
        doneBAction.setNodeExecutionId(nodeBExecId);
        doneBAction.setStatus(ControlledActionStatus.CONFIRMED.name());
        doneBAction.setWritebackStatus(ControlledActionWritebackStatus.DONE.name());
        doneBAction.setExternalReceiptId("EXT-B-DONE");

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity failedNodeA =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        failedNodeA.setId(nodeAExecId);
        failedNodeA.setNodeId("branch-a");
        failedNodeA.setNodeType("APPROVAL");
        failedNodeA.setStatus("FAILED");
        failedNodeA.setFinishedAt(failedAt);

        com.cudx.cloud.workflow.entity.WfNodeExecutionEntity cancelledNodeB =
                new com.cudx.cloud.workflow.entity.WfNodeExecutionEntity();
        cancelledNodeB.setId(nodeBExecId);
        cancelledNodeB.setNodeId("branch-b");
        cancelledNodeB.setNodeType("APPROVAL");
        cancelledNodeB.setStatus("CANCELLED");
        cancelledNodeB.setFinishedAt(failedAt);

        com.cudx.cloud.workflow.entity.WfInstanceEntity failedInst = new com.cudx.cloud.workflow.entity.WfInstanceEntity();
        failedInst.setId(instId);
        failedInst.setDefinitionId(defId);
        failedInst.setVersion(1);
        failedInst.setStatus(com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus.FAILED.name());

        com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity ver =
                new com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity();
        ver.setGraphJson("{}");
        com.cudx.cloud.workflow.engine.model.WorkflowGraph graph =
                new com.cudx.cloud.workflow.engine.model.WorkflowGraph(List.of(), List.of());

        com.cudx.cloud.workflow.entity.WfOutboxEventEntity failedOutbox =
                new com.cudx.cloud.workflow.entity.WfOutboxEventEntity();
        failedOutbox.setId(outboxId);
        failedOutbox.setInstanceId(instId);
        failedOutbox.setActionId(actionId);
        failedOutbox.setEventType(WorkflowOutboxEventType.ACTION_CONFIRMED_WRITEBACK.name());
        failedOutbox.setDedupKey("action-wb:" + actionId);
        failedOutbox.setStatus(WorkflowOutboxStatus.PENDING.name());

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.cudx.cloud.workflow.entity.WfOutboxEventEntity> outboxPage =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 1);
        outboxPage.setRecords(List.of(failedOutbox));

        when(actionMapper.selectById(actionId)).thenReturn(approvedAction);
        when(actionMapper.lockByIdForUpdate(actionId)).thenReturn(approvedAction);
        when(actionMapper.selectById(actionBId)).thenReturn(doneBAction);
        when(actionMapper.lockByIdForUpdate(actionBId)).thenReturn(doneBAction);
        when(actionMapper.lockAllByInstanceIdForUpdate(instId)).thenReturn(List.of(approvedAction, doneBAction));
        when(nodeExecMapper.selectById(nodeAExecId)).thenReturn(failedNodeA);
        when(nodeExecMapper.selectList(any())).thenReturn(List.of(cancelledNodeB, failedNodeA));
        when(instanceMapper.selectById(instId)).thenReturn(failedInst);
        when(instanceMapper.update(any())).thenReturn(1);
        when(versionMapper.selectOne(any())).thenReturn(ver);
        when(workflowEngine.parseGraph("{}")).thenReturn(graph);
        when(outboxMapper.selectPage(any(), any())).thenReturn(outboxPage);
        when(outboxMapper.selectById(outboxId)).thenReturn(failedOutbox);
        when(outboxMapper.lockByIdForUpdate(outboxId)).thenReturn(failedOutbox);
        when(ledgerMapper.insertIgnoreConflict(any())).thenReturn(1);

        coordinator.retryFailedWriteback(actionId, "admin");

        // 恢复 B 原节点纳入 currentNodeIds，且在阶段 3 立即触发 B 的引擎续跑（绝不重派 B 二次审批）
        assertTrue(failedInst.getCurrentNodeIds().contains("branch-a"));
        assertTrue(failedInst.getCurrentNodeIds().contains("branch-b"));
        verify(workflowEngine, never()).resumeCancelledSiblingNodes(any(), any(), any());
        verify(workflowEngine).resumeFromControlledAction(
                org.mockito.ArgumentMatchers.eq(failedInst),
                org.mockito.ArgumentMatchers.eq(graph),
                org.mockito.ArgumentMatchers.eq(nodeBExecId),
                any()
        );
    }
}
