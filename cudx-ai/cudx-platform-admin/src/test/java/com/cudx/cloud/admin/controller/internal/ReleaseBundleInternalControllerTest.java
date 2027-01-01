package com.cudx.cloud.admin.controller.internal;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 发布包内部接口的动作授权、版本快照和追踪契约。 */
class ReleaseBundleInternalControllerTest {
    private final ReleaseBundleGateService gate = mock(ReleaseBundleGateService.class);
    private final AgentAppService apps = mock(AgentAppService.class);
    private final ReleaseBundleInternalController controller = new ReleaseBundleInternalController(gate, apps);
    private final UUID id = UUID.randomUUID();

    /** 缺失必要标识时拒绝授权且不查询运行配置。 */
    @Test
    void rejectsIncompleteIdentityOrAction() {
        assertFalse(new ReleaseBundleInternalController(gate, null)
                .isAgentActionAuthorized("t", id, null, "call", "api").data());
        assertFalse(controller.isAgentActionAuthorized("t", null, null, "call", "api").data());
        assertFalse(controller.isAgentActionAuthorized("t", null, " ", "call", "api").data());
        assertFalse(controller.isAgentActionAuthorized("t", id, null, null, null).data());
        assertFalse(controller.isAgentActionAuthorized("t", id, null, " ", " ").data());
        verifyNoInteractions(apps);
    }

    /** 只使用正式版本，标识优先于编码，工具必须完整匹配。 */
    @Test
    void matchesOnlyExplicitBindings() {
        var config = mock(AgentAppRuntimeConfig.class);
        when(config.toolCodes()).thenReturn(Arrays.asList(null, " ", " send ", "api.read"));
        when(apps.resolveRuntimeConfig(id, "t", false)).thenReturn(config);
        when(apps.resolveRuntimeConfigByCode("app", "t")).thenReturn(config);
        assertTrue(controller.isAgentActionAuthorized("t", id, "ignored", " send ", null).data());
        assertTrue(controller.isAgentActionAuthorized("t", null, " app ", null, " api.read ").data());
        assertFalse(controller.isAgentActionAuthorized("t", id, null, "sen", "api").data());
        assertFalse(controller.isAgentActionAuthorized("t", id, null, "SEND", "").data());
    }

    /** 找不到应用、未绑定工具或服务异常时拒绝授权。 */
    @Test
    void unavailableConfigurationDeniesAccess() {
        var config = mock(AgentAppRuntimeConfig.class);
        when(config.toolCodes()).thenReturn(null).thenReturn(List.of());
        when(apps.resolveRuntimeConfig(id, "t", false)).thenReturn(null).thenReturn(config, config)
                .thenThrow(new IllegalStateException("unavailable"));
        for (int i = 0; i < 4; i++) {
            assertFalse(controller.isAgentActionAuthorized("t", id, null, "send", "api").data());
        }
    }

    /** 空发布结果与有效快照明确区分，返回前校验冻结版本。 */
    @Test
    void activeSnapshotPreservesVersionIds() {
        var bundle = new ReleaseCandidateBundleEntity();
        bundle.setId(id);
        bundle.setAgentAppVersionId(UUID.randomUUID());
        bundle.setModelSnapshotId(UUID.randomUUID());
        bundle.setWorkflowVersion(7);
        when(gate.getActiveBundle("t", "pilot")).thenReturn(null).thenReturn(bundle);
        assertNull(controller.getActiveBundle("t", "pilot").data());
        var snapshot = controller.getActiveBundle("t", "pilot").data();
        verify(gate).assertRequiredFrozenVersionsPresent(bundle);
        assertEquals(id, snapshot.bundleId());
        assertEquals(bundle.getAgentAppVersionId(), snapshot.agentAppVersionId());
        assertEquals(bundle.getModelSnapshotId(), snapshot.modelSnapshotId());
        assertEquals(7, snapshot.workflowVersion());
    }

    /** 追踪登记和回执更新保留同一租户和追踪号。 */
    @Test
    void traceCarriesFrozenIdentifiers() {
        UUID version = UUID.randomUUID();
        UUID snapshot = UUID.randomUUID();
        var request = new ReleaseBundleInternalController.TraceStartDTO("t", "trace", "run", id, version, snapshot);
        controller.registerTraceStart(request);
        var capture = ArgumentCaptor.forClass(ReleaseCandidateBundleEntity.class);
        verify(gate).registerTraceStart(eq("t"), eq("trace"), eq("run"), capture.capture());
        assertEquals(id, capture.getValue().getId());
        assertEquals(version, capture.getValue().getAgentAppVersionId());
        assertEquals(snapshot, capture.getValue().getModelSnapshotId());
        UUID action = UUID.randomUUID();
        controller.patchTraceReceipt(new ReleaseBundleInternalController.TraceReceiptPatchDTO("t", "trace", action, "ref"));
        verify(gate).patchTraceExternalReceipt("t", "trace", action, "ref");
    }
}
