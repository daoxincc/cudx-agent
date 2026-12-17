package com.cudx.cloud.workflow.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * 工作流实例运行监控与个人审批任务控制器。
 */
@Tag(name = "工作流实例与任务")
@RestController
@RequestMapping("/api/v1/workflow")
public class WorkflowRuntimeController {

    private final WorkflowRuntimeService runtimeService;

    public WorkflowRuntimeController(WorkflowRuntimeService runtimeService) {
        this.runtimeService = runtimeService;
    }

    @Operation(summary = "获取流程已发布版本的发起表单元数据与字段权限")
    @GetMapping("/definitions/{id}/start-meta")
    public R<WorkflowStartMetaVO> getStartMeta(@PathVariable UUID id) {
        UserContext user = requireUser();
        return R.ok(runtimeService.getStartMeta(user.tenantId(), id));
    }

    @Operation(summary = "发起流程实例")
    @RequirePermission("wf:instance:start")
    @PostMapping("/instances")
    public R<WfInstanceEntity> startInstance(@RequestBody StartInstanceRequest req) {
        return R.ok(runtimeService.startInstance(requireUser(), req));
    }

    @Operation(summary = "分页查询全量流程实例（监控）")
    @RequirePermission("menu:workflow:instances")
    @GetMapping("/instances")
    public R<PageResult<WfInstanceEntity>> pageInstances(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize
    ) {
        UserContext user = requireUser();
        return R.ok(runtimeService.pageInstances(
                user.tenantId(), new WorkflowPageQuery(keyword, status, pageNum, pageSize)));
    }

    @Operation(summary = "分页查询我发起的流程实例")
    @GetMapping("/instances/my")
    public R<PageResult<WfInstanceEntity>> pageMyStarted(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize
    ) {
        return R.ok(runtimeService.pageMyStarted(
                requireUser(), new WorkflowPageQuery(keyword, status, pageNum, pageSize)));
    }

    @Operation(summary = "查询流程实例完整详情（含画布、表单权限、轨迹与任务）")
    @GetMapping("/instances/{id}")
    public R<WorkflowInstanceDetailVO> getInstanceDetail(
            @PathVariable UUID id,
            @RequestParam(required = false) UUID taskId
    ) {
        return R.ok(runtimeService.getInstanceDetail(requireUser(), id, taskId));
    }

    @Operation(summary = "终止或撤回流程实例")
    @PostMapping("/instances/{id}/terminate")
    public R<Void> terminateInstance(
            @PathVariable UUID id,
            @RequestBody(required = false) Map<String, String> body
    ) {
        String reason = body != null ? body.get("reason") : "";
        runtimeService.terminateInstance(requireUser(), id, reason);
        return R.ok();
    }

    @Operation(summary = "分页查询我的待办或已办任务")
    @GetMapping("/tasks/my")
    public R<PageResult<WfTaskEntity>> pageMyTasks(
            @RequestParam(defaultValue = "TODO") String mode,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize
    ) {
        return R.ok(runtimeService.pageMyTasks(
                requireUser(), mode, new WorkflowPageQuery(keyword, null, pageNum, pageSize)));
    }

    @Operation(summary = "办理人工审批任务（同意 / 驳回）")
    @RequirePermission("wf:task:handle")
    @PostMapping("/tasks/{id}/handle")
    public R<WfInstanceEntity> handleTask(@PathVariable UUID id, @RequestBody HandleTaskRequest req) {
        return R.ok(runtimeService.handleTask(requireUser(), id, req));
    }

    private UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null || !user.isAuthenticated() || user.userId() == null) {
            throw new BusinessException(401, "未登录或登录已失效");
        }
        return user;
    }
}
