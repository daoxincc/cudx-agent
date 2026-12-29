package com.cudx.cloud.admin.controller.internal;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.common.api.R;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 候选发布包生效快照、Agent 动作实时授权校验与 Trace 回执内部控制器（仅供内网 {@code @HttpExchange} 调用，网关已阻断外部访问）。
 */
@Hidden
@RestController
@RequestMapping("/admin/internal/release-bundles")
public class ReleaseBundleInternalController {

    private final ReleaseBundleGateService gateService;
    private final AgentAppService agentAppService;

    @Autowired
    public ReleaseBundleInternalController(
            ReleaseBundleGateService gateService,
            @Autowired(required = false) AgentAppService agentAppService
    ) {
        this.gateService = gateService;
        this.agentAppService = agentAppService;
    }

    /**
     * 试点当前生效发布包内部响应快照（与 {@code WorkflowActiveBundleSnapshot} JSON 契约兼容）。
     */
    public record ActiveBundleSnapshotDTO(
            UUID bundleId,
            String pilotCode,
            Integer bundleVersion,
            UUID agentAppId,
            UUID agentAppVersionId,
            UUID workflowDefinitionId,
            Integer workflowVersion,
            UUID modelDefinitionId,
            UUID modelSnapshotId,
            String bundleFingerprint
    ) {
    }

    /**
     * Run/流程启动 Trace 登记请求（与 {@code WorkflowTraceStartRequest} JSON 契约兼容）。
     */
    public record TraceStartDTO(
            String tenantId,
            String traceId,
            String runId,
            UUID bundleId,
            UUID agentVersionId,
            UUID modelSnapshotId
    ) {
    }

    /**
     * 受控动作确认生效后补写 Trace 回执请求（与 {@code WorkflowTraceReceiptPatchRequest} JSON 契约兼容）。
     */
    public record TraceReceiptPatchDTO(
            String tenantId,
            String traceId,
            UUID actionId,
            String externalReceiptId
    ) {
    }

    /**
     * 查询指定租户与试点当前唯一生效（{@code ACTIVE}）的发布包快照。
     */
    @GetMapping("/active")
    public R<ActiveBundleSnapshotDTO> getActiveBundle(
            @RequestParam("tenantId") String tenantId,
            @RequestParam("pilotCode") String pilotCode
    ) {
        ReleaseCandidateBundleEntity active = gateService.getActiveBundle(tenantId, pilotCode);
        if (active == null) {
            return R.ok(null);
        }
        // P1：即使升级前历史库中已存在缺少冻结版本的 ACTIVE 残缺包，新实例查询生效包时也按 Fail-Closed 拦截（409）
        gateService.assertRequiredFrozenVersionsPresent(active);
        return R.ok(new ActiveBundleSnapshotDTO(
                active.getId(),
                active.getPilotCode(),
                active.getBundleVersion(),
                active.getAgentAppId(),
                active.getAgentAppVersionId(),
                active.getWorkflowDefinitionId(),
                active.getWorkflowVersion(),
                active.getModelDefinitionId(),
                active.getModelSnapshotId(),
                active.getBundleFingerprint()
        ));
    }

    /**
     * 登记流程/Run 启动时的 Trace 与生效发布包版本关联。
     */
    @PostMapping("/traces/start")
    public R<Void> registerTraceStart(@RequestBody TraceStartDTO req) {
        ReleaseCandidateBundleEntity bundle = new ReleaseCandidateBundleEntity();
        bundle.setId(req.bundleId());
        bundle.setAgentAppVersionId(req.agentVersionId());
        bundle.setModelSnapshotId(req.modelSnapshotId());
        gateService.registerTraceStart(req.tenantId(), req.traceId(), req.runId(), bundle);
        return R.ok();
    }

    /**
     * 受控动作确认生效后补写 Trace 的 {@code actionId} 与 {@code externalReceiptId}。
     */
    @PostMapping("/traces/receipt")
    public R<Void> patchTraceReceipt(@RequestBody TraceReceiptPatchDTO req) {
        gateService.patchTraceExternalReceipt(
                req.tenantId(), req.traceId(), req.actionId(), req.externalReceiptId());
        return R.ok();
    }

    /**
     * 实时校验指定 Agent 应用（支持按 {@code agentAppId} 或 {@code agentAppCode}）当前是否启用且仍授权执行目标受控动作与写端点（Wave 1 G1 P0）。
     * <p>
     * 一旦管理员停用该 Agent 或撤销其对应工具/动作授权，立即返回 {@code false} 阻断在途受控写入。
     */
    @GetMapping("/agent-action-auth")
    public R<Boolean> isAgentActionAuthorized(
            @RequestParam("tenantId") String tenantId,
            @RequestParam(value = "agentAppId", required = false) UUID agentAppId,
            @RequestParam(value = "agentAppCode", required = false) String agentAppCode,
            @RequestParam("actionCode") String actionCode,
            @RequestParam("endpointCode") String endpointCode
    ) {
        if (agentAppService == null
                || (agentAppId == null && (agentAppCode == null || agentAppCode.isBlank()))
                || ((actionCode == null || actionCode.isBlank()) && (endpointCode == null || endpointCode.isBlank()))) {
            return R.ok(false);
        }
        try {
            AgentAppRuntimeConfig cfg = agentAppId != null
                    ? agentAppService.resolveRuntimeConfig(agentAppId, tenantId, false)
                    : agentAppService.resolveRuntimeConfigByCode(agentAppCode.trim(), tenantId);
            if (cfg == null || cfg.toolCodes() == null || cfg.toolCodes().isEmpty()) {
                return R.ok(false);
            }
            String normAction = actionCode != null ? actionCode.trim() : "";
            String normEndpoint = endpointCode != null ? endpointCode.trim() : "";
            boolean authorized = cfg.toolCodes().stream()
                    .filter(code -> code != null && !code.isBlank())
                    .map(String::trim)
                    .anyMatch(code -> (!normAction.isEmpty() && normAction.equals(code))
                            || (!normEndpoint.isEmpty() && normEndpoint.equals(code)));
            return R.ok(authorized);
        } catch (Exception ex) {
            return R.ok(false);
        }
    }
}
