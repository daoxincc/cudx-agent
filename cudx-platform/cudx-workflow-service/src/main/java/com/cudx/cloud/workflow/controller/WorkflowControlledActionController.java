package com.cudx.cloud.workflow.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.controlledaction.WorkflowControlledActionCoordinator;
import com.cudx.cloud.workflow.dto.ReconcileActionRequest;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 工作流受控外部动作查询与人工对账裁决接口（Wave 1 G2）。
 */
@Tag(name = "工作流受控动作与对账管理")
@RestController
@RequestMapping("/workflow/actions")
public class WorkflowControlledActionController {

    private final WorkflowControlledActionCoordinator coordinator;

    /**
     * 构造受控动作管理控制器。
     *
     * @param coordinator 受控动作状态机协调器
     */
    public WorkflowControlledActionController(WorkflowControlledActionCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    /**
     * 查询单条受控动作详情（校验租户与数据权限范围）。
     *
     * @param actionId 受控动作 ID
     * @return 受控动作详情
     */
    @Operation(summary = "查询受控动作详情")
    @RequirePermission("workflow:instance:query")
    @GetMapping("/{actionId}")
    public R<WfControlledActionEntity> getAction(@PathVariable UUID actionId) {
        UserContext user = requireAuthenticated();
        return R.ok(coordinator.getAuthorizedAction(user, actionId));
    }

    /**
     * 人工对账裁决（确认外部已生效或已拒绝）。
     *
     * @param actionId 受控动作 ID
     * @param req      对账裁决请求
     * @return 裁决后的受控动作实体
     */
    @Operation(summary = "人工对账裁决受控动作")
    @RequirePermission("workflow:action:reconcile")
    @PostMapping("/{actionId}/reconcile")
    public R<WfControlledActionEntity> reconcile(
            @PathVariable UUID actionId,
            @Valid @RequestBody ReconcileActionRequest req
    ) {
        UserContext user = requireAuthenticated();
        coordinator.getAuthorizedAction(user, actionId);
        String operator = user.username() != null && !user.username().isBlank() ? user.username() : user.userId();
        return R.ok(coordinator.reconcileAction(actionId, req, operator));
    }

    /**
     * 补做本地回写并恢复流程推进（仅用于外部写入已确认生效但本地回写重试耗尽的受控动作，绝不重发外部写入）。
     *
     * @param actionId 受控动作 ID
     * @return 重试回写后的受控动作实体
     */
    @Operation(summary = "补做受控动作本地回写并恢复流程")
    @RequirePermission("workflow:action:reconcile")
    @PostMapping("/{actionId}/retry-writeback")
    public R<WfControlledActionEntity> retryWriteback(@PathVariable UUID actionId) {
        UserContext user = requireAuthenticated();
        coordinator.getAuthorizedAction(user, actionId);
        String operator = user.username() != null && !user.username().isBlank() ? user.username() : user.userId();
        return R.ok(coordinator.retryFailedWriteback(actionId, operator));
    }

    /**
     * 获取当前已认证的用户上下文，未登录时抛出异常。
     *
     * @return 当前用户上下文
     */
    private UserContext requireAuthenticated() {
        UserContext user = UserContextHolder.get();
        if (user == null || !user.isAuthenticated()) {
            // 未登录或会话已过期
            throw BusinessException.of(WorkflowErrorCode.SESSION_EXPIRED);
        }
        return user;
    }
}
