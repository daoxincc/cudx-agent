package com.cudx.cloud.admin.controller;

import com.cudx.cloud.admin.entity.EvalRunEntity;
import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.common.api.R;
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
     * 提交候选包首版评测结果。
     */
    @Operation(summary = "记录候选包评测结果")
    @RequirePermission("admin:release:manage")
    @PostMapping("/{bundleId}/eval")
    public R<EvalRunEntity> recordEval(
            @PathVariable UUID bundleId,
            @RequestBody ReleaseBundleGateService.RecordEvalCommand cmd
    ) {
        UserContext user = requireUser();
        return R.ok(gateService.recordEvalRun(bundleId, cmd, operatorName(user)));
    }

    /**
     * 激活候选发布包为试点唯一生效配置（严格校验评测通过且无模型漂移）。
     */
    @Operation(summary = "激活候选发布包")
    @RequirePermission("admin:release:manage")
    @PostMapping("/{bundleId}/activate")
    public R<ReleaseCandidateBundleEntity> activate(@PathVariable UUID bundleId) {
        UserContext user = requireUser();
        return R.ok(gateService.activateBundle(bundleId, true, operatorName(user)));
    }

    /**
     * 组合回退至历史已验收候选发布包。
     */
    @Operation(summary = "组合回退至历史发布包")
    @RequirePermission("admin:release:manage")
    @PostMapping("/{bundleId}/rollback")
    public R<ReleaseCandidateBundleEntity> rollback(@PathVariable UUID bundleId) {
        UserContext user = requireUser();
        return R.ok(gateService.rollbackToBundle(bundleId, operatorName(user)));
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
     * 按不可变快照 ID 解析历史模型配置（用于评测与在途续跑）。
     */
    @Operation(summary = "按不可变快照加载模型配置")
    @RequirePermission("admin:release:query")
    @GetMapping("/model-snapshots/{snapshotId}")
    public R<ModelRuntimeConfig> getModelSnapshot(@PathVariable UUID snapshotId) {
        UserContext user = requireUser();
        return R.ok(gateService.resolveRuntimeConfigBySnapshot(snapshotId, user.tenantId()));
    }

    private UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null || !user.isAuthenticated()) {
            throw new BusinessException(401, "未登录或会话已过期");
        }
        return user;
    }

    private String operatorName(UserContext user) {
        return user.username() != null && !user.username().isBlank() ? user.username() : user.userId();
    }
}
