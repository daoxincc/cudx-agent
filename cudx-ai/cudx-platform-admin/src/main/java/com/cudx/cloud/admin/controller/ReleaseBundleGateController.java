package com.cudx.cloud.admin.controller;

import com.cudx.cloud.admin.entity.EvalRunEntity;
import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 候选发布包门禁、组合回退与 Trace 回执补记接口（Wave 1 G3）。
 */
@Tag(name = "候选发布包与评测门禁")
@RestController
@RequestMapping("/admin/release-bundles")
public class ReleaseBundleGateController {

    private final ReleaseBundleGateService gateService;

    public ReleaseBundleGateController(ReleaseBundleGateService gateService) {
        this.gateService = gateService;
    }

    /**
     * 冻结并创建候选发布包。
     */
    @Operation(summary = "创建不可变候选发布包")
    @RequirePermission("admin:release:manage")
    @PostMapping
    public R<ReleaseCandidateBundleEntity> createBundle(
            @RequestBody ReleaseBundleGateService.CreateBundleCommand cmd
    ) {
        UserContext user = requireUser();
        ReleaseBundleGateService.CreateBundleCommand scoped = new ReleaseBundleGateService.CreateBundleCommand(
                user.tenantId(), cmd.pilotCode(), cmd.agentAppId(), cmd.agentAppVersionId(),
                cmd.workflowDefinitionId(), cmd.workflowVersion(), cmd.modelDefinitionId(),
                cmd.promptSnapshot(), cmd.actionContractDigest());
        return R.ok(gateService.createCandidateBundle(scoped, operatorName(user)));
    }

    /**
     * 服务端驱动执行候选发布包门禁评测用例集（基于不可变模型快照与 Prompt 快照真实执行）。
     * <p>
     * 严禁公开接受调用方自报通过数/通过率的评测接口，所有发布门禁评测均须由服务端真实模型执行器驱动。
     */
    @Operation(summary = "执行候选包服务端评测用例集")
    @RequirePermission("admin:release:manage")
    @PostMapping("/{bundleId}/eval/execute")
    public R<EvalRunEntity> executeEvalSuite(
            @PathVariable UUID bundleId,
            @RequestBody ReleaseBundleGateService.ExecuteEvalCommand cmd
    ) {
        UserContext user = requireUser();
        return R.ok(gateService.executeEvalSuite(user.tenantId(), bundleId, cmd, operatorName(user)));
    }

    /**
     * 激活候选发布包为试点唯一生效配置（严格校验租户、评测通过且无模型漂移）。
     */
    @Operation(summary = "激活候选发布包")
    @RequirePermission("admin:release:manage")
    @PostMapping("/{bundleId}/activate")
    public R<ReleaseCandidateBundleEntity> activate(@PathVariable UUID bundleId) {
        UserContext user = requireUser();
        return R.ok(gateService.activateBundle(user.tenantId(), bundleId, true, operatorName(user)));
    }

    /**
     * 组合回退至历史已验收候选发布包（严格校验租户隔离）。
     */
    @Operation(summary = "组合回退至历史发布包")
    @RequirePermission("admin:release:manage")
    @PostMapping("/{bundleId}/rollback")
    public R<ReleaseCandidateBundleEntity> rollback(@PathVariable UUID bundleId) {
        UserContext user = requireUser();
        return R.ok(gateService.rollbackToBundle(user.tenantId(), bundleId, operatorName(user)));
    }

    /**
     * 查询指定试点当前唯一生效发布包。
     */
    @Operation(summary = "查询试点当前生效发布包")
    @RequirePermission("admin:release:query")
    @GetMapping("/active")
    public R<ReleaseCandidateBundleEntity> getActive(@RequestParam String pilotCode) {
        UserContext user = requireUser();
        return R.ok(gateService.getActiveBundle(user.tenantId(), pilotCode));
    }

    /**
     * 按不可变快照 ID 查询脱敏后的模型配置摘要（严禁对外返回明文供应商密钥）。
     */
    @Operation(summary = "按不可变快照查询模型配置摘要（脱敏）")
    @RequirePermission("admin:release:query")
    @GetMapping("/model-snapshots/{snapshotId}")
    public R<ReleaseBundleGateService.ModelConfigSnapshotSummaryVO> getModelSnapshot(@PathVariable UUID snapshotId) {
        UserContext user = requireUser();
        return R.ok(gateService.getModelSnapshotSummary(snapshotId, user.tenantId()));
    }

    /**
     * 获取当前已认证的用户上下文，未登录时抛出未认证异常。
     *
     * @return 当前已认证的 {@link UserContext}
     */
    private UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null || !user.isAuthenticated()) {
            // 未登录或会话已过期
            throw BusinessException.of(PlatformAdminErrorCode.SESSION_EXPIRED);
        }
        return user;
    }

    /**
     * 提取用于审计与记录的操作人展示名（优先用户名，回退用户 ID）。
     *
     * @param user 当前用户上下文
     * @return 操作人名称
     */
    private String operatorName(UserContext user) {
        return user.username() != null && !user.username().isBlank() ? user.username() : user.userId();
    }
}
