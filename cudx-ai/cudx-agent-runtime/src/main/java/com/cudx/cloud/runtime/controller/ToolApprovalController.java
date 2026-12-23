package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.entity.ToolExecutionRecordEntity;
import com.cudx.cloud.runtime.tool.ToolExecutionGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 高危工具调用人工确认（HITL）审批 REST 控制器。
 */
@Tag(name = "高危工具审批", description = "Agent 执行高危写工具前的人工确认查询与批准/拒绝决策")
@RequirePermission("menu:chat")
@RestController
@RequestMapping("/chat/tool-approvals")
public class ToolApprovalController {

    private final ToolExecutionGuard toolExecutionGuard;

    /**
     * 构造高危工具审批控制器。
     *
     * @param toolExecutionGuard 工具幂等与 HITL 审批守护器
     */
    public ToolApprovalController(ToolExecutionGuard toolExecutionGuard) {
        this.toolExecutionGuard = toolExecutionGuard;
    }

    /**
     * 人工审批决策请求体。
     *
     * @param approved 是否批准执行（true=批准恢复执行，false=拒绝）
     * @param reason   审批意见或拒绝说明（可选）
     */
    public record ApprovalDecisionRequest(Boolean approved, String reason) {}

    /**
     * 查询当前用户待人工确认的高危工具调用记录。
     *
     * @return 待确认记录列表
     */
    @Operation(summary = "查询待人工确认的高危工具调用")
    @GetMapping("/pending")
    public R<List<ToolExecutionRecordEntity>> listPending() {
        return R.ok(toolExecutionGuard.listPendingApprovals(UserContextHolder.get()));
    }

    /**
     * 对指定高危工具调用提交批准或拒绝决策，并实时唤醒挂起的 Agent 执行任务。
     *
     * @param approvalId 审批记录 ID
     * @param req        审批决策请求体
     * @return 空结果响应
     */
    @Operation(summary = "提交高危工具人工确认决策")
    @PostMapping("/{approvalId}/decision")
    public R<Void> submitDecision(
            @PathVariable("approvalId") UUID approvalId,
            @RequestBody ApprovalDecisionRequest req
    ) {
        boolean approved = req != null && Boolean.TRUE.equals(req.approved());
        String reason = req != null ? req.reason() : null;
        toolExecutionGuard.submitDecision(approvalId, approved, reason, UserContextHolder.get());
        return R.ok();
    }
}
